package org.commonlink.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * CommonLink's monthly invoices (billing sprint F3), block `app.billing` of the three yml files. No secret, safe
 * defaults: every variable is optional.
 *
 * @property invoiceSweep The pass of the 1st ([org.commonlink.service.MonthlyInvoiceScheduler]).
 */
@ConfigurationProperties(prefix = "app.billing")
data class BillingProperties(
    val invoiceSweep: InvoiceSweep = InvoiceSweep(),
) {
    /**
     * The pass of the 1st: a `fixedDelay` sweep that bills the previous month once, then reads one row per interval.
     *
     * @property enabled      `BILLING_INVOICE_SWEEP_ENABLED`; false = no scheduler bean (tests drive the pass).
     * @property delay        `BILLING_INVOICE_SWEEP_DELAY`, interval between two sweeps (15 minutes). Read by the
     *   `@Scheduled` placeholder, declared here for documentation.
     * @property initialDelay `BILLING_INVOICE_SWEEP_INITIAL_DELAY`, first sweep after startup (5 minutes): a start on
     *   the 2nd catches up the 1st. Read by the `@Scheduled` placeholder.
     * @property grace        `BILLING_INVOICE_SWEEP_GRACE`, how long after midnight (Paris) on the 1st the previous
     *   month is billed (1 hour): a payment of 23:59 is re-read by the HelloAsso reconciler within that hour.
     */
    data class InvoiceSweep(
        val enabled: Boolean = true,
        val delay: Duration = Duration.ofMinutes(15),
        val initialDelay: Duration = Duration.ofMinutes(5),
        val grace: Duration = Duration.ofHours(1),
    )
}
