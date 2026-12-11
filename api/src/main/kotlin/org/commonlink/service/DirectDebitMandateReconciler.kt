package org.commonlink.service

import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.repository.QontoConnectionRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * Mandate reconciler (SEPA mandate sprint S3): re-reads at Qonto every mandate still awaiting its signature, so that a
 * signature is seen even when its webhook was lost (an asynchronous re-read failing after the 200 loses the event: Qonto
 * considers it delivered and never sends it again). Same safety net as Bridge's and HelloAsso's reconcilers.
 *
 * It also closes a `REQUESTED` mandate older than [DirectDebitMandateSignatureService.STALE_REQUEST_AFTER]: its request
 * stopped between the trace and Qonto, and it would otherwise block the association's next request until then. And it
 * ends the replacements whose cancellation at Qonto failed after the commit (`REPLACED`, S6.1):
 * [DirectDebitMandateService.finishReplacement] re-reads each one, and cancels it when Qonto still shows it signed.
 *
 * A second, slower sweep ([sweepApproved], once a day by default) re-reads every signed (`APPROVED`) mandate: Qonto
 * notifies the signature only, so a mandate canceled at Qonto or at the association's bank, outside the platform, is
 * seen there (audit B1). `APPROVED → CANCELED` sets `revoked_at`: the collection is suspended and the publication
 * refused ([DirectDebitMandateStandingService]). A status Qonto may not give a signed mandate raises a technical alert
 * ([DirectDebitMandateQontoSync]); a 404 keeps it signed and raises one too.
 *
 * It decides nothing itself: re-reads go through [DirectDebitMandateService.reRead], closings through
 * [DirectDebitMandateStateApplier.closeIfStale]. Each mandate is handled independently: a failure on one never stops the
 * sweep. Skipped while CommonLink's Qonto connection is not `ACTIVE` (no token to call with).
 *
 * Absent in demo mode (`app.qonto.mock=true`, decided 04/12): no bean, so neither sweep is scheduled. A demo mandate is
 * signed through the demo signing endpoint, whose webhook is never lost, and is never canceled outside the platform.
 */
@Component
@ConditionalOnProperty(prefix = "app.qonto", name = ["mock"], havingValue = "false", matchIfMissing = true)
class DirectDebitMandateReconciler(
    private val mandateRepository: DirectDebitMandateRepository,
    private val connectionRepository: QontoConnectionRepository,
    private val mandateService: DirectDebitMandateService,
    private val applier: DirectDebitMandateStateApplier,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the stale-request cutoff; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /**
     * One sweep over the mandates in flight (`PENDING_SIGNATURE` ones re-read, stale `REQUESTED` ones closed), then over
     * the `REPLACED` ones ([DirectDebitMandateService.finishReplacement]).
     * Interval: `app.qonto.mandate-reconciler-delay` (`QONTO_MANDATE_RECONCILER_DELAY`, 1 hour by default).
     */
    @Scheduled(
        fixedDelayString = "\${app.qonto.mandate-reconciler-delay:PT1H}",
        initialDelayString = "\${app.qonto.mandate-reconciler-initial-delay:PT2M}",
    )
    fun sweep() {
        if (!connected()) return
        sweepInFlight()
        sweepReplaced()
    }

    /**
     * Re-reads every `APPROVED` mandate at Qonto ([DirectDebitMandateService.reRead]), so that a signed mandate canceled
     * outside the platform becomes `CANCELED` (audit B1): detected within one interval at most. Each mandate
     * independently: a failure (404 included) is logged with its class only and the sweep goes on.
     * Interval: `app.qonto.approved-mandate-sweep-delay` (`QONTO_APPROVED_MANDATE_SWEEP_DELAY`, 1 day by default);
     * first run after `app.qonto.mandate-reconciler-initial-delay`, like [sweep], so a restart never postpones it.
     * Skipped while CommonLink's Qonto connection is not `ACTIVE`.
     */
    @Scheduled(
        fixedDelayString = "\${app.qonto.approved-mandate-sweep-delay:P1D}",
        initialDelayString = "\${app.qonto.mandate-reconciler-initial-delay:PT2M}",
    )
    fun sweepApproved() {
        if (!connected()) return
        val approved = mandateRepository.findApproved()
        if (approved.isEmpty()) return
        var ended = 0
        var failed = 0
        approved.forEach { mandate ->
            val mandateId = mandate.id!!
            runCatching { mandateService.reRead(mandateId) }
                .onSuccess { if (it.changed) ended++ }
                .onFailure {
                    failed++
                    log.warn("Re-read of signed direct debit mandate {} failed: {}", mandateId, it.javaClass.simpleName)
                }
        }
        log.info("Direct debit mandate reconciler: {} signed, {} ended, {} failed", approved.size, ended, failed)
    }

    /** Whether CommonLink's Qonto connection is `ACTIVE` (a token to call Qonto with). */
    private fun connected(): Boolean = connectionRepository.findSingle()?.state == QontoConnectionState.ACTIVE

    /** Re-reads the `PENDING_SIGNATURE` mandates, closes the stale `REQUESTED` ones. */
    private fun sweepInFlight() {
        val inFlight = mandateRepository.findInFlight()
        if (inFlight.isEmpty()) return

        val cutoff = clock.instant().minus(DirectDebitMandateSignatureService.STALE_REQUEST_AFTER)
        var moved = 0
        var failed = 0
        inFlight.forEach { mandate ->
            val mandateId = mandate.id!!
            runCatching {
                if (mandate.status == DirectDebitMandateStatus.REQUESTED) {
                    applier.closeIfStale(mandateId, cutoff)
                } else {
                    mandateService.reRead(mandateId)
                }
            }
                .onSuccess { if (it.changed) moved++ }
                .onFailure {
                    failed++
                    if (it is DirectDebitMandateVanishedException) {
                        log.warn("Direct debit mandate {} unknown at Qonto (closed: {})", mandateId, it.closed)
                    } else {
                        log.warn("Reconciliation of direct debit mandate {} failed: {}", mandateId, it.javaClass.simpleName)
                    }
                }
        }
        log.info("Direct debit mandate reconciler: {} in flight, {} moved, {} failed", inFlight.size, moved, failed)
    }

    /** Ends the replacements still `REPLACED`: each one independently, a failure is logged (class only). */
    private fun sweepReplaced() {
        val replaced = mandateRepository.findReplaced()
        if (replaced.isEmpty()) return
        var ended = 0
        var failed = 0
        replaced.forEach { mandate ->
            val mandateId = mandate.id!!
            runCatching { mandateService.finishReplacement(mandateId) }
                .onSuccess { if (it.to != DirectDebitMandateStatus.REPLACED) ended++ }
                .onFailure {
                    failed++
                    log.warn("Replaced direct debit mandate {} not ended: {}", mandateId, it.javaClass.simpleName)
                }
        }
        log.info("Direct debit mandate reconciler: {} replaced, {} ended, {} failed", replaced.size, ended, failed)
    }
}
