package org.commonlink.service

import org.commonlink.config.BillingProperties
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitReminderRepository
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
import java.util.UUID

/**
 * The reminder e-mail 5 days before a debit (billing sprint F5, plan F5.4, C86; text to be validated by Julian, C87):
 * one per association and debit date, listing every invoice announced as a direct debit on that date and still `SENT`
 * or `DEBITING`. Sent at the first pass from [BillingPeriod.REMINDER_DAYS] days before the date, and up to the day
 * before; it may leave before the debit is created (for the 15/01/2027: Sunday 10/01, creation on Monday 11/01).
 *
 * Only the invoices the mandate in force can debit are listed: an approved mandate with its RUM, signed before the day
 * their invoice e-mail left ([BillingDebitService.announcedByEmail], C76). None → no reminder (the debit step alerts).
 * No contact e-mail → no reminder, an alert.
 *
 * « One e-mail per association and date » is held by the primary key of `billing_debit_reminders`: the row is written
 * if absent, then taken with a lease of [LEASE]; the e-mail leaves, then `sent_at` is written. At least once: an
 * instance stopped between the SMTP sending and that write sends it again after the lease (accepted, as F4 C13). An
 * e-mail failure releases the lease: retried at the next pass.
 */
@Service
class BillingDebitReminderService(
    private val invoiceRepository: BillingInvoiceRepository,
    private val reminderRepository: BillingDebitReminderRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val profileRepository: AssociationProfileRepository,
    private val emailService: EmailService,
    private val alerts: TechnicalAlertService,
    private val properties: BillingProperties,
    private val creditor: SepaCreditorProperties,
    @Value("\${app.frontend-url}") private val frontendUrl: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the reminder days and of the leases; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Lease of an instance on a reminder. */
        val LEASE: Duration = Duration.ofMinutes(10)
    }

    /**
     * Sends the reminders due today (debit dates from tomorrow to [BillingPeriod.REMINDER_DAYS] days ahead). A failure
     * on one association is logged, alerted and the others go on.
     *
     * @return how many reminders left.
     */
    fun sendDue(): Int {
        val today = LocalDate.ofInstant(clock.instant(), AccountingOperationService.ZONE)
        val due = invoiceRepository.findToRemind(today.plusDays(1), today.plusDays(BillingPeriod.REMINDER_DAYS.toLong()))
        var sent = 0
        due.groupBy { it.associationId to it.announcedSettlementDate!! }.forEach { (key, invoices) ->
            try {
                if (remind(key.first, key.second, invoices)) sent++
            } catch (ex: Exception) {
                log.warn("Debit reminder of association {} on {} failed: {}", key.first, key.second, ex.javaClass.simpleName)
                alerts.reportForSubject(
                    TechnicalAlertKind.BILLING_DEBIT_STEP_FAILED,
                    "rappel de prélèvement, échec inattendu ${ex.javaClass.simpleName}",
                    "association ${key.first}, prélèvement du ${MonthlyInvoiceTexts.date(key.second)} ; nouvel essai au passage suivant",
                )
            }
        }
        return sent
    }

    /** The reminder of [associationId] on [collectionDate] for [invoices]; true when it left. */
    private fun remind(associationId: UUID, collectionDate: LocalDate, invoices: List<BillingInvoice>): Boolean {
        val mandate = mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED))
            ?.takeIf { !it.uniqueMandateReference.isNullOrBlank() } ?: return false
        val listed = invoices.filter { BillingDebitService.announcedByEmail(mandate, it.sentAt!!) }
        if (listed.isEmpty()) return false
        val profile = profileRepository.findById(associationId).orElseThrow()
        val recipient = profile.contactEmail?.trim()?.ifEmpty { null }
        if (recipient == null) {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_DEBIT_WAITING,
                "association ${profile.name} ($associationId), rappel du prélèvement du ${MonthlyInvoiceTexts.date(collectionDate)}",
                "aucune adresse de contact : rappel non envoyé ; le prélèvement a lieu quand même ; prochaine étape : renseigner l'adresse de contact",
            )
            return false
        }
        val now = now()
        reminderRepository.insertIfAbsent(associationId, collectionDate, now)
        if (reminderRepository.claim(associationId, collectionDate, now, now.minus(LEASE)) != 1) return false
        try {
            emailService.sendDirectDebitReminder(email(recipient, collectionDate, listed, mandate))
        } catch (ex: Exception) {
            log.warn("Debit reminder of association {} on {} not sent: {}", associationId, collectionDate, ex.javaClass.simpleName)
            reminderRepository.release(associationId, collectionDate)
            return false
        }
        reminderRepository.markSent(associationId, collectionDate, now(), listed.size)
        log.info("Debit reminder sent for association {} on {} ({} invoices)", associationId, collectionDate, listed.size)
        return true
    }

    /** The reminder e-mail of [invoices], debited on [collectionDate] under [mandate]. */
    private fun email(recipient: String, collectionDate: LocalDate, invoices: List<BillingInvoice>, mandate: DirectDebitMandate) =
        DirectDebitReminderEmail(
            recipient = recipient,
            collectionDate = collectionDate,
            invoices = invoices.map { DirectDebitReminderEmail.Invoice(it.qontoInvoiceNumber!!, it.periodMonth, it.totalAmount) },
            uniqueMandateReference = mandate.uniqueMandateReference!!,
            maskedIban = IbanMask.mask(mandate.iban) ?: DirectDebitMandatePdfService.NOT_PROVIDED,
            creditorName = creditor.name,
            creditorIcs = creditor.ics,
            dashboardUrl = frontendUrl.trimEnd('/') + properties.invoiceIssue.invoicesPagePath,
        )

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
