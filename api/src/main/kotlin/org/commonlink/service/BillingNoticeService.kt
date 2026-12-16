package org.commonlink.service

import org.commonlink.config.BillingProperties
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceNoticeRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.service.accounting.AccountingOperationService
import org.commonlink.util.IbanMask
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** What [BillingNoticeService] did with one notice. */
enum class BillingNoticeOutcome {
    /** The e-mail left; a presentation notice made its invoice `SENT` with the new date. */
    SENT,

    /** Not sent, and never will be: the invoice is paid at Qonto, not payable there, or has no mandate in force. */
    CANCELED,

    /** Not sent this pass (lease of another instance, contested, Qonto or SMTP unreachable, no address): retried. */
    WAITING,
}

/**
 * Sends the notices queued after a failed debit (billing sprint F6, plan C; e-mails 3 to 6 of Julian's texts of
 * 10/12/2026, and the `RETRY` notice of a debit not presented through no fault of the association), as a step of the debit pass ([BillingDebitService.runPending]), before the debits are created. For each
 * notice not sent, of an invoice not contested, under a lease of [LEASE] ([BillingNoticeStore.claim]):
 *
 * 1. the invoice must still wait for it (`NOTICE_DUE` for a presentation, `TRANSFER_DUE` for a transfer), not be
 *    contested, and no longer be marked paid at Qonto by CommonLink (a reversal waits for `unmark_as_paid`); otherwise
 *    the notice waits or is canceled;
 * 2. the Qonto invoice is re-read: `paid` → the invoice is `PAID` (a transfer arrived), the notice canceled; neither
 *    `unpaid` nor `paid` → `SETTLEMENT_FAILED` (`QONTO_INVOICE_NOT_PAYABLE`), alerted;
 * 3. a presentation: its date is the one already fixed when still at least 10 days ahead, else
 *    [BillingPeriod.postponementDateOf] for a `POSTPONED` notice (presentation 3) and a `RETRY` (the 15th, whatever its
 *    presentation: Klem, 16/12/2026), [BillingPeriod.representationDateOf] for the others (`REFUSED`, `REFUNDED`), written before the e-mail (C5); the mandate is re-read at Qonto and must be in force at that date
 *    ([BillingDebitService.usable]) — otherwise `TRANSFER_DUE` (`NO_MANDATE_IN_FORCE`), alerted, no e-mail (e-mail 7 of
 *    F6 bis covers a revocation); a mandate signed today waits for tomorrow, so that the debit's own check
 *    ([BillingDebitService.announcedByEmail]) accepts it;
 * 4. no contact e-mail → alerted, retried; the e-mail leaves ([EmailService.sendDebitNotice] or
 *    [EmailService.sendTransferDue]), then [BillingNoticeStore.markSent]. An e-mail failure releases the lease.
 *
 * Every date is at least [BillingPeriod.MIN_NOTICE_DAYS] days after the e-mail, so its reminder day is always after the
 * notice: a presentation never joins a date whose reminder already left (C10).
 */
@Service
class BillingNoticeService(
    private val invoiceRepository: BillingInvoiceRepository,
    private val debitRepository: BillingDebitRepository,
    private val noticeRepository: BillingInvoiceNoticeRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val profileRepository: AssociationProfileRepository,
    private val mandateService: DirectDebitMandateService,
    private val debitStore: BillingDebitStore,
    private val store: BillingNoticeStore,
    private val emailService: EmailService,
    private val gateway: QontoGateway,
    private val alerts: TechnicalAlertService,
    private val properties: BillingProperties,
    @Value("\${app.frontend-url}") private val frontendUrl: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the dates and of the leases; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Lease of an instance on a notice, far above Qonto's read timeout and an SMTP sending. */
        val LEASE: Duration = Duration.ofMinutes(10)
    }

    /**
     * Sends the notices due (see the class description). A failure on one notice is logged (id only), alerted, its lease
     * released, and the others go on; a lost Qonto connection ends the step.
     *
     * @return how many e-mails left.
     */
    fun sendDue(pass: BillingQontoContext.Pass): Int {
        var sent = 0
        noticeRepository.findToSend(now().minus(LEASE)).forEach { notice ->
            try {
                if (send(notice, pass) == BillingNoticeOutcome.SENT) sent++
            } catch (ex: QontoNotConfiguredException) {
                store.release(notice.id, now())
                throw ex
            } catch (ex: QontoUnauthorizedException) {
                store.release(notice.id, now())
                throw ex
            } catch (ex: Exception) {
                log.warn("Notice {} failed in the debit pass: {}", notice.id, ex.javaClass.simpleName)
                store.release(notice.id, now())
                alerts.reportForSubject(
                    TechnicalAlertKind.BILLING_DEBIT_STEP_FAILED,
                    "avis après un prélèvement en échec, échec inattendu ${ex.javaClass.simpleName}",
                    "avis ${notice.id} ; nouvel essai au passage suivant (journal : « failed in the debit pass »)",
                )
            }
        }
        return sent
    }

    /** One notice (see the class description). */
    internal fun send(notice: BillingInvoiceNotice, pass: BillingQontoContext.Pass): BillingNoticeOutcome {
        if (!store.claim(notice.id, now(), now().minus(LEASE))) return BillingNoticeOutcome.WAITING
        val invoice = invoiceRepository.findById(notice.invoiceId).orElseThrow()
        val expected = if (notice.kind == BillingInvoiceNoticeKind.TRANSFER) BillingInvoiceStatus.TRANSFER_DUE else BillingInvoiceStatus.NOTICE_DUE
        if (invoice.status != expected) {
            store.cancel(notice.id, now())
            log.info("Notice {} canceled: invoice {} is {}", notice.id, invoice.id, invoice.status)
            return BillingNoticeOutcome.CANCELED
        }
        if (invoice.contestedAt != null || invoice.qontoMarkedPaidAt != null) return waiting(notice)
        val qontoInvoice = try {
            gateway.getInvoice(pass.accessToken, invoice.qontoInvoiceId!!)
        } catch (ex: QontoUnavailableException) {
            log.warn("Notice {} waits: Qonto did not answer the invoice re-read ({})", notice.id, ex.javaClass.simpleName)
            return waiting(notice)
        } catch (ex: QontoRequestRefusedException) {
            return notPayable(notice, invoice, "Qonto refuse la relecture de la facture (HTTP ${ex.status})")
        }
        when (qontoInvoice.status) {
            "unpaid" -> Unit
            "paid" -> {
                if (debitStore.markPaidAtQonto(invoice.id, BillingDebitService.paidAtOf(qontoInvoice.paidAt, now()), now())) {
                    log.info("Invoice {} paid at Qonto before its notice: notice canceled", invoice.id)
                }
                return BillingNoticeOutcome.CANCELED
            }
            else -> return notPayable(notice, invoice, "facture « ${qontoInvoice.status} » chez Qonto")
        }
        val recipient = profileRepository.findById(invoice.associationId).orElseThrow().contactEmail?.trim()?.ifEmpty { null }
        return if (notice.kind == BillingInvoiceNoticeKind.TRANSFER) {
            transfer(notice, invoice, recipient, pass)
        } else {
            presentation(notice, invoice, recipient)
        }
    }

    /** E-mail 6 of [invoice] to [recipient]. */
    private fun transfer(notice: BillingInvoiceNotice, invoice: BillingInvoice, recipient: String?, pass: BillingQontoContext.Pass): BillingNoticeOutcome {
        if (recipient == null) return noAddress(notice, invoice)
        val iban = pass.account.iban ?: return waiting(notice).also {
            log.warn("Notice {} waits: Qonto gives no IBAN for the settlement account", notice.id)
        }
        // A TRANSFER notice always follows a failed debit (BillingDebitStore.toTransfer): only a RETRY has none.
        val failedDebit = debitRepository.findById(notice.debitId!!).orElseThrow()
        val email = TransferDueEmail(
            recipient = recipient,
            invoiceNumber = invoice.qontoInvoiceNumber!!,
            billedMonth = invoice.periodMonth,
            totalAmount = invoice.totalAmount,
            failedCollectionDate = failedDebit.collectionDate,
            creditorIban = iban,
            creditorBic = pass.account.bic,
        )
        if (!deliver(notice) { emailService.sendTransferDue(email) }) return BillingNoticeOutcome.WAITING
        store.markSent(notice.id, null, now())
        log.info("Transfer request of invoice {} sent", invoice.id)
        return BillingNoticeOutcome.SENT
    }

    /** E-mail 3, 4 or 5, or the `RETRY` e-mail, of [invoice] to [recipient]: the notice of its next presentation. */
    private fun presentation(notice: BillingInvoiceNotice, invoice: BillingInvoice, recipient: String?): BillingNoticeOutcome {
        val today = today()
        // By kind, not by presentation: a RETRY keeps the invoice's presentation and goes to the 15th, like a postponement
        // (Klem, 16/12/2026: a lasting error on our side presents the invoice again once a month, not every two weeks).
        val date = notice.collectionDate?.takeIf { !it.isBefore(today.plusDays(BillingPeriod.MIN_NOTICE_DAYS.toLong())) }
            ?: if (notice.kind == BillingInvoiceNoticeKind.POSTPONED || notice.kind == BillingInvoiceNoticeKind.RETRY) {
                BillingPeriod.postponementDateOf(today)
            } else {
                BillingPeriod.representationDateOf(today)
            }
        val approved = mandateRepository.findFirstByAssociationIdAndStatusIn(invoice.associationId, listOf(DirectDebitMandateStatus.APPROVED))
        if (approved != null) {
            try {
                mandateService.reRead(approved.id!!)
            } catch (ex: QontoUnauthorizedException) {
                throw ex
            } catch (ex: QontoException) {
                log.warn("Notice {} waits: Qonto did not answer the mandate re-read ({})", notice.id, ex.javaClass.simpleName)
                return waiting(notice)
            } catch (ex: DirectDebitMandateVanishedException) {
                log.warn("Notice {} waits: Qonto no longer finds the mandate", notice.id)
                return waiting(notice)
            }
        }
        val mandate = mandateRepository.findFirstByAssociationIdAndStatusIn(invoice.associationId, listOf(DirectDebitMandateStatus.APPROVED))
            ?.takeIf { BillingDebitService.usable(it, date) }
            ?: return noMandate(notice, invoice, date)
        if (!BillingDebitService.announcedByEmail(mandate, now())) {
            log.info("Notice {} waits: its mandate was signed today", notice.id)
            return waiting(notice)
        }
        if (recipient == null) return noAddress(notice, invoice)
        if (notice.collectionDate != date) store.fixDate(notice.id, date, now())
        val email = noticeEmail(notice, invoice, recipient, date, mandate)
        if (!deliver(notice) { emailService.sendDebitNotice(email) }) return BillingNoticeOutcome.WAITING
        store.markSent(notice.id, date, now())
        log.info("Notice {} of invoice {} sent: presentation {} on {}", notice.kind, invoice.id, notice.presentation, date)
        return BillingNoticeOutcome.SENT
    }

    /**
     * The e-mail of presentation notice [notice] of [invoice] on [date] under [mandate]. The failed debit is read for a
     * `REFUSED` notice only (the bank's reason may ask for another account); a `RETRY` may have none.
     */
    private fun noticeEmail(notice: BillingInvoiceNotice, invoice: BillingInvoice, recipient: String, date: LocalDate, mandate: DirectDebitMandate): DebitNoticeEmail {
        val postponed = notice.kind == BillingInvoiceNoticeKind.POSTPONED
        val failedDebit = if (notice.kind == BillingInvoiceNoticeKind.REFUSED) debitRepository.findById(notice.debitId!!).orElseThrow() else null
        return DebitNoticeEmail(
            recipient = recipient,
            kind = notice.kind,
            invoiceNumber = invoice.qontoInvoiceNumber!!,
            billedMonth = invoice.periodMonth,
            totalAmount = invoice.totalAmount,
            collectionDate = date,
            maskedIban = IbanMask.mask(mandate.iban) ?: DirectDebitMandatePdfService.NOT_PROVIDED,
            uniqueMandateReference = mandate.uniqueMandateReference!!,
            asksForAnotherAccount = failedDebit != null &&
                BillingDebitFailureClassifier.asksForAnotherAccount(failedDebit.statusReasonCode, failedDebit.statusReasonGroup),
            alongsideMonth = if (postponed || notice.kind == BillingInvoiceNoticeKind.RETRY) {
                invoiceRepository.findAnnouncedOn(invoice.associationId, date, invoice.id).firstOrNull()?.periodMonth
            } else {
                null
            },
            transferDeadline = if (postponed) BillingPeriod.transferDeadlineOf(date) else null,
            invoicesPageUrl = if (postponed) frontendUrl.trimEnd('/') + properties.invoiceIssue.invoicesPagePath else null,
        )
    }

    /** Sends one e-mail of [notice]; a failure releases the lease. */
    private fun deliver(notice: BillingInvoiceNotice, send: () -> Unit): Boolean =
        try {
            send()
            true
        } catch (ex: Exception) {
            log.warn("Notice {} not sent: {}", notice.id, ex.javaClass.simpleName)
            store.release(notice.id, now())
            false
        }

    /** [notice] not sent this pass: lease released. */
    private fun waiting(notice: BillingInvoiceNotice): BillingNoticeOutcome {
        store.release(notice.id, now())
        return BillingNoticeOutcome.WAITING
    }

    /** No mandate in force for the presentation of [invoice] on [date]: `TRANSFER_DUE`, alerted once. */
    private fun noMandate(notice: BillingInvoiceNotice, invoice: BillingInvoice, date: LocalDate): BillingNoticeOutcome {
        if (store.noMandate(notice.id, now())) {
            alert(
                TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, invoice, "sans mandat pour la présentation ${notice.presentation}",
                "aucun mandat de prélèvement en vigueur au ${MonthlyInvoiceTexts.date(date)} pour la nouvelle présentation (révoqué, annulé ou caduc)",
                "facture « à régler par virement » ; aucun e-mail automatique : prévenir l'association (référence du virement : numéro de facture)",
            )
        }
        return BillingNoticeOutcome.CANCELED
    }

    /** The Qonto invoice of [invoice] is not payable: by hand, alerted once. */
    private fun notPayable(notice: BillingInvoiceNotice, invoice: BillingInvoice, event: String): BillingNoticeOutcome {
        if (store.notPayable(notice.id, now())) {
            alert(
                TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, invoice, "motif QONTO_INVOICE_NOT_PAYABLE",
                "$event ; aucun avis envoyé à l'association",
                "vérifier la facture dans Qonto et traiter à la main avec l'association",
            )
        }
        return BillingNoticeOutcome.CANCELED
    }

    /** No contact e-mail for [invoice]'s association: alerted (throttled), retried at each pass. */
    private fun noAddress(notice: BillingInvoiceNotice, invoice: BillingInvoice): BillingNoticeOutcome {
        alert(
            TechnicalAlertKind.BILLING_DEBIT_WAITING, invoice, "avis sans adresse",
            "aucune adresse de contact : avis « ${notice.kind} » non envoyé",
            "renseigner l'adresse de contact de l'association ; nouvel essai à chaque passage",
        )
        return waiting(notice)
    }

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
