package org.commonlink.service

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service

/**
 * Triggers the pass of the 1st ([MonthlyInvoiceService.run], billing sprint F3), then the issue pass
 * ([MonthlyInvoiceIssueService.issuePending], billing sprint F4), then the debit pass ([BillingDebitService.runPending],
 * billing sprint F5, C89): a `fixedDelay` sweep like every other scheduled job of
 * the API, not a `cron`. The services decide themselves what to do: the pass of the 1st bills a month once and does
 * nothing once it is closed; the issue pass works on the invoices' statuses, so an issue that failed or was uncertain is
 * taken up again at the next sweep. A restart around the 1st neither duplicates nor misses anything, and a start on the
 * 2nd catches up the 1st.
 *
 * Absent when `app.billing.invoice-sweep.enabled` is false (the tests drive the passes themselves).
 */
@Service
@ConditionalOnProperty(prefix = "app.billing.invoice-sweep", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class MonthlyInvoiceScheduler(
    private val monthlyInvoiceService: MonthlyInvoiceService,
    private val monthlyInvoiceIssueService: MonthlyInvoiceIssueService,
    private val billingDebitService: BillingDebitService,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * One sweep: the pass of the 1st, the issue pass, then the debit pass, each in its own `runCatching`, so that a
     * failure of one never stops the others. Interval: `app.billing.invoice-sweep.delay` (`BILLING_INVOICE_SWEEP_DELAY`, 15 minutes);
     * first run after `app.billing.invoice-sweep.initial-delay` (`BILLING_INVOICE_SWEEP_INITIAL_DELAY`, 5 minutes). A
     * failure of a whole pass is logged and alerted ([TechnicalAlertKind.BILLING_INVOICE_PASS_FAILED],
     * [TechnicalAlertKind.BILLING_INVOICE_ISSUE_PASS_FAILED], [TechnicalAlertKind.BILLING_DEBIT_PASS_FAILED], throttled
     * by exception class); the next sweep retries it.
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
        runCatching { monthlyInvoiceIssueService.issuePending() }
            .onFailure {
                log.error("Monthly invoice issue pass failed: {}", it.javaClass.simpleName, it)
                alerts.reportFailure(TechnicalAlertKind.BILLING_INVOICE_ISSUE_PASS_FAILED, null, null, it)
            }
        runCatching { billingDebitService.runPending() }
            .onFailure {
                log.error("Debit pass failed: {}", it.javaClass.simpleName, it)
                alerts.reportFailure(TechnicalAlertKind.BILLING_DEBIT_PASS_FAILED, null, null, it)
            }
    }
}
