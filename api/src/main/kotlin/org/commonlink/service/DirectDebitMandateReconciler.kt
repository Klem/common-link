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
 * stopped between the trace and Qonto, and it would otherwise block the association's next request until then.
 *
 * It decides nothing itself: re-reads go through [DirectDebitMandateService.reRead], closings through
 * [DirectDebitMandateStateApplier.closeIfStale]. Each mandate is handled independently: a failure on one never stops the
 * sweep. Skipped while CommonLink's Qonto connection is not `ACTIVE` (no token to call with).
 *
 * Absent in demo mode (`app.qonto.mock=true`, decided 04/12): no bean, so nothing is scheduled. A demo mandate is
 * signed through the demo signing endpoint, whose webhook is never lost.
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
     * One sweep over the mandates in flight: `PENDING_SIGNATURE` ones are re-read, stale `REQUESTED` ones closed.
     * Interval: `app.qonto.mandate-reconciler-delay` (`QONTO_MANDATE_RECONCILER_DELAY`, 1 hour by default).
     */
    @Scheduled(
        fixedDelayString = "\${app.qonto.mandate-reconciler-delay:PT1H}",
        initialDelayString = "\${app.qonto.mandate-reconciler-initial-delay:PT2M}",
    )
    fun sweep() {
        val connection = connectionRepository.findSingle()
        if (connection == null || connection.state != QontoConnectionState.ACTIVE) return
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
}
