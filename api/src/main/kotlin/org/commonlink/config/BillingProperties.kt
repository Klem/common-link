package org.commonlink.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * CommonLink's monthly invoices (billing sprints F3 and F4), block `app.billing` of the three yml files. No secret, safe
 * defaults: every variable is optional.
 *
 * @property invoiceSweep The pass of the 1st ([org.commonlink.service.MonthlyInvoiceScheduler]).
 * @property invoiceIssue The issue of the invoices at Qonto and their sending ([org.commonlink.service.MonthlyInvoiceIssueService]).
 * @property debit The debit of the invoices (billing sprint F5, [org.commonlink.service.BillingDebitService]).
 */
@ConfigurationProperties(prefix = "app.billing")
data class BillingProperties(
    val invoiceSweep: InvoiceSweep = InvoiceSweep(),
    val invoiceIssue: InvoiceIssue = InvoiceIssue(),
    val debit: Debit = Debit(),
) {
    /**
     * The debit pass of billing sprint F5 ([org.commonlink.service.BillingDebitService], C90), run by the same sweep
     * after the issue pass: reminders 5 days before, creation of the debits at Qonto, re-read of their outcome, invoices
     * marked paid at Qonto.
     *
     * @property enabled `BILLING_DEBIT_ENABLED`: false = nothing is debited nor reminded (local and staging by default,
     *   the Kotlin default too); true in production, where false stops the debits without stopping the invoices and
     *   without a redeployment. Independent of [InvoiceIssue.enabled].
     */
    data class Debit(val enabled: Boolean = false)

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

    /**
     * The issue pass of billing sprint F4 (C14, C21), run by the same sweep right after the pass of the 1st. The Kotlin
     * defaults are the safe ones (nothing issued, no e-invoicing); each yml file sets its environment's values.
     *
     * @property enabled           `BILLING_INVOICE_ISSUE_ENABLED`: false = no invoice is issued at Qonto nor sent (local
     *   and staging by default, so that a sandbox connection never invoices the database's associations nor writes to
     *   real contact addresses); true in production, where false stops the issue without a redeployment.
     * @property eInvoicingEnabled `BILLING_E_INVOICING_ENABLED`: false = every invoice goes as a PDF by our e-mail, the
     *   client's reachability is not even read (staging: the sandbox has no e-invoicing); true locally (demo mode) and in
     *   production.
     * @property invoicesPagePath  `BILLING_INVOICES_PAGE_PATH`: path, on `app.frontend-url`, of the link of our debit
     *   reminder e-mail; the association's dashboard home (`/fr/dashboard/association`) by default, since the Billing
     *   screen does not exist yet (C21). The invoice e-mail carries no link until then (Julian's text of 10/12/2026); F8
     *   switches the default to the Billing screen and gives the invoice e-mail its link back, in its own commit.
     */
    data class InvoiceIssue(
        val enabled: Boolean = false,
        val eInvoicingEnabled: Boolean = false,
        val invoicesPagePath: String = DEFAULT_INVOICES_PAGE_PATH,
    )

    companion object {
        /** The home of the association's dashboard, until the Billing tab of F8 part 1 exists. */
        const val DEFAULT_INVOICES_PAGE_PATH = "/fr/dashboard/association"
    }
}
