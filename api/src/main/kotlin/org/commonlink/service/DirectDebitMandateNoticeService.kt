package org.commonlink.service

import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.service.accounting.AccountingOperationService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** What [DirectDebitMandateNoticeService] did with one notice. */
enum class DirectDebitMandateNoticeOutcome {
    /** The e-mail left. */
    SENT,

    /** Not sent, and never will be: nothing is left to announce (no campaign suspended, no invoice to pay, or a new mandate). */
    CANCELED,

    /** Not sent this pass (lease of another instance, no address, no IBAN, SMTP failure): retried at the next pass. */
    WAITING,
}

/**
 * Sends the e-mails about a SEPA direct debit mandate queued by the billing pass (billing sprint F6 bis, plan F;
 * table `direct_debit_mandate_notices`), as a step of the debit pass ([BillingDebitService.runPending]), right after the
 * revocations are applied ([BillingRevocationService.apply]). Today: e-mail 7 of Julian's texts of 10/12/2026
 * ([DirectDebitMandateNoticeKind.REVOKED]). For each notice neither sent nor canceled, under a lease of [LEASE]
 * ([DirectDebitMandateNoticeStore.claim]), its content is computed when it leaves, from what is true at that moment:
 *
 * 1. a mandate signed since (`APPROVED`) → canceled: the collection resumed, the invoices due go to the new mandate
 *    (plan H);
 * 2. the collection is suspended when a campaign of the association is published or paused
 *    ([DirectDebitMandateRevocationGuard.PUBLISHED]); the invoices listed are those to pay by transfer, not contested
 *    ([BillingInvoiceRepository.findPayableByTransfer]); neither → canceled (paid by transfer meanwhile);
 * 3. no contact e-mail, or invoices to list without our IBAN → alerted (throttled) or logged, retried;
 * 4. the e-mail leaves ([EmailService.sendMandateRevoked]), then [DirectDebitMandateNoticeStore.markSent]; a failure
 *    releases the lease.
 */
@Service
class DirectDebitMandateNoticeService(
    private val noticeRepository: DirectDebitMandateNoticeRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val invoiceRepository: BillingInvoiceRepository,
    private val campaignRepository: CampaignRepository,
    private val profileRepository: AssociationProfileRepository,
    private val store: DirectDebitMandateNoticeStore,
    private val emailService: EmailService,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the leases and of the revocation day; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Lease of an instance on a notice, far above an SMTP sending. */
        val LEASE: Duration = Duration.ofMinutes(10)
    }

    /**
     * Sends the e-mails 7 due (see the class description). A failure on one notice is logged (id only), alerted, its
     * lease released, and the others go on; a lost Qonto connection ends the step.
     *
     * @param pass The pass's settlement account (our IBAN and BIC).
     * @return how many e-mails left.
     */
    fun sendDue(pass: BillingQontoContext.Pass): Int {
        var sent = 0
        noticeRepository.findToSend(DirectDebitMandateNoticeKind.REVOKED, now().minus(LEASE)).forEach { notice ->
            try {
                if (sendRevoked(notice, pass) == DirectDebitMandateNoticeOutcome.SENT) sent++
            } catch (ex: QontoNotConfiguredException) {
                store.release(notice.id, now())
                throw ex
            } catch (ex: QontoUnauthorizedException) {
                store.release(notice.id, now())
                throw ex
            } catch (ex: Exception) {
                log.warn("Mandate notice {} failed in the debit pass: {}", notice.id, ex.javaClass.simpleName)
                store.release(notice.id, now())
                alerts.reportForSubject(
                    TechnicalAlertKind.BILLING_DEBIT_STEP_FAILED,
                    "e-mail du mandat de prélèvement, échec inattendu ${ex.javaClass.simpleName}",
                    "avis ${notice.id} ; nouvel essai au passage suivant (journal : « failed in the debit pass »)",
                )
            }
        }
        return sent
    }

    /** E-mail 7 of [notice] (see the class description). */
    internal fun sendRevoked(notice: DirectDebitMandateNotice, pass: BillingQontoContext.Pass): DirectDebitMandateNoticeOutcome {
        if (!store.claim(notice.id, now(), now().minus(LEASE))) return DirectDebitMandateNoticeOutcome.WAITING
        val mandate = mandateRepository.findById(notice.mandateId).orElseThrow()
        val associationId = mandate.associationId
        if (mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) != null) {
            return cancel(notice, "a new mandate is signed")
        }
        val suspended = campaignRepository.existsByAssociationIdAndStatusIn(associationId, DirectDebitMandateRevocationGuard.PUBLISHED)
        val invoices = invoiceRepository.findPayableByTransfer(associationId)
        if (!suspended && invoices.isEmpty()) return cancel(notice, "nothing left to announce")
        val profile = profileRepository.findById(associationId).orElseThrow()
        val recipient = profile.contactEmail?.trim()?.ifEmpty { null }
        if (recipient == null) {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_DEBIT_WAITING,
                "association ${profile.name} ($associationId), e-mail 7 sans adresse",
                "aucune adresse de contact : e-mail de révocation du mandat de prélèvement non envoyé ; renseigner l'adresse " +
                    "de contact de l'association, nouvel essai à chaque passage",
            )
            return waiting(notice)
        }
        if (invoices.isNotEmpty() && pass.account.iban.isNullOrBlank()) {
            log.warn("Mandate notice {} waits: Qonto gives no IBAN for the settlement account", notice.id)
            return waiting(notice)
        }
        val email = MandateRevokedEmail(
            recipient = recipient,
            revokedOn = parisDay(mandate.revokedAt ?: now()),
            rejectedInvoiceNumber = notice.invoiceId?.let { invoiceRepository.findById(it).orElse(null)?.qontoInvoiceNumber },
            collectionSuspended = suspended,
            invoices = invoices.map { MandateRevokedEmail.Invoice(it.qontoInvoiceNumber!!, it.periodMonth, it.totalAmount) },
            creditorIban = if (invoices.isEmpty()) null else pass.account.iban,
            creditorBic = if (invoices.isEmpty()) null else pass.account.bic,
        )
        try {
            emailService.sendMandateRevoked(email)
        } catch (ex: Exception) {
            log.warn("Mandate notice {} not sent: {}", notice.id, ex.javaClass.simpleName)
            return waiting(notice)
        }
        store.markSent(notice.id, now())
        log.info("E-mail 7 of mandate {} sent ({} invoices, suspended: {})", mandate.id, invoices.size, suspended)
        return DirectDebitMandateNoticeOutcome.SENT
    }

    /** [notice] not sent this pass: lease released. */
    private fun waiting(notice: DirectDebitMandateNotice): DirectDebitMandateNoticeOutcome {
        store.release(notice.id, now())
        return DirectDebitMandateNoticeOutcome.WAITING
    }

    /** [notice] useless now: canceled. */
    private fun cancel(notice: DirectDebitMandateNotice, why: String): DirectDebitMandateNoticeOutcome {
        store.cancel(notice.id, now())
        log.info("Mandate notice {} canceled: {}", notice.id, why)
        return DirectDebitMandateNoticeOutcome.CANCELED
    }

    /** The Paris day of [instant]. */
    private fun parisDay(instant: Instant): LocalDate = LocalDate.ofInstant(instant, AccountingOperationService.ZONE)

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
