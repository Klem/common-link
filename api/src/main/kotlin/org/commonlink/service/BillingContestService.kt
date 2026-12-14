package org.commonlink.service

import org.commonlink.dto.AdminBillingInvoiceDto
import org.commonlink.dto.BillingContestResultDto
import org.commonlink.dto.toAdminDto
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.service.accounting.AccountingOperationService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A curator's contestation of an association's invoice (billing sprint F6, plan F): the invoice list of an association,
 * contest, lift, and the pass step that cancels the scheduled debit of a contested invoice.
 *
 * While an invoice is contested nothing is debited, reminded nor announced for it
 * ([org.commonlink.repository.BillingInvoiceRepository.findToDebit], `findToRemind`,
 * [org.commonlink.repository.BillingInvoiceNoticeRepository.findToSend] leave it out); a debit failing meanwhile makes its
 * transition, its notice waits for the lifting. The transfer re-read still settles it when it is paid. Every change is
 * logged at `info` (curator id, invoice id).
 */
@Service
class BillingContestService(
    private val invoiceRepository: BillingInvoiceRepository,
    private val debitRepository: BillingDebitRepository,
    private val profileRepository: AssociationProfileRepository,
    private val contestStore: BillingContestStore,
    private val debitStore: BillingDebitStore,
    private val gateway: QontoGateway,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the changes; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /**
     * The invoices of association [associationId], most recent month first, each with its last debit (C13). Reads the
     * database only.
     *
     * @throws NotFoundException when the association does not exist.
     */
    @Transactional(readOnly = true)
    fun list(associationId: UUID): List<AdminBillingInvoiceDto> {
        if (!profileRepository.existsById(associationId)) throw NotFoundException("Association not found")
        val invoices = invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(associationId)
        if (invoices.isEmpty()) return emptyList()
        val lastDebits = debitRepository.findByInvoiceIdInOrderByCreatedAtAsc(invoices.map { it.id })
            .associateBy { it.invoiceId }
        return invoices.map { it.toAdminDto(lastDebits[it.id]) }
    }

    /**
     * Contests invoice [invoiceId] of association [associationId] for curator [curatorId] ([BillingContestStore.contest]).
     *
     * @return the invoice, and whether its last debit already left for the bank (no longer cancelable).
     */
    fun contest(associationId: UUID, invoiceId: UUID, curatorId: UUID): BillingContestResultDto {
        val contested = contestStore.contest(associationId, invoiceId, curatorId, now())
        log.info("Invoice {} contested by curator {} (debit already sent: {})", invoiceId, curatorId, contested.debitAlreadySent)
        return BillingContestResultDto(contested.invoice.toAdminDto(lastDebitOf(invoiceId)), contested.debitAlreadySent)
    }

    /**
     * Lifts the contestation of invoice [invoiceId] of association [associationId] for curator [curatorId]
     * ([BillingContestStore.lift]). Lifted too late for its debit: alerted (the finance team gives the prior notice by
     * hand and debits or asks for a transfer, C8).
     *
     * @return the invoice as it now stands.
     */
    fun lift(associationId: UUID, invoiceId: UUID, curatorId: UUID): AdminBillingInvoiceDto {
        val lifted = contestStore.lift(associationId, invoiceId, today(), now())
        log.info("Contestation of invoice {} lifted by curator {} (too late for its debit: {})", invoiceId, curatorId, lifted.tooLate)
        if (lifted.tooLate) {
            val invoice = lifted.invoice
            alert(
                TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, invoice, "motif CONTEST_LIFTED_TOO_LATE",
                "contestation levée après le jour du rappel du prélèvement du ${MonthlyInvoiceTexts.date(invoice.announcedSettlementDate!!)}",
                "facture « traitée à la main » : préavis de prélèvement à la main (10 jours) ou demande de virement",
            )
        }
        return lifted.invoice.toAdminDto(lastDebitOf(invoiceId))
    }

    /**
     * Pass step (F6 plan F): contested invoice [invoice], `DEBITING`, whose last debit is `SCHEDULED` → canceled at
     * Qonto, then its collection re-read: canceled (or none) → the debit `CANCELED`, the invoice `SENT` again
     * ([BillingDebitStore.cancelForContest]); otherwise it already left for the bank → alerted, the invoice follows its
     * debit. A collected debit or one being created: nothing.
     *
     * @return true when the debit was canceled by this call.
     */
    fun cancelContested(invoice: BillingInvoice, pass: BillingQontoContext.Pass): Boolean {
        val debit = lastDebitOf(invoice.id)?.takeIf { it.status == BillingDebitStatus.SCHEDULED } ?: return false
        val subscriptionId = debit.qontoSubscriptionId!!
        try {
            gateway.cancelDirectDebitSubscription(pass.accessToken, subscriptionId)
        } catch (ex: QontoUnavailableException) {
            log.warn("Debit {} of contested invoice {} not canceled yet: {}", debit.id, invoice.id, ex.javaClass.simpleName)
            return false
        } catch (ex: QontoRequestRefusedException) {
            // Already canceled by an earlier call whose answer was lost, or no longer cancelable: the collection decides.
            log.info("Debit {}: Qonto refuses the cancellation (HTTP {}), collection re-read", debit.id, ex.status)
        }
        val collection = gateway.listDirectDebitCollections(pass.accessToken, subscriptionId, 1).collections.firstOrNull()
        if (collection != null && collection.status != "canceled") {
            alert(
                TechnicalAlertKind.BILLING_DEBIT_WAITING, invoice, "contestée, prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)} parti",
                "facture contestée, mais son prélèvement est déjà parti vers la banque (échéance « ${collection.status} » chez Qonto)",
                "le prélèvement suit son cours ; si la contestation est fondée, rembourser l'association par virement à la main",
            )
            return false
        }
        if (!debitStore.cancelForContest(debit.id, now())) return false
        log.info("Debit {} of contested invoice {} canceled: SENT again", debit.id, invoice.id)
        return true
    }

    /** Last debit of invoice [invoiceId], null when never debited. */
    private fun lastDebitOf(invoiceId: UUID): BillingDebit? = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoiceId).lastOrNull()

    /** One settlement alert of [invoice] (J12). */
    private fun alert(kind: TechnicalAlertKind, invoice: BillingInvoice, motif: String, event: String, next: String) {
        val name = profileRepository.findById(invoice.associationId).map { it.name }.orElse("?")
        alerts.reportForSubject(kind, BillingDebitService.alertSubject(name, invoice, motif), MonthlyInvoiceIssueService.alertDetail(invoice, event, next))
    }

    /** The Paris day of now. */
    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), AccountingOperationService.ZONE)

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
