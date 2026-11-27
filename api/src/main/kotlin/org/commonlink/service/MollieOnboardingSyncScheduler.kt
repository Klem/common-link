package org.commonlink.service

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service

/**
 * Scheduled driver of the Mollie onboarding status sweep ([MollieOnboardingSyncExecutor]).
 *
 * Fires every `app.mollie.connect.onboarding-sync.fixed-delay-ms` (default 1 min) after an
 * initial `…initial-delay-ms` (default 2 min). `fixedDelay` semantics: the gap is measured from the
 * end of the previous tick, so a slow tick never overlaps the next one. The tick is cheap: the
 * executor only calls Mollie for the connections whose recheck interval has elapsed.
 *
 * Off unless `app.mollie.connect.onboarding-sync.enabled=true` (missing key = off): since the switch
 * to HelloAsso no association onboards through Mollie, and a tick every minute only costs
 * infrastructure. The key gates the bean only; `app.mollie.connect.disable-onboarding-sync` stays
 * checked by the executor and also gates the association's forced refresh in
 * [MollieConnectService], so it cannot serve as the schedule switch without disabling that refresh.
 *
 * [org.springframework.scheduling.annotation.EnableScheduling] is activated by
 * [org.commonlink.config.SchedulingConfig].
 */
@Service
@ConditionalOnProperty(
    prefix = "app.mollie.connect.onboarding-sync",
    name = ["enabled"],
    havingValue = "true",
    matchIfMissing = false,
)
class MollieOnboardingSyncScheduler(private val executor: MollieOnboardingSyncExecutor) {

    private val logger = LoggerFactory.getLogger(javaClass)

    /** One sweep tick; delegates entirely to [MollieOnboardingSyncExecutor.sweep]. */
    @Scheduled(
        fixedDelayString = "\${app.mollie.connect.onboarding-sync.fixed-delay-ms:60000}",
        initialDelayString = "\${app.mollie.connect.onboarding-sync.initial-delay-ms:120000}",
    )
    fun tick() {
        logger.debug("Mollie onboarding sync: scheduled sweep tick")
        executor.sweep()
    }
}
