package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [BillingDebitFollower] (billing sprint F5, plan F5.3), store and Qonto mocked: one alert per change of the re-read
 * collection, « révocation probable » on the reason groups of C8, the reversal after a marking at Qonto, the invoice
 * marked paid at once when settled, and the marking retried or alerted. The mapping of C81 itself is proven on
 * PostgreSQL ([org.commonlink.repository.BillingDebitFlowPostgresTest]).
 */
class BillingDebitFollowerTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val store = mockk<BillingDebitStore>()
    private val gateway = mockk<QontoGateway>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    private val now = Instant.parse("2027-01-15T10:00:00Z")
    private val associationId = UUID.randomUUID()
    private val invoice = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = BillingInvoiceStatus.PAID, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        paidAt = Instant.parse("2027-01-22T09:00:00Z"), createdAt = now, updatedAt = now,
    )
    private val debit = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoice.id, mandateId = UUID.randomUUID(), collectionDate = LocalDate.of(2027, 1, 15),
        amount = BigDecimal("96.00"), reference = "F-2027-001", status = BillingDebitStatus.SCHEDULED,
        qontoSubscriptionId = "sub-1", requestedAt = now, createdAt = now, updatedAt = now,
    )

    private fun follower() = BillingDebitFollower(invoiceRepository, profileRepository, store, gateway, alerts)
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private fun collection(status: String, group: String? = null, code: String? = null) = QontoDirectDebitCollection(
        "col-1", "sub-1", BigDecimal("96.00"), LocalDate.of(2027, 1, 15), "F-2027-001", status, null, code, group, "RUM-1",
    )

    private fun reread(status: String, group: String? = null, code: String? = null, change: BillingDebitChange, marked: Boolean = false) {
        every { gateway.listDirectDebitCollections("token", "sub-1", 1) } returns
            QontoDirectDebitCollectionPage(listOf(collection(status, group, code)), null)
        every { store.applyCollection(debit.id, any(), now) } returns (change to marked)
        every { invoiceRepository.findById(invoice.id) } returns Optional.of(invoice)
        every { profileRepository.findById(associationId) } returns Optional.empty()
    }

    @Test
    fun `nothing moved - no alert, nothing marked`() {
        reread("pending", change = BillingDebitChange.NONE)

        assertEquals(BillingDebitChange.NONE, follower().follow(debit, "token"))

        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
        verify(exactly = 0) { gateway.markInvoiceAsPaid(any(), any(), any()) }
    }

    @Test
    fun `settled - the invoice is marked paid at Qonto on the Paris day of its payment`() {
        reread("completed", change = BillingDebitChange.SETTLED)
        every { gateway.markInvoiceAsPaid("token", "qi-1", LocalDate.of(2027, 1, 22)) } returns mockk(relaxed = true)
        every { store.markQontoPaid(invoice.id, now) } returns true

        assertEquals(BillingDebitChange.SETTLED, follower().follow(debit, "token"))

        verify(exactly = 1) { store.markQontoPaid(invoice.id, now) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `rejected for no_mandate - FAILED alert saying the revocation is probable, with group and code`() {
        reread("rejected", group = "no_mandate", code = "MD01", change = BillingDebitChange.FAILED)
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, any(), capture(detail)) }
        assertTrue(detail.captured.contains("révocation probable"))
        assertTrue(detail.captured.contains("no_mandate") && detail.captured.contains("MD01"))
    }

    @Test
    fun `rejected for insufficient funds - FAILED alert without revocation`() {
        reread("rejected", group = "insufficient_funds", change = BillingDebitChange.FAILED)
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, any(), capture(detail)) }
        assertFalse(detail.captured.contains("révocation"))
    }

    @Test
    fun `refunded after being marked paid at Qonto - REVERSED alert asks to unmark it by hand`() {
        reread("refunded", change = BillingDebitChange.REVERSED, marked = true)
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_REVERSED, any(), capture(detail)) }
        assertTrue(detail.captured.contains("non payée"))
    }

    @Test
    fun `no collection yet - re-read recorded, nothing applied`() {
        every { gateway.listDirectDebitCollections("token", "sub-1", 1) } returns QontoDirectDebitCollectionPage(emptyList(), null)
        every { store.markFollowed(debit.id, now) } returns Unit

        assertEquals(BillingDebitChange.NONE, follower().follow(debit, "token"))

        verify(exactly = 1) { store.markFollowed(debit.id, now) }
        verify(exactly = 0) { store.applyCollection(any(), any(), any()) }
    }

    @Test
    fun `marking paid - unreachable retried silently, refused alerted, never recorded`() {
        every { profileRepository.findById(associationId) } returns Optional.empty()
        every { gateway.markInvoiceAsPaid("token", "qi-1", any()) } throws QontoUnavailableException("POST")
        assertFalse(follower().markPaid(invoice, "token"))
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }

        every { gateway.markInvoiceAsPaid("token", "qi-1", any()) } throws QontoRequestRefusedException("POST", 422, "invalid")
        assertFalse(follower().markPaid(invoice, "token"))
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, any(), any()) }
        verify(exactly = 0) { store.markQontoPaid(any(), any()) }
    }
}
