package org.commonlink.service

import org.commonlink.config.TechnicalAlertProperties
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Class of technical incident, with the wording used in the alert e-mail.
 *
 * Each entry is also a **throttling bucket**: the cooldown and the burst counters are keyed on it,
 * so adding a value here adds an independent channel rather than diluting an existing one.
 *
 * @property title Human-readable subject line fragment.
 * @property severity Severity label carried in the subject, for mail-client filtering rules.
 * @property finance  Also sent to `app.technical.finance-notification-email` when it is set (billing sprint F5, C85):
 *   the settlement alerts someone must act on by hand.
 */
enum class TechnicalAlertKind(val title: String, val severity: String, val finance: Boolean = false) {
    /** Catch-all 500: a bug reached the client. Always worth a developer's attention. */
    UNHANDLED_EXCEPTION("Erreur non gérée (HTTP 500)", "ERROR"),

    /** The payment provider (Mollie, HelloAsso) refused or was unreachable — the donation path is down. */
    PAYMENT_GATEWAY_FAILURE("Passerelle de paiement en échec (HTTP 502)", "ERROR"),

    /** An upstream dependency (INSEE, VOP…) is unreachable — onboarding and IBAN checks stall. */
    UPSTREAM_UNAVAILABLE("Dépendance amont indisponible (HTTP 502)", "ERROR"),

    /** Sustained 403s: authorisation probing rather than one user hitting one wrong screen. */
    ACCESS_DENIED_BURST("Rafale de refus d'accès (HTTP 403)", "WARN"),

    /** Sustained 429s: credential stuffing or scripted abuse rather than an impatient user. */
    RATE_LIMIT_BURST("Rafale de dépassements de quota (HTTP 429)", "WARN"),

    /**
     * A Mollie payment webhook reached the controller but blew up while being processed —
     * distinct from [PAYMENT_GATEWAY_FAILURE], which is *our* outbound call to Mollie failing.
     * The controller always answers Mollie 200 regardless, so without this the failure was
     * logged and otherwise invisible.
     */
    WEBHOOK_PROCESSING_FAILURE("Échec de traitement d'un webhook paiement", "ERROR"),

    /**
     * [MolliePaymentReconciler] found a donation Mollie had already confirmed while the local
     * row was still pending — the webhook that should have confirmed it either never arrived or
     * failed processing without recovering on its own. The donation is self-healed by the
     * reconciler; this alert exists only so a human learns the confirmation path itself is
     * broken (e.g. a dead tunnel in local dev, or a firewall change), since
     * [GlobalExceptionHandler]-based alerting cannot see an event that never reached the app.
     *
     * Not proof of a broken channel by itself: a donor using a slow-settling method (e.g. a bank
     * transfer) can legitimately still be within `stale-after-minutes` when Mollie confirms, with
     * the real webhook simply not having landed yet. The cooldown keeps that noise to at most one
     * e-mail per window rather than one per donation.
     */
    MISSED_WEBHOOK("Notification de paiement manquée — confirmée par le réconciliateur", "ERROR"),

    /**
     * The scheduled integrity check of the compliance audit log ([ComplianceAuditChainScheduler]) found a row whose
     * hash or link to the previous row does not match, or could not run at all. A broken chain means the journal was
     * altered outside the application: a technical intervention and the compliance officer are both needed.
     */
    COMPLIANCE_AUDIT_CHAIN_BROKEN("Journal d'audit conformité : chaîne rompue ou non vérifiable", "ERROR"),

    /**
     * The payment provider reports a confirmed donation as refunded, being refunded or contested (HelloAsso). There is
     * no refund model in CommonLink: the receipt and the on-chain proof already exist, so a human must handle it.
     */
    PAYMENT_REVERSED("Don remboursé ou contesté chez le prestataire de paiement", "ERROR"),

    /**
     * The payment re-read at the provider does not carry the donation's amount ([PaymentAmountGuard]): the donation
     * is not confirmed — no receipt, no on-chain proof — until a human looks at it.
     */
    PAYMENT_AMOUNT_MISMATCH("Montant payé différent du montant du don — don non confirmé", "ERROR"),

    /**
     * A SEPA direct debit mandate call to Qonto (client, creation, re-read, cancellation) failed: the association cannot
     * sign its mandate, or its state is not up to date, until Qonto answers again.
     */
    QONTO_MANDATE_FAILURE("Mandat de prélèvement : appel à Qonto en échec", "ERROR"),

    /**
     * An association's client no longer existed at Qonto (deleted there, outside CommonLink) when it asked to sign a
     * SEPA direct debit mandate: CommonLink created it again and stored its new id. The association saw nothing; a human
     * checks why the client was deleted.
     */
    QONTO_CLIENT_RECREATED("Client Qonto supprimé hors de CommonLink, recréé", "WARN"),

    /**
     * Qonto re-read a SEPA direct debit mandate with a status it does not document: the mandate is closed as
     * UNRECOGNISED and a new one is created at the next request (decision 27); a human reads the stored response.
     * Also raised when a signed (APPROVED) mandate is read with a status it cannot move to (`pending_signature`,
     * `declined`, an undocumented one; audit B1): the mandate stays APPROVED until a human looks at it.
     */
    QONTO_MANDATE_STATUS_UNRECOGNISED("Mandat de prélèvement : statut Qonto inconnu", "WARN"),

    /**
     * The copy e-mail of a signed SEPA direct debit mandate (text and PDF) could not be sent. Not retried (decided
     * 04/12): the PDF stays downloadable from the association's settings; a human may forward it.
     */
    DIRECT_DEBIT_MANDATE_COPY_NOT_SENT("Mandat de prélèvement : copie par e-mail non envoyée", "WARN"),

    /**
     * A HelloAsso donation was confirmed (its payment carries the donation's amount), but its order does not match
     * that payment: another total, several lines, or a line that is not the donation. Observed never to happen with a
     * voluntary HelloAsso contribution (sandbox, 2026-11-10); raised so that a change on HelloAsso's side is seen.
     */
    HELLOASSO_ORDER_AMOUNT_DELTA("Commande HelloAsso différente du paiement — don confirmé", "WARN"),

    /**
     * A HelloAsso order carries several payments (a Checkout donation is expected to have exactly one, U8): the
     * donation is confirmed and its cash-out tracked on the payment that confirmed it.
     */
    HELLOASSO_ORDER_SEVERAL_PAYMENTS("Commande HelloAsso avec plusieurs paiements — don confirmé", "WARN"),

    /**
     * A HelloAsso donation was confirmed but its cash-out cannot be tracked (the paying payment has no id): it will
     * never become available on its own. The curator release ([HelloAssoFundsReleaseService]) only covers tracked
     * donations: this case (never observed) needs a technical intervention.
     */
    HELLOASSO_CASHOUT_UNTRACKED("Don HelloAsso confirmé sans suivi de versement — intervention technique requise", "ERROR"),

    /** HelloAsso reports a payment it cannot move to the association (`CantTransferReceiverFull`): funds stuck. */
    HELLOASSO_CASHOUT_RECEIVER_FULL("Versement HelloAsso bloqué (transfert impossible)", "ERROR"),

    /** A payout state HelloAsso reports as `Unknown`, or a value we do not know, persists beyond the threshold. */
    HELLOASSO_CASHOUT_STATE_UNKNOWN("État de versement HelloAsso inconnu persistant", "WARN"),

    /** A donation paid out by HelloAsso is still not available beyond the threshold (no automatic delay elapsed). */
    HELLOASSO_CASHOUT_IN_TRANSIT_TOO_LONG("Versement HelloAsso en route depuis trop longtemps", "WARN"),

    /** The cash-out tracking of one association failed several passes in a row. */
    HELLOASSO_CASHOUT_SYNC_FAILING("Suivi des versements HelloAsso en échec répété", "ERROR"),

    /**
     * An association has donations HelloAsso has not paid out yet while its HelloAsso link is disconnected or broken:
     * they can no longer be tracked and need a manual release by a curator (CEO decision Q5).
     */
    HELLOASSO_CASHOUT_UNLINKED("Dons HelloAsso non versés sans lien HelloAsso — déblocage manuel requis", "ERROR"),

    /**
     * Bridge reported a transfer settled on a payout whose amount had already gone back to the
     * campaign's confirmable balance — a payout failed after a bank rejection, or released after
     * its link died.
     *
     * The settlement is recorded regardless: the bank executed the transfer, and a ledger that
     * refuses to record a movement it observes lies more gravely than one that corrects itself.
     * But between the release and this settlement the association could have committed those funds
     * to another payout, and both would then have gone out. Nothing re-checks the balance at
     * settlement, by design — the money has already moved, there is nothing left to refuse. So the
     * anomaly is raised here instead of being silently absorbed.
     */
    PAYOUT_SETTLED_AFTER_RELEASE("Virement réglé après libération de son montant", "ERROR"),

    /**
     * A payout has sat in a non-terminal Bridge state long past the point where a bank executes.
     *
     * Bridge documents that some banks (LCL, Nickel) never report an execution status at all:
     * their flow stops at `PDNG` and `ACSC` never comes. Such a payout would otherwise stay
     * engaged for ever, its amount unavailable to the campaign and no attestation ever published,
     * while the money has in fact left the account. Promoting it automatically is out of the
     * question — the attestation is irretractable and this whole flow certifies only what it has
     * observed — so a human is asked to confirm from the bank statement.
     */
    PAYOUT_STUCK_IN_FLIGHT("Virement bloqué en cours d'exécution", "WARN"),

    /**
     * Bridge reported `PART` — a partial execution — on a payout.
     *
     * A payout carries exactly one transaction, so this should be unreachable: partial execution
     * is a bulk-transfer outcome. Reaching it means either that assumption is wrong or Bridge is
     * reporting something we do not model, and in both cases part of an amount may have moved.
     * The payout is left engaged rather than guessed either way, which makes this strictly a
     * matter for a human reading a bank statement — and until now it produced only a `log.error`
     * nobody reads.
     */
    PAYOUT_PARTIALLY_EXECUTED("Virement partiellement exécuté (PART)", "ERROR"),

    /**
     * The monthly invoice of one association could not be calculated or written by the pass of the 1st
     * ([MonthlyInvoiceService]). The other associations are invoiced; the month stays open and the association is
     * retried at the next pass.
     */
    BILLING_INVOICE_CALCULATION_FAILED("Facture mensuelle : calcul en échec pour une association", "ERROR"),

    /**
     * Donations collected and never billed are older than the floor of the pass of the 1st (start of the month before
     * the billed one): an outage of more than a month, or a payment confirmed very late with its original date. They
     * are never billed automatically (decision Q2 of billing sprint F3): a human decides case by case.
     */
    BILLING_DONATION_BELOW_FLOOR("Dons encaissés non facturés antérieurs au mois qui précède le mois facturé", "WARN"),

    /**
     * The whole pass of the 1st failed (for instance the read of the associations to bill): no invoice was calculated;
     * the next sweep retries it.
     */
    BILLING_INVOICE_PASS_FAILED("Facture mensuelle : passage du 1er en échec", "ERROR"),

    /**
     * Qonto refused the e-invoicing address (the SIREN) of the client of an association that has a SIREN
     * ([QontoBillingClientService], billing sprint F2). The rest of the client is complete; its invoices go as a PDF by
     * e-mail until the address is accepted. The sandbox never refused one (R1, 2026-12-08): this covers an answer Qonto documents only loosely.
     */
    QONTO_E_INVOICING_ADDRESS_REFUSED("Client Qonto : adresse de facturation électronique refusée", "WARN"),

    /**
     * A monthly invoice waits for a condition before its issue at Qonto or its sending (billing sprint F4, C5:
     * [org.commonlink.entity.BillingInvoiceIssueProblem]); raised once per change of the reason recorded on the invoice,
     * retried automatically at each pass.
     */
    BILLING_INVOICE_WAITING("Facture mensuelle en attente (émission ou envoi)", "WARN"),

    /**
     * A monthly invoice is blocked (billing sprint F4, C6): Qonto's totals differ from ours, or several Qonto invoices
     * match after an uncertain creation. Neither sent nor debited; to cancel at Qonto by hand.
     */
    BILLING_INVOICE_BLOCKED("Facture mensuelle bloquée : ni envoyée ni prélevée", "ERROR"),

    /**
     * The issue pass found no usable Qonto connection or settlement account (billing sprint F4): no invoice is issued
     * nor sent until it is fixed. A condition of the whole pass, under one subject: repeated at most once per cooldown
     * and per instance while it lasts, as a reminder (wanted: nothing is invoiced meanwhile).
     */
    BILLING_QONTO_NOT_READY("Facturation : connexion Qonto ou compte de règlement inutilisable", "ERROR"),

    /**
     * Qonto refused to send an invoice by the e-invoicing network (billing sprint F4, C11; one 403 for the whole
     * organization: e-invoicing not activated, or CommonLink's SIREN absent from the Annuaire): the invoice went as a
     * PDF by our e-mail.
     */
    QONTO_E_INVOICE_SEND_REFUSED("Facture électronique refusée par Qonto : facture envoyée en PDF par e-mail", "WARN"),

    /** The whole issue pass failed (billing sprint F4); the next sweep retries it. */
    BILLING_INVOICE_ISSUE_PASS_FAILED("Facture mensuelle : passage d'émission en échec", "ERROR"),

    /**
     * An unexpected failure on one invoice during the issue pass (billing sprint F4); the other invoices go on and this
     * one is retried at the next pass (its lease, if any, ends after 10 minutes). Throttled per exception class, not per
     * invoice: one e-mail per cooldown and per instance while the failure lasts, naming the first invoice hit.
     */
    BILLING_INVOICE_ISSUE_FAILED("Facture mensuelle : émission ou envoi en échec inattendu", "ERROR"),

    /**
     * Our invoice e-mail left with less than 10 days before the printed due date, or after it (PDF late, Qonto
     * unreachable, e-mail failure; billing sprint F4, Klem's decision of 09/12): the debit or the transfer deadline it
     * announces moved to the next 15th that leaves 10 days. The Qonto invoice keeps its printed due date; no penalty applies. Raised once per
     * invoice, at its `SENT` transition.
     */
    BILLING_INVOICE_SETTLEMENT_POSTPONED("Facture mensuelle : prélèvement ou virement reporté au 15 suivant", "WARN"),

    /**
     * A monthly invoice announced as a direct debit is not debited (billing sprint F5, C83). No mandate in force, mandate
     * replaced after our e-mail, Qonto invoice not payable: handled by hand, Julian contacts the association and asks for
     * a transfer. Too late, creation refused by Qonto, amount different, contestation lifted too late: presented again
     * automatically, announced by e-mail, never a transfer (Julian, 15/12/2026). The next step of each alert says which.
     * Copied to finances@.
     */
    BILLING_DEBIT_NOT_PRESENTED("Prélèvement de facture non présenté", "ERROR", finance = true),

    /**
     * A debit was declined, rejected or canceled at Qonto (F5, C83). Since F6, the next step says what the application
     * does (new presentation, postponement, transfer) or what is left to do by hand. Copied to finances@.
     */
    BILLING_DEBIT_FAILED("Prélèvement de facture rejeté", "ERROR", finance = true),

    /**
     * A debit was returned by the bank or refunded to the association (F5, C83). Since F6, the next step says what the
     * application does or what is left to do by hand. Copied to finances@.
     */
    BILLING_DEBIT_REVERSED("Prélèvement de facture retourné ou remboursé", "ERROR", finance = true),

    /**
     * The postponed presentation of an invoice failed too (F6, decision 7, article 31): the invoice is to be paid by
     * transfer, e-mail 6 leaves; the formal notice is sent by hand. Copied to finances@.
     */
    BILLING_INVOICE_TRANSFER_DUE("Facture à régler par virement : article 31", "ERROR", finance = true),

    /**
     * Qonto shows an invoice paid (a transfer) while its debit can no longer be canceled (F6, J21): both will arrive;
     * refund the transfer by hand once the debit is settled (e-mail 8). Copied to finances@.
     */
    BILLING_DEBIT_TRANSFER_OVERLAP("Facture réglée deux fois : virement reçu, prélèvement déjà parti", "ERROR", finance = true),

    /**
     * Several Qonto debits were found for one invoice after an uncertain creation (F5, C78): the oldest is kept, the
     * others canceled at once; a cancellation refused must be done in Qonto by hand before the debit date. Copied to
     * finances@.
     */
    BILLING_DEBIT_DUPLICATE_CANCELED("Prélèvement de facture en double annulé", "ERROR", finance = true),

    /**
     * A debit waits for something (F5): Qonto unreachable on the last day of the creation window, no contact e-mail for
     * the reminder, marking paid at Qonto refused, an unknown Qonto status. Retried at each pass.
     */
    BILLING_DEBIT_WAITING("Prélèvement de facture en attente", "WARN"),

    /** An unexpected failure on one debit or reminder (F5); retried at the next pass. */
    BILLING_DEBIT_STEP_FAILED("Prélèvement de facture : échec inattendu", "ERROR"),

    /**
     * The debit pass lifted a suspension for non-payment because nothing is due any more (billing sprint part 2, point 4,
     * F9; rule C of Julian's answers of 17/12/2026: no invoice « à régler par virement », none taken up on a new mandate
     * and unpaid). The detail says whether the collection is restored or stays stopped for another reason (mandate
     * revoked, association suspended by compliance), and whether the e-mail « La collecte de vos campagnes reprend » is
     * queued for the association or not (collection still stopped, or the suspension e-mail had not left). Copied to
     * finances@.
     */
    BILLING_SUSPENSION_LIFTED("Suspension pour impayé levée automatiquement", "WARN", finance = true),

    /**
     * The debit pass took up a direct debit mandate signed while the association's collection is suspended for
     * non-payment (Julian's answers of 17/12/2026, once per mandate): the invoices taken up (number, amount), what
     * happened, next step — the suspension stays in force until they are paid; the curator decides to lift it or not.
     * Copied to finances@.
     */
    BILLING_MANDATE_SIGNED_WHILE_SUSPENDED("Nouveau mandat de prélèvement signé pendant une suspension pour impayé", "WARN", finance = true),

    /**
     * An e-mail of a suspension for non-payment (suspension or lifting) does not leave: no contact e-mail, nothing due to
     * name, refused by the mail server, or an unexpected failure (Julian's answers of 17/12/2026). Retried at each sweep.
     * Copied to finances@: the suspension e-mail is the association's notification of article 31.
     */
    BILLING_SUSPENSION_NOTICE_WAITING("E-mail de suspension pour impayé en attente", "WARN", finance = true),

    /** The whole debit pass failed (F5); retried at the next sweep. */
    BILLING_DEBIT_PASS_FAILED("Prélèvement de facture : passage en échec", "ERROR"),
}

/**
 * Sends the technical incidents raised by [org.commonlink.exception.GlobalExceptionHandler] to the
 * developer mailbox configured under `app.technical`.
 *
 * ### Never breaks the request it reports on
 * Every public entry point is `@Async` and swallows its own exceptions. The one thing this service
 * must never do is throw back into an exception handler: that would turn a handled 500 into an
 * unhandled one and lose the original error entirely. `@Async` also keeps SMTP off the request
 * thread — the sources include the unauthenticated donation widget, which must not wait on a mail
 * server to render its failure.
 *
 * ### Throttling, and why the keys are what they are
 * [reportFailure] de-duplicates on `kind + exception class`, **never on the request path**. Paths
 * carry UUIDs and are attacker-drivable on the public endpoints, so a path-keyed map would grow
 * without bound and could be inflated on purpose. Keyed on exception class, the map is bounded by
 * the number of exception types in the application and needs no eviction. [reportBurst] keys on
 * the kind alone — a handful of entries. The path still travels in the e-mail body, where it is
 * useful and harmless.
 *
 * ### What never goes in the message
 * Path only — no query string, no headers, no request body. E-mail is not an access-controlled
 * channel (same rule as [ComplianceAlertEmailListener]), and query strings routinely carry tokens
 * and addresses. The stack trace *is* included: it is server-side code, not user data, and without
 * it the alert is not actionable.
 *
 * ### Client disconnects are not incidents
 * A browser cancelling an in-flight request surfaces as `ClientAbortException` (a Tomcat
 * `IOException` that `ResponseEntityExceptionHandler` does not absorb) and reaches the catch-all.
 * On a donation widget that is constant background noise, so it is logged but never mailed.
 */
@Service
class TechnicalAlertService(
    private val emailService: EmailService,
    private val properties: TechnicalAlertProperties,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /** Last e-mail instant per `kind|exception-class` signature. Bounded by exception-class count. */
    private val lastSentAt = ConcurrentHashMap<String, Instant>()

    /** Tumbling-window occurrence counters, one per burst-eligible kind. */
    private val bursts = ConcurrentHashMap<TechnicalAlertKind, Burst>()

    /**
     * Reports a failure that deserves an e-mail on its first occurrence.
     *
     * Subsequent occurrences of the same `kind + exception class` are silent until
     * [TechnicalAlertProperties.cooldown] has elapsed; the suppression itself is logged at DEBUG so
     * the gap between "the log shows 4000 errors" and "I received one e-mail" is explainable.
     *
     * @param kind       Incident class, also the throttling bucket.
     * @param httpMethod HTTP method of the failing request, if known.
     * @param path       Request path **without** query string, if known.
     * @param ex         Originating exception; its class is part of the de-duplication key.
     */
    @Async
    fun reportFailure(kind: TechnicalAlertKind, httpMethod: String?, path: String?, ex: Throwable?) {
        try {
            if (isClientDisconnect(ex)) return
            val signature = "${kind.name}|${ex?.javaClass?.name ?: "-"}"
            if (!acquire(signature)) {
                logger.debug("Technical alert {} suppressed by cooldown", signature)
                return
            }
            send(
                kind = kind,
                context = buildMap {
                    put("Requête", "${httpMethod ?: "?"} ${path ?: "?"}")
                    if (ex != null) {
                        put("Exception", ex.javaClass.name)
                        put("Message", ex.message ?: "(aucun)")
                    }
                    put("Anti-répétition", "prochaine alerte identique dans au plus ${properties.cooldown}")
                },
                stackTrace = ex?.let(::renderStackTrace),
            )
        } catch (e: Exception) {
            logger.error("Technical alert {} could not be processed: {}", kind, e.javaClass.simpleName)
        }
    }

    /**
     * Reports an event about one [subject] (a donation reference, an association id), throttled per `kind + subject`
     * instead of per kind: two associations losing their link in the same pass both get an e-mail. Two uses:
     * - events the caller already deduplicates (raised once and stamped in the database), so that the cooldown of one
     *   subject never swallows another subject's only alert;
     * - a lasting condition the caller cannot stamp, under a subject that names the condition rather than one object (a
     *   whole pass, an organization, a class of failure: `BILLING_QONTO_NOT_READY`, `QONTO_E_INVOICE_SEND_REFUSED`,
     *   `BILLING_INVOICE_ISSUE_FAILED`). It is then repeated at most once per cooldown and per instance while the
     *   condition lasts: the caller accepts it as a reminder.
     *
     * @param kind    Incident class.
     * @param subject What the event is about; part of the throttling key and shown in the e-mail.
     * @param detail  Optional extra context (counts, amounts), never personal data.
     */
    @Async
    fun reportForSubject(kind: TechnicalAlertKind, subject: String, detail: String? = null) {
        try {
            val signature = "${kind.name}|subject:$subject"
            if (!acquire(signature)) {
                logger.debug("Technical alert {} suppressed by cooldown", signature)
                return
            }
            send(
                kind = kind,
                context = buildMap {
                    put("Objet", subject)
                    if (detail != null) put("Détail", detail)
                    put("Anti-répétition", "prochaine alerte identique pour cet objet dans au plus ${properties.cooldown}")
                },
                stackTrace = null,
            )
        } catch (e: Exception) {
            logger.error("Technical alert {} could not be processed: {}", kind, e.javaClass.simpleName)
        }
    }

    /**
     * Records one occurrence of a burst-eligible signal and e-mails only once the count reaches
     * [TechnicalAlertProperties.burstThreshold] within [TechnicalAlertProperties.burstWindow].
     *
     * Reaching the threshold resets the window, so a sustained attack produces one e-mail per
     * threshold crossing rather than one per request — and the cooldown applies on top of that.
     *
     * The window is **tumbling**, not sliding: an expired window is discarded rather than aged out
     * occurrence by occurrence. A prober pacing itself just under the threshold per window is
     * therefore never reported. That is the accepted trade for a counter that costs two fields and
     * cannot itself be turned into a memory-exhaustion vector; catching the slow case is the log
     * watch's job, not this channel's.
     *
     * @param kind       Incident class, also the counter and throttling bucket.
     * @param httpMethod HTTP method of the last occurrence, if known.
     * @param path       Request path **without** query string of the last occurrence, if known.
     */
    @Async
    fun reportBurst(kind: TechnicalAlertKind, httpMethod: String?, path: String?) {
        try {
            val threshold = properties.burstThreshold
            if (threshold <= 0) return

            var reached = 0
            bursts.compute(kind) { _, current ->
                val now = Instant.now()
                val counter =
                    if (current == null || Duration.between(current.windowStart, now) > properties.burstWindow) {
                        Burst(now, 0)
                    } else {
                        current
                    }
                counter.count++
                if (counter.count >= threshold) {
                    reached = counter.count
                    Burst(now, 0)
                } else {
                    counter
                }
            }
            if (reached == 0) return

            if (!acquire(kind.name)) {
                logger.debug("Burst alert {} suppressed by cooldown ({} occurrences)", kind, reached)
                return
            }
            send(
                kind = kind,
                context = mapOf(
                    "Occurrences" to "$reached en moins de ${properties.burstWindow}",
                    "Dernière requête" to "${httpMethod ?: "?"} ${path ?: "?"}",
                    "Anti-répétition" to "prochaine alerte identique dans au plus ${properties.cooldown}",
                ),
                stackTrace = null,
            )
        } catch (e: Exception) {
            logger.error("Burst alert {} could not be processed: {}", kind, e.javaClass.simpleName)
        }
    }

    /**
     * Delivers one alert, or explains in the log why it was not delivered.
     *
     * A blank recipient is a configuration state, not an error: it logs at WARN and returns, the
     * same contract as [ComplianceAlertEmailListener].
     */
    private fun send(kind: TechnicalAlertKind, context: Map<String, String>, stackTrace: String?) {
        if (!properties.alertsEnabled) {
            logger.debug("Technical alerting disabled — {} not sent", kind)
            return
        }
        val recipient = properties.notificationEmail
        if (recipient.isBlank()) {
            logger.warn(
                "app.technical.notification-email is not configured — technical alert {} raised with no e-mail sent",
                kind,
            )
            return
        }
        deliver(kind, recipient, context, stackTrace)
        val finance = properties.financeNotificationEmail.trim()
        if (kind.finance && finance.isNotEmpty() && !finance.equals(recipient.trim(), ignoreCase = true)) {
            deliver(kind, finance, context, stackTrace)
        }
    }

    /** E-mails one alert to [recipient]; a failure is logged at WARN, never thrown. */
    private fun deliver(kind: TechnicalAlertKind, recipient: String, context: Map<String, String>, stackTrace: String?) {
        try {
            emailService.sendTechnicalAlert(
                recipientEmail = recipient,
                severity = kind.severity,
                title = kind.title,
                context = context,
                stackTrace = stackTrace,
            )
            logger.info("Technical alert sent: {}", kind)
        } catch (e: Exception) {
            // The incident itself is already in the log at ERROR by the caller, so nothing is lost
            // here — only its push. Logged at WARN to avoid a mail outage masquerading as an
            // application outage in whatever watches the ERROR stream.
            logger.warn("Failed to e-mail technical alert {}: {}", kind, e.javaClass.simpleName)
        }
    }

    /**
     * Atomically checks and stamps the cooldown for one signature.
     *
     * @return `true` when the caller may send, `false` while the cooldown is still running.
     */
    private fun acquire(signature: String): Boolean {
        val now = Instant.now()
        // Subject signatures are one per donation or association: drop the expired ones so the map stays small.
        if (signature.contains("|subject:")) {
            lastSentAt.entries.removeIf { it.key.contains("|subject:") && Duration.between(it.value, now) >= properties.cooldown }
        }
        var allowed = false
        lastSentAt.compute(signature) { _, previous ->
            if (previous == null || Duration.between(previous, now) >= properties.cooldown) {
                allowed = true
                now
            } else {
                previous
            }
        }
        return allowed
    }

    /**
     * Detects a client that hung up mid-response, which is normal traffic rather than a defect.
     *
     * Walks the cause chain looking for an [IOException] whose type or message says the socket
     * went away. The walk is depth-bounded because a self-referencing cause chain, however
     * malformed, must not hang the alerting path.
     */
    private fun isClientDisconnect(ex: Throwable?): Boolean {
        var current = ex
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is IOException) {
                val type = current.javaClass.simpleName
                val message = current.message?.lowercase().orEmpty()
                if (type == "ClientAbortException" ||
                    "broken pipe" in message ||
                    "connection reset" in message ||
                    "connection was aborted" in message
                ) {
                    return true
                }
            }
            val cause = current.cause
            current = if (cause === current) null else cause
            depth++
        }
        return false
    }

    /** Renders a stack trace, truncated so a deep chain cannot produce an unsendable message. */
    private fun renderStackTrace(ex: Throwable): String {
        val writer = StringWriter()
        ex.printStackTrace(PrintWriter(writer))
        val text = writer.toString()
        return if (text.length <= MAX_STACK_TRACE_CHARS) text else text.take(MAX_STACK_TRACE_CHARS) + "\n… (tronqué)"
    }

    /** Mutable occurrence counter for one [TechnicalAlertKind]; only ever touched inside `compute`. */
    private class Burst(val windowStart: Instant, var count: Int)

    private companion object {
        const val MAX_CAUSE_DEPTH = 20
        const val MAX_STACK_TRACE_CHARS = 16_000
    }
}
