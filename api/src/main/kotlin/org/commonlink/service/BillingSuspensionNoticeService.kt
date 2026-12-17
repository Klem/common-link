package org.commonlink.service

import org.commonlink.config.BillingProperties
import org.commonlink.entity.AssociationStatus
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.BillingSuspensionNotice
import org.commonlink.entity.BillingSuspensionNoticeKind
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingSuspensionNoticeRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Why the collection of an association stays stopped once its suspension for non-payment is lifted (D3 of the plan). */
enum class CollectionStopReason(val label: String) {
    /** Its direct debit mandate is revoked ([DirectDebitMandateStanding.suspendedByRevocation]). */
    MANDATE_REVOKED("mandat de prélèvement révoqué"),

    /** The association is suspended by compliance ([AssociationStatus.SUSPENDED]). */
    COMPLIANCE_SUSPENDED("association suspendue par la conformité"),

    /** A new suspension for non-payment is in force (lifted, then suspended again before the e-mail left). */
    SUSPENDED_AGAIN("nouvelle suspension pour impayé en vigueur"),
}

/** What [BillingSuspensionNoticeService] did with one notice. */
enum class BillingSuspensionNoticeOutcome {
    /** The e-mail left. */
    SENT,

    /** Not sent, and never will be. */
    CANCELED,

    /** Not sent this sweep (lease of another instance, no address, nothing due yet, SMTP failure): retried at the next one. */
    WAITING,
}

/**
 * Sends the e-mails of the suspensions for non-payment queued by [BillingSuspensionStore] (Julian's answers of
 * 17/12/2026, plan step D; table `billing_suspension_notices`), oldest first, each taken under a lease of [LEASE]
 * ([BillingSuspensionNoticeStore.claim]), its content computed when it leaves, from what is true at that moment.
 *
 * Called by the billing sweep ([MonthlyInvoiceScheduler.sweep]) in its own step after the debit pass, not inside
 * [BillingDebitService.runPending]: that pass returns before anything when `app.billing.debit.enabled` is false (local
 * and staging) or the Qonto connection does not open, and these e-mails need neither (database and SMTP only; the
 * curator may suspend or lift by hand at any time). After the debit pass, so that a suspension it lifts in the same
 * sweep cancels its unsent suspension e-mail instead of sending it right before the lifting one.
 *
 * **Suspension** ([BillingSuspensionNoticeKind.SUSPENDED], [sendSuspended]):
 * 1. the suspension is lifted already → canceled (then its lifting e-mail is canceled too, below);
 * 2. the invoices due ([BillingTransferDueReader.invoicesDue]: to pay by transfer, or taken up on a new direct debit
 *    mandate meanwhile and unpaid — the e-mail still leaves then, it is the notification of article 31, in its D6
 *    wording); none while still in force → waits, alerted (the automatic lifting needs the debit pass);
 * 3. no contact e-mail → alerted (throttled), retried;
 * 4. the e-mail leaves ([EmailService.sendCollectionSuspended]), then [BillingSuspensionNoticeStore.markSent]; refused
 *    by the mail server → alerted (throttled), retried.
 *
 * **Lifting** ([BillingSuspensionNoticeKind.LIFTED], [sendLifted]):
 * 1. the suspension e-mail never left (canceled) → canceled; still to send (another instance may be sending it) →
 *    waits: the suspension e-mail is resolved first, sent or canceled;
 * 2. the collection stays stopped for another reason ([stillStopped], D3) → canceled, logged;
 * 3. no contact e-mail → alerted (throttled), retried;
 * 4. the e-mail leaves ([EmailService.sendCollectionResumed]), then [BillingSuspensionNoticeStore.markSent]; refused by
 *    the mail server → alerted (throttled), retried.
 *
 * Neither the lifting nor the suspension cancels the other's notice in its own transaction: a notice under a live lease
 * may be leaving, and only its sender knows whether it left.
 */
@Service
class BillingSuspensionNoticeService(
    private val noticeRepository: BillingSuspensionNoticeRepository,
    private val suspensionRepository: BillingSuspensionRepository,
    private val profileRepository: AssociationProfileRepository,
    private val transferDueReader: BillingTransferDueReader,
    private val standingService: DirectDebitMandateStandingService,
    private val store: BillingSuspensionNoticeStore,
    private val emailService: EmailService,
    private val alerts: TechnicalAlertService,
    private val properties: BillingProperties,
    @Value("\${app.frontend-url}") private val frontendUrl: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the leases; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Lease of an instance on a notice, far above an SMTP sending. */
        val LEASE: Duration = Duration.ofMinutes(10)
    }

    /**
     * Sends the e-mails due, oldest first (see the class description). A failure on one notice is logged (id only),
     * alerted, its lease released, and the others go on.
     *
     * @return how many e-mails left.
     */
    fun sendDue(): Int {
        var sent = 0
        noticeRepository.findToSend(now().minus(LEASE)).forEach { notice ->
            try {
                val outcome = when (notice.kind) {
                    BillingSuspensionNoticeKind.SUSPENDED -> sendSuspended(notice)
                    BillingSuspensionNoticeKind.LIFTED -> sendLifted(notice)
                }
                if (outcome == BillingSuspensionNoticeOutcome.SENT) sent++
            } catch (ex: Exception) {
                log.warn("Suspension notice {} failed: {}", notice.id, ex.javaClass.simpleName)
                store.release(notice.id, now())
                alerts.reportForSubject(
                    TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING,
                    "e-mail de suspension pour impayé, échec inattendu ${ex.javaClass.simpleName}",
                    "avis ${notice.id} ; nouvel essai au balayage suivant (journal : « Suspension notice … failed »)",
                )
            }
        }
        return sent
    }

    /**
     * Why the collection of association [associationId] stays stopped now, though no suspension for non-payment is in
     * force any more (D3): a new suspension in force, a revoked mandate, or a suspension by compliance; null when it
     * resumes. Read when the lifting e-mail leaves, and by the automatic lifting's alert.
     */
    fun stillStopped(associationId: UUID): CollectionStopReason? {
        val standing = standingService.standing(associationId)
        return when {
            standing.suspendedForNonPayment -> CollectionStopReason.SUSPENDED_AGAIN
            standing.suspendedByRevocation -> CollectionStopReason.MANDATE_REVOKED
            profileRepository.findById(associationId).map { it.status }.orElse(null) == AssociationStatus.SUSPENDED ->
                CollectionStopReason.COMPLIANCE_SUSPENDED
            else -> null
        }
    }

    /** Whether the suspension e-mail of [suspension] has left. */
    fun suspensionEmailSent(suspension: BillingSuspension): Boolean =
        noticeRepository.findBySuspensionIdAndKind(suspension.id, BillingSuspensionNoticeKind.SUSPENDED)?.sentAt != null

    /** The suspension e-mail of [notice] (see the class description). */
    internal fun sendSuspended(notice: BillingSuspensionNotice): BillingSuspensionNoticeOutcome {
        if (!store.claim(notice.id, now(), now().minus(LEASE))) return BillingSuspensionNoticeOutcome.WAITING
        val suspension = suspensionRepository.findById(notice.suspensionId).orElseThrow()
        if (suspension.liftedAt != null) return cancel(notice, "the suspension is lifted already")
        val associationId = suspension.associationId
        val profile = profileRepository.findById(associationId).orElseThrow()
        val invoices = transferDueReader.invoicesDue(associationId)
        if (invoices.isEmpty()) {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING,
                "association ${profile.name} ($associationId), e-mail de suspension sans facture due",
                "suspension pour impayé en vigueur mais plus aucune facture due (réglées ou contestées) : e-mail de suspension " +
                    "non envoyé ; la passe de prélèvement lève la suspension (prélèvements activés, Qonto joignable), sinon " +
                    "la lever à la main ; nouvel essai à chaque balayage",
            )
            return waiting(notice)
        }
        val recipient = recipientOf(profile.contactEmail) ?: return noAddress(notice, profile.name, associationId, "de suspension")
        val email = CollectionSuspendedEmail(
            recipient = recipient,
            formalNoticeSentOn = suspension.formalNoticeSentOn,
            suspendedOn = BillingPeriod.dayOf(suspension.suspendedAt),
            invoiceNumbers = invoices.map { it.qontoInvoiceNumber!! },
            byTransfer = invoices.all { BillingInvoiceDisplay.isToPayByTransfer(it) },
            invoicesPageUrl = frontendUrl.trimEnd('/') + properties.invoiceIssue.invoicesPagePath,
        )
        try {
            emailService.sendCollectionSuspended(email)
        } catch (ex: Exception) {
            return refusedByMailServer(notice, ex, profile.name, associationId, "de suspension")
        }
        store.markSent(notice.id, now())
        log.info("Suspension e-mail of suspension {} sent ({} invoices, by transfer: {})", suspension.id, invoices.size, email.byTransfer)
        return BillingSuspensionNoticeOutcome.SENT
    }

    /** The lifting e-mail of [notice] (see the class description). */
    internal fun sendLifted(notice: BillingSuspensionNotice): BillingSuspensionNoticeOutcome {
        if (!store.claim(notice.id, now(), now().minus(LEASE))) return BillingSuspensionNoticeOutcome.WAITING
        val suspended = noticeRepository.findBySuspensionIdAndKind(notice.suspensionId, BillingSuspensionNoticeKind.SUSPENDED)
        if (suspended == null || suspended.canceledAt != null) return cancel(notice, "the suspension e-mail never left")
        if (suspended.sentAt == null) {
            log.info("Suspension notice {} waits: the suspension e-mail is not resolved yet", notice.id)
            return waiting(notice)
        }
        val suspension = suspensionRepository.findById(notice.suspensionId).orElseThrow()
        val associationId = suspension.associationId
        stillStopped(associationId)?.let { return cancel(notice, "the collection stays stopped ($it)") }
        val profile = profileRepository.findById(associationId).orElseThrow()
        val recipient = recipientOf(profile.contactEmail) ?: return noAddress(notice, profile.name, associationId, "de reprise de la collecte")
        try {
            emailService.sendCollectionResumed(CollectionResumedEmail(recipient))
        } catch (ex: Exception) {
            return refusedByMailServer(notice, ex, profile.name, associationId, "de reprise de la collecte")
        }
        store.markSent(notice.id, now())
        log.info("Lifting e-mail of suspension {} sent", suspension.id)
        return BillingSuspensionNoticeOutcome.SENT
    }

    /** The contact e-mail trimmed, or null when missing or blank. */
    private fun recipientOf(contactEmail: String?): String? = contactEmail?.trim()?.ifEmpty { null }

    /** No contact e-mail: alerted (throttled per association and e-mail), retried at the next sweep. */
    private fun noAddress(notice: BillingSuspensionNotice, name: String, associationId: UUID, which: String): BillingSuspensionNoticeOutcome {
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING,
            "association $name ($associationId), e-mail $which sans adresse",
            "aucune adresse de contact : e-mail $which non envoyé ; renseigner l'adresse de contact de l'association, " +
                "nouvel essai à chaque balayage",
        )
        return waiting(notice)
    }

    /**
     * The mail server refused the e-mail: logged, alerted (throttled per association and e-mail: the suspension e-mail is
     * the notification of article 31, so its absence must be known), retried at the next sweep.
     */
    private fun refusedByMailServer(
        notice: BillingSuspensionNotice, ex: Exception, name: String, associationId: UUID, which: String,
    ): BillingSuspensionNoticeOutcome {
        log.warn("Suspension notice {} not sent: {}", notice.id, ex.javaClass.simpleName)
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING,
            "association $name ($associationId), e-mail $which refusé à l'envoi",
            "échec de l'envoi (${ex.javaClass.simpleName}) : l'association n'a pas reçu l'e-mail $which ; nouvel essai à chaque " +
                "balayage ; vérifier l'adresse de contact de l'association et le service d'envoi des e-mails",
        )
        return waiting(notice)
    }

    /** [notice] not sent this sweep: lease released. */
    private fun waiting(notice: BillingSuspensionNotice): BillingSuspensionNoticeOutcome {
        store.release(notice.id, now())
        return BillingSuspensionNoticeOutcome.WAITING
    }

    /** [notice] must not leave any more: canceled. */
    private fun cancel(notice: BillingSuspensionNotice, why: String): BillingSuspensionNoticeOutcome {
        store.cancel(notice.id, now())
        log.info("Suspension notice {} canceled: {}", notice.id, why)
        return BillingSuspensionNoticeOutcome.CANCELED
    }

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
