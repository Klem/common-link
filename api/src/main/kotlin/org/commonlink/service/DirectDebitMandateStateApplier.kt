package org.commonlink.service

import jakarta.persistence.EntityManager
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.DirectDebitMandateStatus.APPROVED
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus.CANCELED
import org.commonlink.entity.DirectDebitMandateStatus.CREATION_FAILED
import org.commonlink.entity.DirectDebitMandateStatus.DECLINED
import org.commonlink.entity.DirectDebitMandateStatus.EXPIRED
import org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE
import org.commonlink.entity.DirectDebitMandateStatus.REPLACED
import org.commonlink.entity.DirectDebitMandateStatus.REQUESTED
import org.commonlink.entity.DirectDebitMandateStatus.UNRECOGNISED
import org.commonlink.event.DirectDebitMandateApprovedEvent
import org.commonlink.event.DirectDebitMandateReplacedEvent
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.DirectDebitMandateRepository
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A state change of a SEPA direct debit mandate, as written by [DirectDebitMandateStateApplier].
 *
 * @param mandateId The mandate (`direct_debit_mandates.id`).
 * @param from Status before.
 * @param to Status after; equal to [from] when nothing moved.
 */
class DirectDebitMandateTransition(
    val mandateId: UUID,
    val from: DirectDebitMandateStatus,
    val to: DirectDebitMandateStatus,
) {
    /** True when the status moved. Only one caller sees a given move: what follows a signature runs once. */
    val changed: Boolean get() = from != to

    /** Ids and statuses only: safe to log. */
    override fun toString(): String = "DirectDebitMandateTransition(mandateId=$mandateId, from=$from, to=$to)"
}

/**
 * Writes what Qonto says of a SEPA direct debit mandate onto our row: the only place where a mandate changes state
 * after its creation (SEPA mandate sprint S3). Every state comes from a call to Qonto (creation, re-read), never from a
 * webhook body.
 *
 * Each method locks the row with `FOR NO KEY UPDATE` ([DirectDebitMandateRepository.lockById]) and refreshes it, so
 * concurrent re-reads (webhook, signature request, reconciliation) apply one after the other on fresh data. States move
 * forward only ([allowed]): a final state never moves, [APPROVED] never goes back to awaiting a signature, and a stale
 * re-read changes nothing. The returned [DirectDebitMandateTransition] tells the one caller that saw the move.
 *
 * A move to [APPROVED] publishes [DirectDebitMandateApprovedEvent] inside the same transaction (PDF and copy e-mail of
 * the signed mandate, SEPA mandate sprint S4): it is seen once, whichever path re-read the mandate.
 *
 * A move to [APPROVED] while the association has another [APPROVED] mandate is a replacement (account change, lapsed
 * mandate; S6.1, decision 26): the previous one becomes [REPLACED] in the same transaction, before the new one is
 * written (`uq_direct_debit_mandates_approved` allows one [APPROVED] row and PostgreSQL checks it row by row), and
 * [DirectDebitMandateReplacedEvent] has it canceled at Qonto after the commit.
 *
 * **End reason** (billing sprint F6 bis): a signed mandate leaving for [CANCELED] gets its `end_reason` here, from the
 * reason its caller wrote before calling Qonto ([requestEnd]), so that a webhook or the daily re-read applying the
 * cancellation first still records the right one; without a request, [DirectDebitMandateEndReason.CANCELED_OUTSIDE]
 * (canceled outside the platform), or [DirectDebitMandateEndReason.REPLACED] for a replaced mandate. A replacement writes
 * [DirectDebitMandateEndReason.REPLACED] at once. An end reason once written is never overwritten.
 */
@Service
class DirectDebitMandateStateApplier(
    private val mandateRepository: DirectDebitMandateRepository,
    private val entityManager: EntityManager,
    private val events: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of `updated_at` and `revoked_at`; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Statuses that never change again. */
        val FINAL_STATUSES = setOf(CREATION_FAILED, CANCELED, EXPIRED, DECLINED, UNRECOGNISED)

        /**
         * Our status for Qonto's [qontoStatus]: the documented ones (`pending_signature`, `approved`, `canceled`), the
         * final states named by Qonto's schema (`expired`, `declined`), anything else [UNRECOGNISED] (decision 27).
         * `signed`, shown by one webhook example, is not taken for `approved` (decision 5): to check in the sandbox.
         */
        fun statusOf(qontoStatus: String?): DirectDebitMandateStatus = when (qontoStatus) {
            "pending_signature" -> PENDING_SIGNATURE
            "approved" -> APPROVED
            "canceled" -> CANCELED
            "expired" -> EXPIRED
            "declined" -> DECLINED
            else -> UNRECOGNISED
        }

        /** Whether a mandate may move from [from] to [to]: forward only, see the class description. */
        fun allowed(from: DirectDebitMandateStatus, to: DirectDebitMandateStatus): Boolean = when (from) {
            in FINAL_STATUSES -> false
            APPROVED -> to == CANCELED || to == EXPIRED
            REPLACED -> to == CANCELED || to == EXPIRED || to == DECLINED || to == UNRECOGNISED
            PENDING_SIGNATURE -> to != PENDING_SIGNATURE && to != REQUESTED && to != CREATION_FAILED
            REQUESTED -> to != REQUESTED
            else -> false
        }

        /**
         * `mandate_signature_date` as an instant: an ISO date-time, or a date alone (start of that day, UTC). Null when
         * absent or unreadable (the raw response is kept anyway).
         */
        fun signatureInstantOf(raw: String?): Instant? {
            if (raw.isNullOrBlank()) return null
            return runCatching { OffsetDateTime.parse(raw).toInstant() }
                .recoverCatching { LocalDate.parse(raw).atStartOfDay(ZoneOffset.UTC).toInstant() }
                .getOrNull()
                ?.truncatedTo(ChronoUnit.MICROS)
        }
    }

    /**
     * Applies [qonto] (a creation or re-read answer) to mandate [mandateId].
     *
     * On an [allowed] move, writes the status and what Qonto returns (mandate and client ids, RUM, signature date,
     * IBAN), `revoked_at` when a signed mandate becomes [CANCELED], and the end reason of a signed or replaced mandate
     * becoming [CANCELED] ([endReasonOf]). Without a move, only fills fields still empty.
     * A move to [APPROVED] publishes [DirectDebitMandateApprovedEvent], in this transaction; it first replaces the
     * association's previous [APPROVED] mandate, if any ([replacePrevious]).
     *
     * @throws IllegalStateException when [qonto] is another Qonto mandate than the one already recorded on the row.
     * @throws NotFoundException when the mandate does not exist.
     */
    @Transactional
    fun apply(mandateId: UUID, qonto: QontoMandate): DirectDebitMandateTransition {
        val mandate = lock(mandateId)
        check(mandate.qontoMandateId == null || mandate.qontoMandateId == qonto.id) {
            "Qonto mandate does not match direct debit mandate $mandateId"
        }
        val from = mandate.status
        val target = statusOf(qonto.status)
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val transition = if (allowed(from, target)) {
            // Before any change to this mandate: the previous one must leave APPROVED in the database first.
            if (target == APPROVED) replacePrevious(mandate, now)
            mandate.qontoMandateId = qonto.id
            qonto.clientId?.let { mandate.qontoClientId = it }
            qonto.uniqueMandateReference?.let { mandate.uniqueMandateReference = it }
            signatureInstantOf(qonto.signatureDate)?.let { mandate.signedAt = it }
            qonto.iban?.let { mandate.iban = it }
            if (from == APPROVED && target == CANCELED) mandate.revokedAt = now
            if (target == CANCELED && mandate.endReason == null) endReasonOf(mandate, from)?.let { mandate.endReason = it }
            mandate.status = target
            DirectDebitMandateTransition(mandateId, from, target)
        } else {
            if (from != target) log.debug("Direct debit mandate {}: {} → {} ignored", mandateId, from, target)
            fillEmpty(mandate, qonto)
            DirectDebitMandateTransition(mandateId, from, from)
        }
        mandate.updatedAt = now
        mandateRepository.save(mandate)
        if (transition.changed) log.info("Direct debit mandate {}: {} → {}", mandateId, from, transition.to)
        if (transition.changed && transition.to == APPROVED) events.publishEvent(DirectDebitMandateApprovedEvent(mandateId))
        return transition
    }

    /**
     * Writes [reason] as the end requested for mandate [mandateId], before its caller asks Qonto to cancel it: the move
     * to [CANCELED], whichever path applies it, records it as the end reason. Committed on its own (no caller
     * transaction: the cancellation is an HTTP call).
     *
     * @throws NotFoundException when the mandate does not exist.
     */
    @Transactional
    fun requestEnd(mandateId: UUID, reason: DirectDebitMandateEndReason) {
        val mandate = lock(mandateId)
        mandate.endReasonRequested = reason
        mandate.updatedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        mandateRepository.save(mandate)
    }

    /**
     * Withdraws the end [reason] requested for mandate [mandateId] when Qonto refused the cancellation (or still shows
     * the mandate in force): a later cancellation outside the platform must not inherit it. Another request, or none, is
     * left as is.
     *
     * @throws NotFoundException when the mandate does not exist.
     */
    @Transactional
    fun withdrawEndRequest(mandateId: UUID, reason: DirectDebitMandateEndReason) {
        val mandate = lock(mandateId)
        if (mandate.endReasonRequested != reason) return
        mandate.endReasonRequested = null
        mandate.updatedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        mandateRepository.save(mandate)
    }

    /**
     * Closes a [REQUESTED] mandate as [CREATION_FAILED]: Qonto refused or did not answer its creation. Any other status
     * is left as is (the creation went further than the caller saw).
     */
    @Transactional
    fun markCreationFailed(mandateId: UUID): DirectDebitMandateTransition =
        closeRequested(mandateId) { true }

    /**
     * Closes mandate [mandateId] as [CREATION_FAILED] when it is still [REQUESTED] and was requested before
     * [requestedBefore]: its request stopped between the trace and the call to Qonto, and would block the association.
     */
    @Transactional
    fun closeIfStale(mandateId: UUID, requestedBefore: Instant): DirectDebitMandateTransition =
        closeRequested(mandateId) { it.requestedAt.isBefore(requestedBefore) }

    /**
     * Qonto answered 404 for mandate [mandateId]: closes it as [UNRECOGNISED] when it is [PENDING_SIGNATURE] (its link
     * is dead, the next request creates a new mandate). Any other status is left as is: a signed mandate is never closed
     * on a 404, whose cause is most likely technical (decided 04/12); a final one never moves.
     */
    @Transactional
    fun markVanished(mandateId: UUID): DirectDebitMandateTransition {
        val mandate = lock(mandateId)
        val from = mandate.status
        if (from != PENDING_SIGNATURE) return DirectDebitMandateTransition(mandateId, from, from)
        mandate.status = UNRECOGNISED
        mandate.updatedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        mandateRepository.save(mandate)
        log.info("Direct debit mandate {}: PENDING_SIGNATURE → UNRECOGNISED (unknown at Qonto)", mandateId)
        return DirectDebitMandateTransition(mandateId, from, UNRECOGNISED)
    }

    /**
     * Moves the association's other [APPROVED] mandate, if any, to [REPLACED] (`revoked_at` set) and flushes it at
     * once, so that its UPDATE reaches PostgreSQL before the one making [mandate] [APPROVED]. Publishes
     * [DirectDebitMandateReplacedEvent]. Locks the previous mandate after [mandate]: no other path locks two mandates.
     */
    private fun replacePrevious(mandate: DirectDebitMandate, now: Instant) {
        val previousId = mandateRepository.findFirstByAssociationIdAndStatusIn(mandate.associationId, listOf(APPROVED))
            ?.id?.takeIf { it != mandate.id } ?: return
        val previous = lock(previousId)
        if (previous.status != APPROVED) return
        previous.status = REPLACED
        previous.revokedAt = now
        if (previous.endReason == null) previous.endReason = DirectDebitMandateEndReason.REPLACED
        previous.updatedAt = now
        mandateRepository.saveAndFlush(previous)
        log.info("Direct debit mandate {}: APPROVED → REPLACED by {}", previousId, mandate.id)
        events.publishEvent(DirectDebitMandateReplacedEvent(previousId))
    }

    /** Moves a locked [REQUESTED] mandate to [CREATION_FAILED] when [condition] holds. */
    private fun closeRequested(mandateId: UUID, condition: (DirectDebitMandate) -> Boolean): DirectDebitMandateTransition {
        val mandate = lock(mandateId)
        val from = mandate.status
        if (from != REQUESTED || !condition(mandate)) return DirectDebitMandateTransition(mandateId, from, from)
        mandate.status = CREATION_FAILED
        mandate.updatedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        mandateRepository.save(mandate)
        log.info("Direct debit mandate {}: REQUESTED → CREATION_FAILED", mandateId)
        return DirectDebitMandateTransition(mandateId, from, CREATION_FAILED)
    }

    /**
     * The end reason of [mandate] moving from [from] to [CANCELED]: the requested one, else
     * [DirectDebitMandateEndReason.REPLACED] for a replaced mandate, [DirectDebitMandateEndReason.CANCELED_OUTSIDE] for a
     * signed one; null for a mandate never signed (a request canceled before its signature has no end reason).
     */
    private fun endReasonOf(mandate: DirectDebitMandate, from: DirectDebitMandateStatus): DirectDebitMandateEndReason? =
        when (from) {
            APPROVED -> mandate.endReasonRequested ?: DirectDebitMandateEndReason.CANCELED_OUTSIDE
            REPLACED -> DirectDebitMandateEndReason.REPLACED
            else -> null
        }

    /** Fills the Qonto fields of [mandate] that are still empty; never overwrites one. */
    private fun fillEmpty(mandate: DirectDebitMandate, qonto: QontoMandate) {
        if (mandate.qontoMandateId == null) mandate.qontoMandateId = qonto.id
        if (mandate.qontoClientId == null) mandate.qontoClientId = qonto.clientId
        if (mandate.uniqueMandateReference == null) mandate.uniqueMandateReference = qonto.uniqueMandateReference
        if (mandate.signedAt == null) mandate.signedAt = signatureInstantOf(qonto.signatureDate)
        if (mandate.iban == null) mandate.iban = qonto.iban
    }

    /**
     * Mandate [mandateId] locked for this transaction, refreshed: with open-in-view, a copy loaded earlier in the same
     * request would otherwise be returned stale.
     */
    private fun lock(mandateId: UUID): DirectDebitMandate {
        val mandate = mandateRepository.lockById(mandateId)
            ?: throw NotFoundException("Direct debit mandate not found: $mandateId")
        entityManager.refresh(mandate)
        return mandate
    }
}
