package org.commonlink.service

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service

/**
 * Triggers the pass of the 1st ([MonthlyInvoiceService.run], billing sprint F3): a `fixedDelay` sweep like every other
 * scheduled job of the API, not a `cron`. The service decides itself which month to bill and does nothing once it is
 * closed, so a restart around the 1st neither duplicates nor misses anything, and a start on the 2nd catches up.
 *
 * Absent when `app.billing.invoice-sweep.enabled` is false (the tests drive the pass themselves).
 */
@Service
@ConditionalOnProperty(prefix = "app.billing.invoice-sweep", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class MonthlyInvoiceScheduler(
    private val monthlyInvoiceService: MonthlyInvoiceService,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * One sweep. Interval: `app.billing.invoice-sweep.delay` (`BILLING_INVOICE_SWEEP_DELAY`, 15 minutes); first run
     * after `app.billing.invoice-sweep.initial-delay` (`BILLING_INVOICE_SWEEP_INITIAL_DELAY`, 5 minutes). A failure of
     * the whole pass is logged and alerted ([TechnicalAlertKind.BILLING_INVOICE_PASS_FAILED], throttled by exception
     * class); the next sweep retries it.
     */
    @Scheduled(
        fixedDelayString = "\${app.billing.invoice-sweep.delay:PT15M}",
        initialDelayString = "\${app.billing.invoice-sweep.initial-delay:PT5M}",
    )
    fun sweep() {
        runCatching { monthlyInvoiceService.run() }
            .onFailure {
                log.error("Monthly invoice pass failed: {}", it.javaClass.simpleName, it)
                alerts.reportFailure(TechnicalAlertKind.BILLING_INVOICE_PASS_FAILED, null, null, it)
            }
    }
}
