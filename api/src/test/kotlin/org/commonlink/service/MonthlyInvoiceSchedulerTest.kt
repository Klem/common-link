package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.commonlink.config.BillingProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import java.time.Duration

/**
 * Covers [MonthlyInvoiceScheduler]: interval and initial delay are the bare configured properties (`jpa-rules`), set
 * with the same defaults in the three yml files as in [BillingProperties], disabled in tests; the issue pass (F4) runs
 * after the pass of the 1st, each failure alerted on its own, never escaping the scheduler thread and never stopping the
 * other pass; the issue switches of F4 per environment (C14, C21); the debit pass (F5, C89) runs last, alerted with
 * its own kind, and its switch is on in production only (C90); the suspension e-mails (17/12/2026) are a step of their
 * own after it, whatever it did.
 */
class MonthlyInvoiceSchedulerTest {

    private val ymlFiles = listOf("application.yml", "application-staging.yml", "application-prod.yml")

    private fun yml(file: String) = javaClass.classLoader.getResource(file)!!.readText()

    @Test
    fun `interval and initial delay are the bare configured properties, set in the 3 yml files - one hour in prod`() {
        val sweep = MonthlyInvoiceScheduler::class.java.getMethod("sweep").getAnnotation(Scheduled::class.java)

        assertEquals("\${app.billing.invoice-sweep.delay:PT15M}", sweep.fixedDelayString)
        assertEquals("\${app.billing.invoice-sweep.initial-delay:PT5M}", sweep.initialDelayString)
        ymlFiles.forEach { file ->
            val yml = yml(file)
            val delay = if (file == "application-prod.yml") "PT1H" else "PT15M"
            assertTrue(yml.contains("delay: \${BILLING_INVOICE_SWEEP_DELAY:$delay}"), file)
            assertTrue(yml.contains("initial-delay: \${BILLING_INVOICE_SWEEP_INITIAL_DELAY:PT5M}"), file)
            assertTrue(yml.contains("grace: \${BILLING_INVOICE_SWEEP_GRACE:PT1H}"), file)
            assertTrue(yml.contains("enabled: \${BILLING_INVOICE_SWEEP_ENABLED:true}"), file)
        }
    }

    @Test
    fun `the yml defaults are the property defaults`() {
        val defaults = BillingProperties().invoiceSweep

        assertEquals(Duration.parse("PT15M"), defaults.delay)
        assertEquals(Duration.parse("PT5M"), defaults.initialDelay)
        assertEquals(Duration.parse("PT1H"), defaults.grace)
        assertTrue(defaults.enabled)
    }

    /**
     * C14: off locally and on staging, on in production; e-invoicing off on staging only; the Billing screen as the
     * e-mail's link everywhere (billing sprint F8).
     */
    @Test
    fun `issue switches per environment - Kotlin defaults off, local off, staging off, prod on`() {
        val defaults = BillingProperties().invoiceIssue
        assertFalse(defaults.enabled)
        assertFalse(defaults.eInvoicingEnabled)
        assertEquals("/fr/dashboard/association/billing", defaults.invoicesPagePath)

        val expected = mapOf(
            "application.yml" to ("false" to "true"),
            "application-staging.yml" to ("false" to "false"),
            "application-prod.yml" to ("true" to "true"),
        )
        expected.forEach { (file, switches) ->
            val yml = yml(file)
            assertTrue(yml.contains("enabled: \${BILLING_INVOICE_ISSUE_ENABLED:${switches.first}}"), file)
            assertTrue(yml.contains("e-invoicing-enabled: \${BILLING_E_INVOICING_ENABLED:${switches.second}}"), file)
            assertTrue(yml.contains("invoices-page-path: \${BILLING_INVOICES_PAGE_PATH:/fr/dashboard/association/billing}"), file)
        }
    }

    @Test
    fun `the scheduler is conditional on app billing invoice-sweep enabled, disabled in tests`() {
        val condition = MonthlyInvoiceScheduler::class.java.getAnnotation(ConditionalOnProperty::class.java)

        assertEquals("app.billing.invoice-sweep", condition.prefix)
        assertEquals(listOf("enabled"), condition.name.toList())
        assertEquals("true", condition.havingValue)
        assertTrue(condition.matchIfMissing)
        val testYml = yml("application-test.yml")
        assertTrue(Regex("billing:\\s+invoice-sweep:\\s+enabled: false").containsMatchIn(testYml))
    }

    @Test
    fun `the issue pass runs after the pass of the 1st`() {
        val service = mockk<MonthlyInvoiceService>()
        val issue = mockk<MonthlyInvoiceIssueService>()
        every { service.run() } returns null
        every { issue.issuePending() } returns null

        val debit = mockk<BillingDebitService>()
        every { debit.runPending() } returns null

        MonthlyInvoiceScheduler(service, issue, debit, mockk(relaxed = true), mockk(relaxed = true)).sweep()

        verifyOrder {
            service.run()
            issue.issuePending()
            debit.runPending()
        }
    }

    @Test
    fun `the suspension e-mails leave after the debit pass - even when it did nothing (debits off, Qonto unusable) or failed`() {
        val debit = mockk<BillingDebitService>()
        val notices = mockk<BillingSuspensionNoticeService>()
        every { notices.sendDue() } returns 1
        listOf<() -> BillingDebitPassReport?>({ null }, { throw IllegalStateException("database down") }).forEach { outcome ->
            every { debit.runPending() } answers { outcome() }
            MonthlyInvoiceScheduler(mockk(relaxed = true), mockk(relaxed = true), debit, notices, mockk(relaxed = true)).sweep()
        }
        verify(exactly = 2) { notices.sendDue() }
        verifyOrder {
            debit.runPending()
            notices.sendDue()
        }
    }

    @Test
    fun `failed suspension e-mails are alerted with their own kind, never thrown to the scheduler thread`() {
        val notices = mockk<BillingSuspensionNoticeService>()
        val alerts = mockk<TechnicalAlertService>(relaxed = true)
        val failure = IllegalStateException("database down")
        every { notices.sendDue() } throws failure

        MonthlyInvoiceScheduler(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), notices, alerts).sweep()

        verify(exactly = 1) { alerts.reportFailure(TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING, null, null, failure) }
    }

    @Test
    fun `a failed pass of the 1st is alerted and the issue pass still runs`() {
        val service = mockk<MonthlyInvoiceService>()
        val issue = mockk<MonthlyInvoiceIssueService>()
        val alerts = mockk<TechnicalAlertService>(relaxed = true)
        val failure = IllegalStateException("database down")
        every { service.run() } throws failure
        every { issue.issuePending() } returns null

        MonthlyInvoiceScheduler(service, issue, mockk(relaxed = true), mockk(relaxed = true), alerts).sweep()

        verify(exactly = 1) { service.run() }
        verify(exactly = 1) { issue.issuePending() }
        verify(exactly = 1) { alerts.reportFailure(TechnicalAlertKind.BILLING_INVOICE_PASS_FAILED, null, null, failure) }
    }

    @Test
    fun `a failed issue pass is alerted with its own kind, never thrown to the scheduler thread`() {
        val service = mockk<MonthlyInvoiceService>()
        val issue = mockk<MonthlyInvoiceIssueService>()
        val alerts = mockk<TechnicalAlertService>(relaxed = true)
        val failure = IllegalStateException("database down")
        every { service.run() } returns null
        every { issue.issuePending() } throws failure

        MonthlyInvoiceScheduler(service, issue, mockk(relaxed = true), mockk(relaxed = true), alerts).sweep()

        verify(exactly = 1) { alerts.reportFailure(TechnicalAlertKind.BILLING_INVOICE_ISSUE_PASS_FAILED, null, null, failure) }
        verify(exactly = 0) { alerts.reportFailure(TechnicalAlertKind.BILLING_INVOICE_PASS_FAILED, any(), any(), any()) }
    }

    @Test
    fun `a failed debit pass is alerted with its own kind after the two other passes ran`() {
        val service = mockk<MonthlyInvoiceService>()
        val issue = mockk<MonthlyInvoiceIssueService>()
        val debit = mockk<BillingDebitService>()
        val alerts = mockk<TechnicalAlertService>(relaxed = true)
        val failure = IllegalStateException("database down")
        every { service.run() } returns null
        every { issue.issuePending() } returns null
        every { debit.runPending() } throws failure

        MonthlyInvoiceScheduler(service, issue, debit, mockk(relaxed = true), alerts).sweep()

        verify(exactly = 1) { issue.issuePending() }
        verify(exactly = 1) { alerts.reportFailure(TechnicalAlertKind.BILLING_DEBIT_PASS_FAILED, null, null, failure) }
        verify(exactly = 0) { alerts.reportFailure(TechnicalAlertKind.BILLING_INVOICE_ISSUE_PASS_FAILED, any(), any(), any()) }
    }

    @Test
    fun `debit switch per environment - Kotlin default off, local on, staging off, prod on`() {
        assertFalse(BillingProperties().debit.enabled)
        mapOf("application.yml" to "true", "application-staging.yml" to "false", "application-prod.yml" to "true")
            .forEach { (file, enabled) ->
                val yml = yml(file)
                assertTrue(yml.contains("enabled: \${BILLING_DEBIT_ENABLED:$enabled}"), file)
                assertTrue(yml.contains("finance-notification-email: \${APP_FINANCE_NOTIFICATION_EMAIL:}"), file)
            }
    }
}
