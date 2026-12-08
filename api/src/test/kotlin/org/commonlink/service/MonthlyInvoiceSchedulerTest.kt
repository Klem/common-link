package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.config.BillingProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import java.time.Duration

/**
 * Covers [MonthlyInvoiceScheduler]: interval and initial delay are the bare configured properties (`jpa-rules`), set
 * with the same defaults in the three yml files as in [BillingProperties], disabled in tests, and a failed pass is
 * alerted and never escapes the scheduler thread.
 */
class MonthlyInvoiceSchedulerTest {

    private val ymlFiles = listOf("application.yml", "application-staging.yml", "application-prod.yml")

    @Test
    fun `interval and initial delay are the bare configured properties, set in the 3 yml files`() {
        val sweep = MonthlyInvoiceScheduler::class.java.getMethod("sweep").getAnnotation(Scheduled::class.java)

        assertEquals("\${app.billing.invoice-sweep.delay:PT15M}", sweep.fixedDelayString)
        assertEquals("\${app.billing.invoice-sweep.initial-delay:PT5M}", sweep.initialDelayString)
        ymlFiles.forEach { file ->
            val yml = javaClass.classLoader.getResource(file)!!.readText()
            assertTrue(yml.contains("delay: \${BILLING_INVOICE_SWEEP_DELAY:PT15M}"), file)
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

    @Test
    fun `the scheduler is conditional on app billing invoice-sweep enabled, disabled in tests`() {
        val condition = MonthlyInvoiceScheduler::class.java.getAnnotation(ConditionalOnProperty::class.java)

        assertEquals("app.billing.invoice-sweep", condition.prefix)
        assertEquals(listOf("enabled"), condition.name.toList())
        assertEquals("true", condition.havingValue)
        assertTrue(condition.matchIfMissing)
        val testYml = javaClass.classLoader.getResource("application-test.yml")!!.readText()
        assertTrue(Regex("billing:\\s+invoice-sweep:\\s+enabled: false").containsMatchIn(testYml))
    }

    @Test
    fun `a failed pass is alerted, never thrown to the scheduler thread`() {
        val service = mockk<MonthlyInvoiceService>()
        val alerts = mockk<TechnicalAlertService>(relaxed = true)
        val failure = IllegalStateException("database down")
        every { service.run() } throws failure

        MonthlyInvoiceScheduler(service, alerts).sweep()

        verify(exactly = 1) { service.run() }
        verify(exactly = 1) { alerts.reportFailure(TechnicalAlertKind.BILLING_INVOICE_PASS_FAILED, null, null, failure) }
    }
}
