package org.commonlink.service

import org.commonlink.config.BillingProperties
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.service.accounting.AccountingOperationService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What [BillingDebitService] did with one invoice or one uncertain debit. */
enum class BillingDebitOutcome {
    /** Created at Qonto (`SCHEDULED`), or found there after an uncertain creation. */
    SCHEDULED,

    /** Qonto already showed the invoice paid: `PAID`, no debit. */
    PAID_AT_QONTO,

    /**
     * Not debited this time, alerted: by hand (`SETTLEMENT_FAILED`: no mandate, mandate replaced, not payable), or
     * presented again through no fault of the association (`NOTICE_DUE`, notice `RETRY`: too late, refused by Qonto,
     * another amount).
     */
    NOT_PRESENTED,

    /** Qonto did not answer: retried at the next pass (within the window), or searched for after the lease. */
    WAITING,

    /** Nothing to do (another instance took it, or the lease of another instance is running). */
    SKIPPED,
}

/** Summary of one debit pass. */
data class BillingDebitPassReport(
    val markedUnpaid: Int,
    val bankRevocations: Int,
    val revocations: Int,
    val takenUp: Int,
    val mandateNotices: Int,
    val transfers: Int,
    val contestCancels: Int,
    val reminders: Int,
    val notices: Int,
    val creations: Map<BillingDebitOutcome, Int>,
    val changes: Map<BillingDebitChange, Int>,
    val markedPaid: Int,
    val failed: Int,
    val suspensionsLifted: Int = 0,
)

/**
 * Debits CommonLink's monthly invoices announced as a direct debit (billing sprint F5, plan F5.1 and F5.2), run by
 * [MonthlyInvoiceScheduler] after the issue pass. [runPending], no transaction:
 * 1. `app.billing.debit.enabled` false → nothing (C90);
 * 2. one token and settlement account per pass ([BillingQontoContext.open]);
 * 3. the invoices whose debit was reversed marked unpaid again at Qonto ([BillingDebitFollower.unmarkPaid], F6: our
 *    own « paid » must not be read as a transfer), then the mandates the bank revoked (a debit rejected MD01 or AC06)
 *    canceled at Qonto ([BillingRevocationService.cancelRevokedByBank], F6 bis), then the revoked mandates' effects
 *    applied ([BillingRevocationService.apply], F6 bis: invoices due by transfer, scheduled debits canceled, e-mail 7
 *    queued), the invoices due taken up on the mandates newly signed ([BillingNewMandateStore.takeUp], F6 bis plan H;
 *    a mandate signed while its association is suspended for non-payment alerted to finances@ once,
 *    [BillingSuspensionService.alertMandateSignedWhileSuspended]) and the e-mails about the mandates sent ([DirectDebitMandateNoticeService.sendDue]: e-mail 7, new mandate),
 *    then the invoices still due re-read at Qonto, at most once an hour,
 *    looking for a transfer that paid them ([BillingTransferWatcher.check], F6), before anything is announced or
 *    debited for them; then the scheduled debits of the contested invoices canceled
 *    ([BillingContestService.cancelContested], F6);
 * 4. reminders 5 days before ([BillingDebitReminderService.sendDue]), then the notices queued after a failed debit
 *    ([BillingNoticeService.sendDue], F6: next presentation, postponement, transfer);
 * 5. creation of the debits whose window has opened ([create]), then the uncertain ones taken back ([resume]);
 * 6. re-read of the debits' outcome ([BillingDebitFollower.follow]), then the invoices to mark paid at Qonto (no
 *    automatic end of the mandate afterwards: Julian, 15/12, option 2);
 * 7. the suspensions for non-payment lifted when nothing of their association is due any more: no invoice « à régler
 *    par virement », none taken up on a new mandate and unpaid ([BillingSuspensionService.liftIfNothingDue], billing
 *    sprint part 2, point 4, rule C of 17/12/2026: database only, so it runs even when
 *    the Qonto connection was lost during the steps above; not when the debits are off or Qonto is not usable at the
 *    start of the pass), each alerted to finances@;
 * 8. a summary at `info`. An unexpected failure on one row is logged (id only), alerted, and the others go on; a lost
 *    connection ends the Qonto steps.
 *
 * **Creation** of a `SENT` invoice's debit, on its announced date as is (C75), from the
 * [BillingPeriod.DEBIT_CREATION_BUSINESS_DAYS]th business day before it to the
 * [BillingPeriod.LAST_DEBIT_CREATION_BUSINESS_DAYS]th (C74):
 * - after the window → presented again through no fault of the association ([BillingDebitStore.retryBeforeDebit]:
 *   `NOTICE_DUE`, notice `RETRY`, presentation not counted; Julian, 15/12/2026), alerted;
 * - the association's approved mandate is re-read at Qonto, then in the database (C76): approved, with its RUM and ids,
 *   not lapsed at the debit date, and the one the invoice was announced on ([announcedFor]): the mandate it was taken
 *   up on after a new signature (F6 bis), otherwise one signed (UTC day) strictly before the Paris day our invoice
 *   e-mail left ([announcedByEmail]). Otherwise `NO_MANDATE_IN_FORCE`, or `MANDATE_REPLACED` (its RUM and account were
 *   never notified). Qonto unreachable → retried at the next pass; alerted on the last day.
 *   **Limit**: a mandate signed before the e-mail but applied here more than a day later (webhook lost) would pass; the
 *   hourly re-read of pending mandates makes it very unlikely;
 * - the Qonto invoice is re-read (C77): `paid` → `PAID` without debit; other than `unpaid` → `QONTO_INVOICE_NOT_PAYABLE`;
 * - the debit row is written `REQUESTED` and the invoice `DEBITING` **before** the call (C78), then the one-off debit is
 *   created (amount = the invoice's amount including VAT, reference = its number, no Qonto e-mail): the amount Qonto
 *   returns equals ours → `SCHEDULED`; otherwise canceled at Qonto at once and presented again (C79). Refused by Qonto
 *   → presented again. Both: notice `RETRY`, presentation not counted, alerted. Unreachable → stays `REQUESTED`.
 *
 * **Resumption** of a `REQUESTED` debit once its lease ([LEASE]) has ended: Qonto's subscriptions with its reference,
 * mandate and date ([QontoGateway.findSubscriptions]). One → adopted (amount checked); none → created again while the
 * window is open, presented again after it (notice `RETRY` on this debit); several → the oldest adopted, the others canceled at Qonto at once,
 * alerted ([TechnicalAlertKind.BILLING_DEBIT_DUPLICATE_CANCELED]). **Remaining risk**: an uncertain creation that Qonto
 * still does not list 10 minutes later would be created again; the API offers no other way to see it.
 *
 * Every settlement alert goes to the technical mailbox and to finances@ when set (C85): association, invoice number,
 * amount, what happened, next step (J12); never an e-mail, an IBAN nor a SIREN. A later presentation (F6) is created
 * by the same steps once its notice has made the invoice `SENT` again with the new date; the mandate must then have been
 * signed before the Paris day of that notice ([BillingInvoice.announcedAt]). A contested invoice is never debited.
 */
@Service
class BillingDebitService(
    private val invoiceRepository: BillingInvoiceRepository,
    private val debitRepository: BillingDebitRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val profileRepository: AssociationProfileRepository,
    private val mandateService: DirectDebitMandateService,
    private val store: BillingDebitStore,
    private val follower: BillingDebitFollower,
    private val reminderService: BillingDebitReminderService,
    private val noticeService: BillingNoticeService,
    private val transferWatcher: BillingTransferWatcher,
    private val contestService: BillingContestService,
    private val revocationService: BillingRevocationService,
    private val mandateNoticeService: DirectDebitMandateNoticeService,
    private val newMandateStore: BillingNewMandateStore,
    private val suspensionService: BillingSuspensionService,
    private val qontoContext: BillingQontoContext,
    private val gateway: QontoGateway,
    private val alerts: TechnicalAlertService,
    private val properties: BillingProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the windows and of the leases; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Lease of an instance on a debit, far above Qonto's read timeout (as F4). */
        val LEASE: Duration = Duration.ofMinutes(10)

        /**
         * Next step of the alert of a debit presented again through no fault of the association (notice `RETRY`; Julian,
         * 15/12/2026). Shared with [BillingDebitFollower] and [BillingContestService].
         */
        const val RETRY_NEXT_STEP =
            "nouvelle présentation (au moins 10 jours après l'e-mail) annoncée par e-mail à l'association, pour le même montant ; " +
                "ne compte pas dans ses trois présentations, aucun virement demandé ; vérifier la cause chez Qonto ou de notre côté"

        /** `SCHEDULED` and `COLLECTED` debits are re-read at most this often (C80). */
        val FOLLOW_INTERVAL: Duration = Duration.ofHours(1)

        /** `SETTLED` debits are re-read at most this often… */
        val SETTLED_FOLLOW_INTERVAL: Duration = Duration.ofDays(1)

        /** …for this many days after their date: a debtor can ask a refund for 8 weeks (C80). */
        const val SETTLED_FOLLOW_DAYS = 70L

        /**
         * Upper bound, in calendar days, of the dates whose creation window may be open today: the
         * [BillingPeriod.DEBIT_CREATION_BUSINESS_DAYS] business days before a date never span more than this.
         */
        private const val WINDOW_SPAN_DAYS = 14L

        /**
         * Whether [mandate] can debit an invoice whose announcing e-mail left at [sentAt] (C76): signed (UTC day, as the
         * mandate tab and PDF show it) strictly before the Paris day of [sentAt]. Signed the same day = after: its RUM and
         * account may not be the ones the e-mail announced. The announcing e-mail is the invoice e-mail, or since F6 the
         * notice of a later presentation ([BillingInvoice.announcedAt]). Shared with the reminder
         * ([BillingDebitReminderService]) and the notices ([BillingNoticeService]).
         */
        fun announcedByEmail(mandate: DirectDebitMandate, sentAt: Instant): Boolean {
            val signedOn = DirectDebitMandateStandingService.signedOn(mandate.signedAt) ?: return false
            return signedOn.isBefore(BillingPeriod.dayOf(sentAt))
        }

        /**
         * Whether [mandate] is the one [invoice] (announced, `SENT` or `DEBITING`) was announced on: the mandate it was
         * taken up on after a new signature (F6 bis plan H, `announced_mandate_id`: its e-mail left after that signature,
         * possibly the same day), otherwise the date rule of [announcedByEmail] on [BillingInvoice.announcedAt]. Shared
         * with the reminder ([BillingDebitReminderService]) and the take-up of a new mandate ([BillingNewMandateStore]).
         */
        fun announcedFor(mandate: DirectDebitMandate, invoice: BillingInvoice): Boolean =
            invoice.announcedMandateId?.let { it == mandate.id } ?: announcedByEmail(mandate, invoice.announcedAt()!!)

        /**
         * Subject of a settlement alert: the association, the invoice number and the [motif]; part of the throttling key
         * of [TechnicalAlertService.reportForSubject], so that a new event on the same invoice is still alerted.
         */
        fun alertSubject(associationName: String, invoice: BillingInvoice, motif: String): String =
            "association $associationName (${invoice.associationId}), facture n° ${invoice.qontoInvoiceNumber}, $motif"

        /**
         * Whether [mandate] is in force for a debit on [date] (C76): approved, complete, not lapsed by then. Shared with
         * the notices of later presentations ([BillingNoticeService]).
         */
        fun usable(mandate: DirectDebitMandate, date: LocalDate): Boolean =
            mandate.status == DirectDebitMandateStatus.APPROVED &&
                !mandate.uniqueMandateReference.isNullOrBlank() &&
                mandate.qontoMandateId != null && mandate.qontoClientId != null &&
                DirectDebitMandateStandingService.lapsesOn(mandate).isAfter(date)

        /**
         * Qonto's `paid_at` of an invoice as an instant: a date-time as sent, or the start (Paris) of a bare date; [now]
         * when absent or unreadable (the payment is certain, its time is not).
         */
        fun paidAtOf(paidAt: String?, now: Instant): Instant {
            if (paidAt.isNullOrBlank()) return now
            return runCatching { OffsetDateTime.parse(paidAt).toInstant().truncatedTo(ChronoUnit.MICROS) }
                .recoverCatching { AccountingOperationService.startOf(LocalDate.parse(paidAt.take(10))) }
                .getOrElse { now }
        }
    }

    /**
     * One debit pass (see the class description).
     *
     * @return the pass's report, or null when the debits are off or Qonto is not usable.
     */
    fun runPending(): BillingDebitPassReport? {
        if (!properties.debit.enabled) return null
        val pass = qontoContext.open() ?: return null
        val creations = mutableMapOf<BillingDebitOutcome, Int>()
        val changes = mutableMapOf<BillingDebitChange, Int>()
        var markedUnpaid = 0
        var bankRevocations = 0
        var revocations = 0
        var takenUp = 0
        var mandateNotices = 0
        var transfers = 0
        var contestCancels = 0
        var reminders = 0
        var notices = 0
        var markedPaid = 0
        var failed = 0
        var suspensionsLifted = 0
        try {
            invoiceRepository.findToUnmarkPaid().forEach { invoice ->
                if (!runOne(invoice.id) { if (follower.unmarkPaid(invoice, pass.accessToken)) markedUnpaid++ }) failed++
            }
            revocationService.findRevokedByBank().forEach { debit ->
                if (!runOne(debit.id) { if (revocationService.cancelRevokedByBank(debit)) bankRevocations++ }) failed++
            }
            mandateRepository.findRevokedToApply(DirectDebitMandateEndReason.REVOCATIONS).forEach { mandate ->
                if (!runOne(mandate.id!!) { if (revocationService.apply(mandate, pass)) revocations++ }) failed++
            }
            mandateRepository.findApprovedDueToAnnounce().forEach { mandate ->
                if (!runOne(mandate.id!!) {
                        val taken = newMandateStore.takeUp(mandate.id!!, now())
                        if (taken != null) {
                            takenUp += taken
                            // Once per mandate: takeUp answers non-null only the first time (due_announced_at).
                            suspensionService.alertMandateSignedWhileSuspended(mandate)
                        }
                    }
                ) {
                    failed++
                }
            }
            mandateNotices = mandateNoticeService.sendDue(pass)
            invoiceRepository.findToCheckAtQonto(now().minus(BillingTransferWatcher.CHECK_INTERVAL)).forEach { invoice ->
                if (!runOne(invoice.id) { if (transferWatcher.check(invoice, pass) == BillingTransferOutcome.SETTLED) transfers++ }) failed++
            }
            invoiceRepository.findContestedDebiting().forEach { invoice ->
                if (!runOne(invoice.id) { if (contestService.cancelContested(invoice, pass)) contestCancels++ }) failed++
            }
            reminders = reminderService.sendDue()
            notices = noticeService.sendDue(pass)
            val today = today()
            invoiceRepository.findToDebit(today.plusDays(WINDOW_SPAN_DAYS))
                .filter { !BillingPeriod.debitCreationDayOf(it.announcedSettlementDate!!).isAfter(today) }
                .forEach { invoice -> if (!runOne(invoice.id) { creations.merge(create(invoice, pass), 1, Int::plus) }) failed++ }
            val now = now()
            debitRepository.findRequestedToResume(now.minus(LEASE)).forEach { debit ->
                if (!runOne(debit.id) { creations.merge(resume(debit, pass), 1, Int::plus) }) failed++
            }
            debitRepository.findToFollow(now.minus(FOLLOW_INTERVAL), now.minus(SETTLED_FOLLOW_INTERVAL), today.minusDays(SETTLED_FOLLOW_DAYS))
                .forEach { debit -> if (!runOne(debit.id) { changes.merge(follower.follow(debit, pass.accessToken), 1, Int::plus) }) failed++ }
            invoiceRepository.findToMarkPaid().forEach { invoice ->
                if (!runOne(invoice.id) { if (follower.markPaid(invoice, pass.accessToken)) markedPaid++ }) failed++
            }
        } catch (ex: QontoNotConfiguredException) {
            qontoContext.notReady("la connexion Qonto de CommonLink n'est plus utilisable (${ex.javaClass.simpleName})")
        } catch (ex: QontoUnauthorizedException) {
            qontoContext.notReady("Qonto refuse le jeton de CommonLink (${ex.javaClass.simpleName})")
        }
        // Database only: after the Qonto steps (a transfer seen or a new mandate taken up may have settled the last invoice
        // due), and even when the connection was lost in them.
        suspensionService.suspendedAssociationIds().forEach { associationId ->
            if (!runOne(associationId) { if (suspensionService.liftIfNothingDue(associationId)) suspensionsLifted++ }) failed++
        }
        val report = BillingDebitPassReport(
            markedUnpaid, bankRevocations, revocations, takenUp, mandateNotices, transfers, contestCancels, reminders, notices, creations,
            changes, markedPaid, failed, suspensionsLifted,
        )
        log.info(
            "Debit pass: {} marked unpaid, {} mandates revoked by the bank canceled, {} revocations applied, {} invoices taken up on a new mandate, " +
                "{} mandate e-mails, {} paid by transfer, {} contest cancels, {} reminders, {} notices, creations {}, changes {}, " +
                "{} marked paid, {} suspensions lifted, {} failed",
            markedUnpaid, bankRevocations, revocations, takenUp, mandateNotices, transfers, contestCancels, reminders, notices, creations,
            changes, markedPaid, suspensionsLifted, failed,
        )
        return report
    }

    /**
     * Runs [block] for row [id]; an unexpected failure is logged (id and exception class), alerted (subject = the
     * exception class, as the issue pass), and the pass goes on. A lost connection ends the pass.
     *
     * @return false when [block] failed.
     */
    private fun runOne(id: UUID, block: () -> Unit): Boolean =
        try {
            block()
            true
        } catch (ex: QontoNotConfiguredException) {
            throw ex
        } catch (ex: QontoUnauthorizedException) {
            throw ex
        } catch (ex: Exception) {
            log.warn("Row {} failed in the debit pass: {}", id, ex.javaClass.simpleName)
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_DEBIT_STEP_FAILED,
                "échec inattendu ${ex.javaClass.simpleName}",
                "première ligne touchée : $id ; nouvel essai au passage suivant (journal : « failed in the debit pass »)",
            )
            false
        }

    /** The creation of [invoice]'s debit (see the class description). */
    internal fun create(invoice: BillingInvoice, pass: BillingQontoContext.Pass): BillingDebitOutcome {
        val date = invoice.announcedSettlementDate!!
        val today = today()
        val lastDay = BillingPeriod.lastDebitCreationDayOf(date)
        if (today.isAfter(lastDay)) {
            if (store.retryBeforeDebit(invoice.id, now())) {
                alertRetry(invoice, "trop tard pour le prélèvement du ${MonthlyInvoiceTexts.date(date)}",
                    "prélèvement du ${MonthlyInvoiceTexts.date(date)} pas créé chez Qonto avant le ${MonthlyInvoiceTexts.date(lastDay)}")
            }
            return BillingDebitOutcome.NOT_PRESENTED
        }
        val approved = mandateRepository.findFirstByAssociationIdAndStatusIn(invoice.associationId, listOf(DirectDebitMandateStatus.APPROVED))
            ?: return notPresented(invoice, BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE, "aucun mandat de prélèvement en vigueur")
        try {
            mandateService.reRead(approved.id!!)
        } catch (ex: QontoUnauthorizedException) {
            throw ex
        } catch (ex: QontoException) {
            return waiting(invoice, lastDay, "Qonto n'a pas répondu à la relecture du mandat (${ex.javaClass.simpleName})")
        } catch (ex: DirectDebitMandateVanishedException) {
            return waiting(invoice, lastDay, "Qonto ne trouve plus le mandat (${ex.javaClass.simpleName})")
        }
        val mandate = mandateRepository.findFirstByAssociationIdAndStatusIn(invoice.associationId, listOf(DirectDebitMandateStatus.APPROVED))
            ?.takeIf { usable(it, date) }
            ?: return notPresented(invoice, BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE,
                "aucun mandat de prélèvement en vigueur au ${MonthlyInvoiceTexts.date(date)} (révoqué, annulé, caduc ou incomplet)")
        if (!announcedFor(mandate, invoice)) {
            return notPresented(invoice, BillingInvoiceSettlementProblem.MANDATE_REPLACED,
                "mandat signé après l'e-mail qui a annoncé ce prélèvement : son compte et sa référence (RUM) n'ont pas été notifiés 10 jours avant")
        }
        val qontoInvoice = try {
            gateway.getInvoice(pass.accessToken, invoice.qontoInvoiceId!!)
        } catch (ex: QontoUnavailableException) {
            return waiting(invoice, lastDay, "Qonto n'a pas répondu à la relecture de la facture (${ex.javaClass.simpleName})")
        } catch (ex: QontoRequestRefusedException) {
            return notPresented(invoice, BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE,
                "Qonto refuse la relecture de la facture (HTTP ${ex.status})")
        }
        when (qontoInvoice.status) {
            "unpaid" -> Unit
            "paid" -> {
                if (store.markPaidAtQonto(invoice.id, paidAtOf(qontoInvoice.paidAt), now())) {
                    log.info("Invoice {} already paid at Qonto: not debited", invoice.id)
                }
                return BillingDebitOutcome.PAID_AT_QONTO
            }
            else -> return notPresented(invoice, BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE,
                "facture « ${qontoInvoice.status} » chez Qonto")
        }
        val debit = store.startDebit(invoice.id, mandate.id!!, date, invoice.totalAmount, invoice.qontoInvoiceNumber!!, now())
            ?: return BillingDebitOutcome.SKIPPED
        return send(debit, mandate, invoice, pass)
    }

    /** The resumption of `REQUESTED` [debit] after its lease (see the class description). */
    internal fun resume(debit: BillingDebit, pass: BillingQontoContext.Pass): BillingDebitOutcome {
        if (!store.claimRequested(debit.id, now(), now().minus(LEASE))) return BillingDebitOutcome.SKIPPED
        val invoice = invoiceRepository.findById(debit.invoiceId).orElseThrow()
        val mandate = mandateRepository.findById(debit.mandateId).orElseThrow()
        val found = try {
            gateway.findSubscriptions(pass.accessToken, debit.reference, mandate.qontoMandateId!!, debit.collectionDate)
        } catch (ex: QontoUnavailableException) {
            log.warn("Debit {}: Qonto did not answer the search ({})", debit.id, ex.javaClass.simpleName)
            return BillingDebitOutcome.WAITING
        }
        if (found.isEmpty()) {
            val lastDay = BillingPeriod.lastDebitCreationDayOf(debit.collectionDate)
            if (today().isAfter(lastDay)) {
                if (store.markRefused(debit.id, now())) {
                    alertRetry(invoice, "trop tard pour le prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)}",
                        "prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)} introuvable chez Qonto après un appel sans réponse, et trop tard pour le créer")
                }
                return BillingDebitOutcome.NOT_PRESENTED
            }
            log.info("Debit {}: nothing found at Qonto, created again", debit.id)
            return send(debit, mandate, invoice, pass)
        }
        val sorted = found.sortedWith(compareBy(nullsLast()) { it.createdAt })
        if (sorted.size > 1) cancelDuplicates(invoice, debit, sorted.drop(1), pass)
        return adopt(debit, sorted.first(), invoice, pass)
    }

    /** Creates [debit] at Qonto under [mandate] and adopts the answer. */
    private fun send(debit: BillingDebit, mandate: DirectDebitMandate, invoice: BillingInvoice, pass: BillingQontoContext.Pass): BillingDebitOutcome {
        val draft = QontoDirectDebitDraft(
            clientId = mandate.qontoClientId!!,
            mandateId = mandate.qontoMandateId!!,
            bankAccountId = pass.account.id,
            collectionDate = debit.collectionDate,
            amount = debit.amount,
            reference = debit.reference,
            notifyClient = false,
        )
        val subscription = try {
            gateway.createDirectDebitSubscription(pass.accessToken, draft)
        } catch (ex: QontoRequestRefusedException) {
            if (store.markRefused(debit.id, now())) {
                alertRetry(invoice, "création refusée par Qonto pour le prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)}",
                    "Qonto refuse la création du prélèvement (HTTP ${ex.status}${ex.errorCode?.let { ", $it" } ?: ""}${ex.errorPointer?.let { ", $it" } ?: ""})")
            }
            return BillingDebitOutcome.NOT_PRESENTED
        } catch (ex: QontoUnavailableException) {
            log.warn("Debit {}: uncertain creation at Qonto ({}), searched for after the lease", debit.id, ex.javaClass.simpleName)
            return BillingDebitOutcome.WAITING
        }
        return adopt(debit, subscription, invoice, pass)
    }

    /** [subscription] becomes [debit]'s when its amount is the invoice's; canceled at Qonto otherwise (C79). */
    private fun adopt(debit: BillingDebit, subscription: QontoDirectDebitSubscription, invoice: BillingInvoice, pass: BillingQontoContext.Pass): BillingDebitOutcome {
        val amount = subscription.amount
        if (amount != null && amount.compareTo(debit.amount) == 0) {
            store.markScheduled(debit.id, subscription.id, now())
            log.info("Debit {} scheduled at Qonto for {}", debit.id, debit.collectionDate)
            return BillingDebitOutcome.SCHEDULED
        }
        val canceled = cancelAtQonto(subscription.id, pass)
        if (store.markCanceled(debit.id, subscription.id, now())) {
            alertRetry(invoice, "montant différent pour le prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)}",
                "prélèvement créé chez Qonto avec un montant différent du TTC de la facture" +
                    if (canceled) ", annulé aussitôt" else " ; annulation refusée : À ANNULER DANS QONTO avant le ${MonthlyInvoiceTexts.date(debit.collectionDate)}")
        }
        return BillingDebitOutcome.NOT_PRESENTED
    }

    /** Cancels the [extra] subscriptions found for [debit] after an uncertain creation (C78), alerted once. */
    private fun cancelDuplicates(invoice: BillingInvoice, debit: BillingDebit, extra: List<QontoDirectDebitSubscription>, pass: BillingQontoContext.Pass) {
        val notCanceled = extra.filterNot { cancelAtQonto(it.id, pass) }
        alert(
            TechnicalAlertKind.BILLING_DEBIT_DUPLICATE_CANCELED, invoice, "doublon",
            "${extra.size + 1} prélèvements trouvés chez Qonto pour le ${MonthlyInvoiceTexts.date(debit.collectionDate)} ; le plus ancien est gardé",
            if (notCanceled.isEmpty()) {
                "aucune : les doublons sont annulés chez Qonto"
            } else {
                "annulation refusée pour ${notCanceled.size} : À ANNULER DANS QONTO avant le ${MonthlyInvoiceTexts.date(debit.collectionDate)} (abonnements ${notCanceled.joinToString { it.id }})"
            },
        )
    }

    /** Cancels subscription [id] at Qonto; false when Qonto refused or did not answer. */
    private fun cancelAtQonto(id: String, pass: BillingQontoContext.Pass): Boolean =
        try {
            gateway.cancelDirectDebitSubscription(pass.accessToken, id)
            true
        } catch (ex: QontoException) {
            if (ex is QontoUnauthorizedException) throw ex
            log.warn("Debit subscription {} not canceled at Qonto: {}", id, ex.javaClass.simpleName)
            false
        }

    /** `SENT` [invoice] is not debited for [problem]: recorded and alerted once. */
    private fun notPresented(invoice: BillingInvoice, problem: BillingInvoiceSettlementProblem, event: String): BillingDebitOutcome {
        if (store.failBeforeDebit(invoice.id, problem, now())) alertNotPresented(invoice, problem, event)
        return BillingDebitOutcome.NOT_PRESENTED
    }

    /** The alert of an invoice not debited and left to be handled by hand for [problem]. */
    private fun alertNotPresented(invoice: BillingInvoice, problem: BillingInvoiceSettlementProblem, event: String) =
        alert(
            TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, invoice, "motif $problem",
            "$event ; facture non prélevée",
            "contacter l'association et lui demander un virement (référence : numéro de facture), puis marquer la facture payée dans Qonto",
        )

    /**
     * The alert of an invoice not debited through no fault of the association, presented again (notice `RETRY`): one
     * per occurrence, [motif] naming the debit date so that a later occurrence on the same invoice is alerted too.
     */
    private fun alertRetry(invoice: BillingInvoice, motif: String, event: String) =
        alert(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, invoice, motif, "$event ; facture non prélevée", RETRY_NEXT_STEP)

    /** Qonto did not answer for [invoice]: retried at the next pass; alerted on [lastDay], the last day of the window. */
    private fun waiting(invoice: BillingInvoice, lastDay: LocalDate, event: String): BillingDebitOutcome {
        log.warn("Debit of invoice {} waits: Qonto did not answer", invoice.id)
        if (today() == lastDay) {
            alert(
                TechnicalAlertKind.BILLING_DEBIT_WAITING, invoice, "dernier jour",
                "$event ; dernier jour pour créer le prélèvement",
                "nouvel essai toutes les 15 min aujourd'hui ; demain, la facture passera « non prélevée »",
            )
        }
        return BillingDebitOutcome.WAITING
    }

    /** One settlement alert of [invoice] (J12). */
    private fun alert(kind: TechnicalAlertKind, invoice: BillingInvoice, motif: String, event: String, next: String) {
        val name = profileRepository.findById(invoice.associationId).map { it.name }.orElse("?")
        alerts.reportForSubject(kind, alertSubject(name, invoice, motif), MonthlyInvoiceIssueService.alertDetail(invoice, event, next))
    }

    /** Qonto's `paid_at` of an invoice as an instant ([paidAtOf] with now as fallback). */
    private fun paidAtOf(paidAt: String?): Instant = paidAtOf(paidAt, now())

    /** The Paris day of now. */
    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), AccountingOperationService.ZONE)

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
