package org.commonlink.service

import org.commonlink.config.BillingProperties
import org.commonlink.config.QontoProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceIssueProblem
import org.commonlink.entity.BillingInvoiceLine
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.QontoApiErrors
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceLineRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.service.accounting.AccountingOperationService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What [MonthlyInvoiceIssueService] did with one invoice of step A. */
enum class MonthlyInvoiceIssueOutcome {
    /** Created at Qonto with our totals: `ISSUED`. */
    ISSUED,

    /** A condition is not met, or Qonto refused: stays (or is back) `CALCULATED`, reason recorded. */
    WAITING,

    /** Qonto refused an issue date "in the future" (Qonto in UTC, an hour behind Paris in summer): retried, no alert. */
    TOO_EARLY,

    /** Qonto's totals differ from ours, or several Qonto invoices match: `BLOCKED`. */
    BLOCKED,

    /** The creation's outcome is unknown (Qonto unavailable): stays `ISSUING`, searched at Qonto once the lease ends. */
    UNCERTAIN,

    /** Not taken: another instance holds it, or its lease has not ended. */
    SKIPPED,
}

/**
 * Outcome of one issue pass, for the log and the tests.
 *
 * @property issue Count per outcome of step A (issue at Qonto).
 * @property delivery Count per outcome of step B (sending).
 * @property failed Invoices whose processing failed unexpectedly (alerted, retried at the next pass).
 */
data class MonthlyInvoiceIssueReport(
    val issue: Map<MonthlyInvoiceIssueOutcome, Int>,
    val delivery: Map<MonthlyInvoiceDeliveryOutcome, Int>,
    val failed: Int,
)

/**
 * Issues CommonLink's monthly invoices at Qonto and has them sent (billing sprint F4, plan F4.1 and F4.2): a pass of
 * its own, driven by the invoices' status (C1), run by [MonthlyInvoiceScheduler] right after the pass of the 1st, so
 * that an invoice whose issue failed or was uncertain is taken up again at each sweep.
 *
 * [issuePending], no transaction (C4):
 * 1. `app.billing.invoice-issue.enabled` false → nothing (C14);
 * 2. one access token and CommonLink's settlement account per pass; none usable (no connection, token renewal refused
 *    or unanswered, account unusable) → nothing issued, [TechnicalAlertKind.BILLING_QONTO_NOT_READY];
 * 3. **step A**, `CALCULATED` and `ISSUING` invoices, oldest billed month first ([issue]);
 * 4. **step B**, `ISSUED` invoices, same order ([MonthlyInvoiceDeliverer.deliver]);
 * 5. a summary at `info`. An unexpected failure on one invoice is logged (id only), alerted, and the others go on.
 *
 * **Step A** for a `CALCULATED` invoice:
 * - conditions checked before any call that writes at Qonto (C5), otherwise the invoice stays `CALCULATED`, its reason
 *   is recorded and alerted once per change: lines present and summing to the invoice (`LINES_MISMATCH`); every cited
 *   invoice, re-read now, numbered and not blocked (`REFERENCED_INVOICE_NOT_ISSUED`); a contact e-mail
 *   (`NO_CONTACT_EMAIL`); the client completed at Qonto by [QontoBillingClientService.complete] (`NO_QONTO_CLIENT`,
 *   `INCOMPLETE_PROFILE`, `QONTO_CLIENT_REFUSED`, `QONTO_UNAVAILABLE`);
 * - then `ISSUING` is committed with the dates (C3): issue date = the Paris day of the call, due date
 *   [BillingPeriod.dueDateOf] (C7);
 * - then the creation, one item per line ([MonthlyInvoiceTexts]), period = the billed month, our IBAN. Qonto's total
 *   **and** VAT equal ours (`compareTo`) → `ISSUED` with Qonto's id, number and dates; different → `BLOCKED`
 *   (`TOTAL_MISMATCH`, alert: to cancel at Qonto, neither sent nor debited, C6). Refused → back to `CALCULATED`
 *   (`issue_date_in_future`: too early, no alert; otherwise `QONTO_INVOICE_REFUSED`). Unavailable → stays `ISSUING`.
 *
 * **Step A** for an `ISSUING` invoice, once its lease ([LEASE], far above Qonto's 15 s read timeout, so that an instance
 * in the middle of its call is never doubled) has ended: search at Qonto by client and billed month since the first
 * attempt minus [SEARCH_MARGIN] (decision 27). One → adopted as above; none → conditions again, new dates, new
 * creation; several → `BLOCKED` (`AMBIGUOUS_QONTO_MATCH`, alert with the numbers: never chosen at random).
 * **Remaining risk**: a creation whose outcome was uncertain and that Qonto still does not list 10 minutes later would
 * be created twice; the API offers no way to see it.
 *
 * Alerts carry the association's name and id, the invoice number or billed month, the amount, what happened and the
 * next step (Julian's answer J12); never an e-mail, an address, an IBAN nor a SIREN.
 */
@Service
class MonthlyInvoiceIssueService(
    private val invoiceRepository: BillingInvoiceRepository,
    private val lineRepository: BillingInvoiceLineRepository,
    private val profileRepository: AssociationProfileRepository,
    private val store: MonthlyInvoiceIssueStore,
    private val clientService: QontoBillingClientService,
    private val tokenManager: QontoTokenManager,
    private val gateway: QontoGateway,
    private val deliverer: MonthlyInvoiceDeliverer,
    private val alerts: TechnicalAlertService,
    private val billingProperties: BillingProperties,
    private val qontoProperties: QontoProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the issue dates and of the leases; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Lease of an instance on an invoice (C4): far above Qonto's 15 s read timeout. */
        val LEASE: Duration = Duration.ofMinutes(10)

        /** How far before the first attempt the search after an uncertain creation starts. */
        val SEARCH_MARGIN: Duration = Duration.ofDays(1)

        /**
         * Subject of an invoice alert: the association, the billed month (J12) and the [problem]. The reason is part of
         * the subject because [TechnicalAlertService.reportForSubject] throttles per kind and subject for 30 minutes: a
         * new reason on the same invoice within that time must still be alerted (the database reports it once).
         */
        fun alertSubject(profile: AssociationProfile, invoice: BillingInvoice, problem: BillingInvoiceIssueProblem): String =
            "association ${profile.name} (${invoice.associationId}), facture du mois ${invoice.periodMonth}, motif $problem"

        /** Detail of an invoice alert: number (when issued), amount, [event], [next] (J12). */
        fun alertDetail(invoice: BillingInvoice, event: String, next: String): String =
            listOfNotNull(
                invoice.qontoInvoiceNumber?.let { "facture n° $it" },
                "montant TTC ${invoice.totalAmount} EUR",
                event,
                "prochaine étape : $next",
            ).joinToString(" ; ")
    }

    /** The settlement account and token of one pass; [toString] prints neither the token nor the IBAN. */
    private class PassContext(val accessToken: String, val account: QontoBankAccount) {
        override fun toString(): String = "PassContext(account=${account.id})"
    }

    /** Result of the conditions of C5: ready to create, or the reason to wait. */
    private sealed class Conditions {
        class Ready(val clientId: String, val items: List<QontoInvoiceItem>) : Conditions()
        class Waiting(val problem: BillingInvoiceIssueProblem, val event: String) : Conditions()
    }

    /**
     * One issue pass (see the class description).
     *
     * @return the pass's report, or null when the issue is off or Qonto is not usable.
     */
    fun issuePending(): MonthlyInvoiceIssueReport? {
        if (!billingProperties.invoiceIssue.enabled) return null
        val context = passContext() ?: return null
        val issue = mutableMapOf<MonthlyInvoiceIssueOutcome, Int>()
        val delivery = mutableMapOf<MonthlyInvoiceDeliveryOutcome, Int>()
        var failed = 0
        try {
            invoiceRepository.findToIssue().forEach { invoice ->
                if (!runOne(invoice.id) { issue.merge(issue(invoice, context), 1, Int::plus) }) failed++
            }
            invoiceRepository.findToSend().forEach { invoice ->
                if (!runOne(invoice.id) { delivery.merge(deliverer.deliver(invoice.id, context.accessToken, context.account), 1, Int::plus) }) failed++
            }
        } catch (ex: QontoNotConfiguredException) {
            notReady("la connexion Qonto de CommonLink n'est plus utilisable (${ex.javaClass.simpleName})")
        } catch (ex: QontoUnauthorizedException) {
            notReady("Qonto refuse le jeton de CommonLink (${ex.javaClass.simpleName})")
        }
        log.info("Monthly invoice issue pass: issue {}, sending {}, {} failed", issue, delivery, failed)
        return MonthlyInvoiceIssueReport(issue, delivery, failed)
    }

    /**
     * Runs [block] for invoice [invoiceId]; an unexpected failure is logged (id and exception class), alerted, and the
     * pass goes on. A lost connection ([QontoNotConfiguredException], [QontoUnauthorizedException]) ends the pass.
     *
     * The alert's subject is the exception class, the invoice id goes in the detail: a failure that hits every invoice
     * gives one e-mail per cooldown, not one per invoice; it repeats at most once per cooldown and per instance while it
     * lasts (accepted: it is a bug to fix). Never the exception's message, which may carry a row's values (an address).
     *
     * @return false when [block] failed.
     */
    private fun runOne(invoiceId: UUID, block: () -> Unit): Boolean =
        try {
            block()
            true
        } catch (ex: QontoNotConfiguredException) {
            throw ex
        } catch (ex: QontoUnauthorizedException) {
            throw ex
        } catch (ex: Exception) {
            log.warn("Monthly invoice {} failed in the issue pass: {}", invoiceId, ex.javaClass.simpleName)
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_INVOICE_ISSUE_FAILED,
                "échec inattendu ${ex.javaClass.simpleName}",
                "première facture touchée : $invoiceId ; nouvel essai au passage suivant (journal : « failed in the issue pass »)",
            )
            false
        }

    /**
     * The pass's token and settlement account; null when unusable. Alerted ([notReady]) when Qonto is not connected, or
     * refuses or does not answer the renewal of the token, or refuses the token on the account read; a transient
     * failure of the account read alone is only logged (retried at the next pass).
     */
    private fun passContext(): PassContext? {
        val token = try {
            tokenManager.getValidAccessToken()
        } catch (ex: IllegalStateException) {
            notReady("aucune connexion Qonto utilisable (${ex.javaClass.simpleName})")
            return null
        } catch (ex: QontoUnauthorizedException) {
            notReady("Qonto refuse le renouvellement du jeton de CommonLink (${ex.javaClass.simpleName})")
            return null
        } catch (ex: QontoException) {
            notReady("Qonto n'a pas répondu au renouvellement du jeton de CommonLink (${ex.javaClass.simpleName}) ; nouvel essai au passage suivant")
            return null
        }
        val account = try {
            gateway.findSettlementAccount(token, qontoProperties.bankAccountId)
        } catch (ex: QontoUnauthorizedException) {
            notReady("Qonto refuse le jeton de CommonLink (${ex.javaClass.simpleName})")
            return null
        } catch (ex: QontoException) {
            log.warn("Monthly invoice issue pass skipped: Qonto did not give the settlement account ({})", ex.javaClass.simpleName)
            return null
        }
        if (account == null) {
            notReady("le compte de règlement (QONTO_BANK_ACCOUNT_ID) est introuvable, fermé, externe ou pas en euros")
            return null
        }
        return PassContext(token, account)
    }

    /**
     * Step A for invoice [invoiceId] alone, with a given token and settlement account: what [issuePending] does for each
     * invoice, for the tests that share a database with others (they never run the whole pass).
     */
    internal fun issueOne(invoiceId: UUID, accessToken: String, account: QontoBankAccount): MonthlyInvoiceIssueOutcome =
        issue(invoiceRepository.findById(invoiceId).orElseThrow(), PassContext(accessToken, account))

    /** One step-A invoice, by status. */
    private fun issue(invoice: BillingInvoice, context: PassContext): MonthlyInvoiceIssueOutcome = when (invoice.status) {
        BillingInvoiceStatus.CALCULATED -> issueCalculated(invoice, context)
        BillingInvoiceStatus.ISSUING -> resumeIssuing(invoice, context)
        else -> MonthlyInvoiceIssueOutcome.SKIPPED
    }

    /** A `CALCULATED` invoice: conditions, then `ISSUING` committed, then the creation. */
    private fun issueCalculated(invoice: BillingInvoice, context: PassContext): MonthlyInvoiceIssueOutcome {
        val profile = profileRepository.findById(invoice.associationId).orElseThrow()
        val ready = when (val conditions = conditions(invoice, profile)) {
            is Conditions.Waiting -> {
                if (store.recordProblem(invoice.id, BillingInvoiceStatus.CALCULATED, conditions.problem, now())) {
                    alertWaiting(profile, invoice, conditions)
                }
                return MonthlyInvoiceIssueOutcome.WAITING
            }
            is Conditions.Ready -> conditions
        }
        val issueDate = today()
        val dueDate = BillingPeriod.dueDateOf(issueDate)
        if (!store.claimForIssue(invoice.id, now(), issueDate, dueDate)) return MonthlyInvoiceIssueOutcome.SKIPPED
        return create(invoice, profile, ready, issueDate, dueDate, context)
    }

    /** An `ISSUING` invoice whose lease ended: search at Qonto, then adopt, create again, or block. */
    private fun resumeIssuing(stale: BillingInvoice, context: PassContext): MonthlyInvoiceIssueOutcome {
        val claimedAt = now()
        if (!store.claimIssuing(stale.id, claimedAt, claimedAt.minus(LEASE))) return MonthlyInvoiceIssueOutcome.SKIPPED
        val invoice = invoiceRepository.findById(stale.id).orElseThrow()
        val profile = profileRepository.findById(invoice.associationId).orElseThrow()
        val clientId = profile.qontoClientId
        val found = if (clientId == null) {
            emptyList()
        } else {
            try {
                gateway.findInvoicesForPeriod(
                    context.accessToken, clientId, invoice.periodMonth.atDay(1), invoice.periodMonth.atEndOfMonth(),
                    (invoice.issueRequestedAt ?: invoice.createdAt).minus(SEARCH_MARGIN),
                )
            } catch (ex: QontoUnavailableException) {
                log.warn("Search at Qonto for invoice {} failed: {}", invoice.id, ex.javaClass.simpleName)
                return MonthlyInvoiceIssueOutcome.UNCERTAIN
            }
        }
        if (found.size > 1) {
            store.markBlocked(invoice.id, now(), BillingInvoiceIssueProblem.AMBIGUOUS_QONTO_MATCH, null, null)
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_INVOICE_BLOCKED,
                alertSubject(profile, invoice, BillingInvoiceIssueProblem.AMBIGUOUS_QONTO_MATCH),
                alertDetail(
                    invoice,
                    "après une création incertaine, ${found.size} factures Qonto correspondent (${found.joinToString { it.number ?: it.id }})",
                    "garder la bonne et annuler les autres dans Qonto ; aucune n'est envoyée ni prélevée",
                ),
            )
            return MonthlyInvoiceIssueOutcome.BLOCKED
        }
        found.singleOrNull()?.let { return adopt(invoice, profile, it, invoice.issueDate!!, invoice.dueDate!!) }

        log.info("Invoice {} not found at Qonto after an uncertain creation: created again", invoice.id)
        val ready = when (val conditions = conditions(invoice, profile)) {
            is Conditions.Waiting -> {
                if (store.backToCalculated(invoice.id, now(), conditions.problem)) alertWaiting(profile, invoice, conditions)
                return MonthlyInvoiceIssueOutcome.WAITING
            }
            is Conditions.Ready -> conditions
        }
        val issueDate = today()
        val dueDate = BillingPeriod.dueDateOf(issueDate)
        if (!store.redateIssuing(invoice.id, now(), issueDate, dueDate)) return MonthlyInvoiceIssueOutcome.SKIPPED
        return create(invoice, profile, ready, issueDate, dueDate, context)
    }

    /** The creation at Qonto of `ISSUING` [invoice], then its adoption; a refusal sends it back to `CALCULATED`. */
    private fun create(
        invoice: BillingInvoice,
        profile: AssociationProfile,
        ready: Conditions.Ready,
        issueDate: LocalDate,
        dueDate: LocalDate,
        context: PassContext,
    ): MonthlyInvoiceIssueOutcome {
        val draft = QontoInvoiceDraft(
            clientId = ready.clientId,
            issueDate = issueDate,
            dueDate = dueDate,
            performanceStart = invoice.periodMonth.atDay(1),
            performanceEnd = invoice.periodMonth.atEndOfMonth(),
            iban = context.account.iban!!,
            items = ready.items,
        )
        val created = try {
            gateway.createInvoice(context.accessToken, draft)
        } catch (ex: QontoRequestRefusedException) {
            if (ex.errorCode == QontoApiErrors.ISSUE_DATE_IN_FUTURE) {
                store.backToCalculated(invoice.id, now(), null)
                log.info("Invoice {} refused as issued in the future by Qonto: retried at the next pass", invoice.id)
                return MonthlyInvoiceIssueOutcome.TOO_EARLY
            }
            val waiting = Conditions.Waiting(
                BillingInvoiceIssueProblem.QONTO_INVOICE_REFUSED,
                "Qonto a refusé la création (HTTP ${ex.status} ${ex.errorCode ?: "sans code"}, champ ${ex.errorPointer ?: "non précisé"})",
            )
            if (store.backToCalculated(invoice.id, now(), waiting.problem)) alertWaiting(profile, invoice, waiting)
            return MonthlyInvoiceIssueOutcome.WAITING
        } catch (ex: QontoUnavailableException) {
            log.warn("Creation at Qonto of invoice {} has an uncertain outcome: {}", invoice.id, ex.javaClass.simpleName)
            return MonthlyInvoiceIssueOutcome.UNCERTAIN
        }
        return adopt(invoice, profile, created, issueDate, dueDate)
    }

    /**
     * Adopts Qonto invoice [qonto] for `ISSUING` [invoice]: `ISSUED` when its total and VAT equal ours, `BLOCKED`
     * otherwise. Qonto's dates when given, else [issueDate] and [dueDate] (those sent). No number → still uncertain.
     */
    private fun adopt(
        invoice: BillingInvoice,
        profile: AssociationProfile,
        qonto: QontoInvoice,
        issueDate: LocalDate,
        dueDate: LocalDate,
    ): MonthlyInvoiceIssueOutcome {
        val sameTotals = qonto.totalAmount?.compareTo(invoice.totalAmount) == 0 && qonto.vatAmount?.compareTo(invoice.vatAmount) == 0
        if (!sameTotals) {
            store.markBlocked(invoice.id, now(), BillingInvoiceIssueProblem.TOTAL_MISMATCH, qonto.id, qonto.number)
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_INVOICE_BLOCKED,
                alertSubject(profile, invoice, BillingInvoiceIssueProblem.TOTAL_MISMATCH),
                alertDetail(
                    invoice,
                    "facture Qonto n° ${qonto.number} : TTC ${qonto.totalAmount} et TVA ${qonto.vatAmount} chez Qonto, " +
                        "TTC ${invoice.totalAmount} et TVA ${invoice.vatAmount} chez CommonLink",
                    "annuler la facture dans Qonto ; elle n'est ni envoyée ni prélevée",
                ),
            )
            return MonthlyInvoiceIssueOutcome.BLOCKED
        }
        val number = qonto.number ?: run {
            log.warn("Qonto invoice of invoice {} has no number yet: kept ISSUING", invoice.id)
            return MonthlyInvoiceIssueOutcome.UNCERTAIN
        }
        store.markIssued(invoice.id, now(), qonto.id, number, qonto.issueDate ?: issueDate, qonto.dueDate ?: dueDate)
        log.info("Monthly invoice {} issued at Qonto", invoice.id)
        return MonthlyInvoiceIssueOutcome.ISSUED
    }

    /** The conditions of C5, in order; calls Qonto only for the last one (the client update, idempotent). */
    private fun conditions(invoice: BillingInvoice, profile: AssociationProfile): Conditions {
        val lines = lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id)
        if (lines.isEmpty() || !sumsMatch(invoice, lines)) {
            return Conditions.Waiting(BillingInvoiceIssueProblem.LINES_MISMATCH, "la facture n'a pas de lignes, ou ses lignes ne font pas son total")
        }
        val numbers = mutableMapOf<UUID, String>()
        lines.filter { it.referencedInvoiceId != null }.forEach { line ->
            val cited = invoiceRepository.findById(line.referencedInvoiceId!!).orElse(null)
            val number = cited?.qontoInvoiceNumber
            if (cited == null || number.isNullOrBlank() || cited.status == BillingInvoiceStatus.BLOCKED) {
                return Conditions.Waiting(
                    BillingInvoiceIssueProblem.REFERENCED_INVOICE_NOT_ISSUED,
                    "la facture du mois ${line.sourceMonth}, citée par une ligne, n'est pas encore émise (ou est bloquée)",
                )
            }
            numbers[line.id] = number
        }
        if (profile.contactEmail.isNullOrBlank()) {
            return Conditions.Waiting(BillingInvoiceIssueProblem.NO_CONTACT_EMAIL, "l'association n'a pas d'adresse de contact")
        }
        val completed = try {
            clientService.complete(invoice.associationId)
        } catch (ex: QontoRequestRefusedException) {
            return Conditions.Waiting(
                BillingInvoiceIssueProblem.QONTO_CLIENT_REFUSED,
                "Qonto a refusé la mise à jour du client (HTTP ${ex.status} ${ex.errorCode ?: "sans code"}, champ ${ex.errorPointer ?: "non précisé"})",
            )
        } catch (ex: QontoUnavailableException) {
            return Conditions.Waiting(BillingInvoiceIssueProblem.QONTO_UNAVAILABLE, "Qonto n'a pas répondu à la mise à jour du client")
        }
        return when (completed) {
            QontoBillingClientResult.NoClient ->
                Conditions.Waiting(BillingInvoiceIssueProblem.NO_QONTO_CLIENT, "l'association n'est pas encore cliente chez Qonto (aucune demande de mandat de prélèvement)")
            is QontoBillingClientResult.IncompleteProfile ->
                Conditions.Waiting(BillingInvoiceIssueProblem.INCOMPLETE_PROFILE, "profil incomplet pour Qonto : ${completed.missing.joinToString()}")
            is QontoBillingClientResult.Completed -> {
                val clientId = profile.qontoClientId
                    ?: return Conditions.Waiting(BillingInvoiceIssueProblem.NO_QONTO_CLIENT, "l'association n'est pas encore cliente chez Qonto")
                Conditions.Ready(clientId, lines.map { MonthlyInvoiceTexts.item(it, numbers[it.id]) })
            }
        }
    }

    /** True when [lines]' base, amount excluding VAT, VAT and total each sum to [invoice]'s (`compareTo`). */
    private fun sumsMatch(invoice: BillingInvoice, lines: List<BillingInvoiceLine>): Boolean {
        fun sum(of: (BillingInvoiceLine) -> BigDecimal) = lines.fold(BigDecimal.ZERO) { acc, line -> acc + of(line) }
        return sum { it.baseAmount }.compareTo(invoice.baseAmount) == 0 &&
            sum { it.netAmount }.compareTo(invoice.netAmount) == 0 &&
            sum { it.vatAmount }.compareTo(invoice.vatAmount) == 0 &&
            sum { it.totalAmount }.compareTo(invoice.totalAmount) == 0
    }

    /** The waiting alert of [invoice] (raised by the callers only when its reason changed). */
    private fun alertWaiting(profile: AssociationProfile, invoice: BillingInvoice, waiting: Conditions.Waiting) =
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_INVOICE_WAITING,
            alertSubject(profile, invoice, waiting.problem),
            alertDetail(invoice, "${waiting.event} (${waiting.problem}), facture pas encore émise chez Qonto", "nouvel essai automatique toutes les 15 min"),
        )

    /**
     * The Qonto connection or the settlement account is not usable: nothing is issued. One subject for the whole pass:
     * repeated at most once per cooldown and per instance while it lasts, as a reminder (chosen: nothing is invoiced
     * meanwhile, unlike a reason recorded on one invoice).
     */
    private fun notReady(event: String) {
        log.warn("Monthly invoice issue pass stopped: Qonto not ready")
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_QONTO_NOT_READY,
            "facturation de CommonLink",
            "$event ; aucune facture n'est émise ni envoyée ; prochaine étape : « Connecter Qonto » dans l'espace curateur, ou corriger QONTO_BANK_ACCOUNT_ID",
        )
    }

    /** The Paris day of now: the issue date sent to Qonto. */
    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), AccountingOperationService.ZONE)

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
