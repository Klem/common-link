package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceNoticeRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * [BillingDebitStore] for the debits that fail, or are not presented, through no fault of the association (Julian's
 * rule of 15/12/2026): each case → `NOTICE_DUE`, no settlement problem, no transfer, the presentation unchanged, and one
 * `RETRY` notice for that presentation, on the failed debit or without one. A refund contested as unauthorized (MD01)
 * stays `SETTLEMENT_FAILED`. Repositories mocked, the saved notice captured; the same paths on a real database are in
 * [org.commonlink.repository.BillingDebitPostgresTest].
 */
class BillingDebitStoreTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val debitRepository = mockk<BillingDebitRepository>()
    private val mandateRepository = mockk<DirectDebitMandateRepository>(relaxed = true)
    private val noticeRepository = mockk<BillingInvoiceNoticeRepository>()
    private val store = BillingDebitStore(invoiceRepository, debitRepository, mandateRepository, noticeRepository)

    private val now = Instant.parse("2027-01-13T09:00:00Z")
    private val collectionDate = LocalDate.of(2027, 1, 15)
    private val saved = mutableListOf<BillingInvoiceNotice>()

    init {
        val notice = slot<BillingInvoiceNotice>()
        every { noticeRepository.save(capture(notice)) } answers { notice.captured.also { saved += it } }
    }

    /** An invoice announced as a debit on [collectionDate], in [status], for [presentation]. */
    private fun invoice(status: BillingInvoiceStatus, presentation: Short = 1) = BillingInvoice(
        id = UUID.randomUUID(), associationId = UUID.randomUUID(), periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = status, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        issueDate = LocalDate.of(2027, 1, 1), dueDate = collectionDate, sentAt = Instant.parse("2027-01-01T01:00:00Z"),
        sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        announcedSettlementDate = collectionDate, issuedAt = Instant.parse("2027-01-01T00:30:00Z"),
        createdAt = Instant.parse("2027-01-01T00:00:00Z"), updatedAt = Instant.parse("2027-01-01T01:00:00Z"),
    ).also {
        it.presentation = presentation
        every { invoiceRepository.findForUpdate(it.id) } returns it
    }

    /** A debit of [invoice] in [status], locked by the store. */
    private fun debit(invoice: BillingInvoice, status: BillingDebitStatus) = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoice.id, mandateId = UUID.randomUUID(), collectionDate = collectionDate,
        amount = BigDecimal("96.00"), reference = "F-2027-001", requestedAt = now, claimedAt = now, createdAt = now, updatedAt = now,
    ).also {
        it.status = status
        it.qontoSubscriptionId = "sub-1"
        every { debitRepository.findForUpdate(it.id) } returns it
    }

    private fun collection(status: String, group: String? = null, code: String? = null) =
        QontoDirectDebitCollection("col-1", "sub-1", BigDecimal("96.00"), collectionDate, "F-2027-001", status, null, code, group, "RUM-1")

    /** The invoice presented again for [presentation], and the single `RETRY` notice saved, on [debitId]. */
    private fun assertRetried(invoice: BillingInvoice, presentation: Short, debitId: UUID?) {
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, invoice.status)
        assertNull(invoice.settlementProblem)
        assertNull(invoice.transferReason)
        assertEquals(presentation, invoice.presentation)
        assertEquals(now, invoice.updatedAt)
        val notice = saved.single()
        assertEquals(BillingInvoiceNoticeKind.RETRY, notice.kind)
        assertEquals(invoice.id, notice.invoiceId)
        assertEquals(debitId, notice.debitId)
        assertEquals(presentation, notice.presentation)
        assertNull(notice.collectionDate)
        assertNull(notice.sentAt)
    }

    @Test
    fun `not created in time, before any debit row - RETRY without a debit, once`() {
        val invoice = invoice(BillingInvoiceStatus.SENT)

        assertTrue(store.retryBeforeDebit(invoice.id, now))

        assertRetried(invoice, 1, null)
        assertFalse(store.retryBeforeDebit(invoice.id, now))
        assertEquals(1, saved.size)
    }

    @Test
    fun `not created in time - an invoice announced as a transfer is left alone`() {
        val invoice = invoice(BillingInvoiceStatus.SENT).also { it.announcedSettlement = BillingInvoiceSettlement.TRANSFER }

        assertFalse(store.retryBeforeDebit(invoice.id, now))

        assertEquals(BillingInvoiceStatus.SENT, invoice.status)
        verify(exactly = 0) { noticeRepository.save(any()) }
    }

    @Test
    fun `creation refused by Qonto or not found after the window - debit REFUSED, RETRY on that debit, presentation 2 kept`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING, presentation = 2)
        val debit = debit(invoice, BillingDebitStatus.REQUESTED)

        assertTrue(store.markRefused(debit.id, now))

        assertEquals(BillingDebitStatus.REFUSED, debit.status)
        assertNull(debit.claimedAt)
        assertRetried(invoice, 2, debit.id)
        assertFalse(store.markRefused(debit.id, now))
    }

    @Test
    fun `created with another amount - debit CANCELED, RETRY on that debit, presentation 3 kept, never a transfer`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING, presentation = 3)
        val debit = debit(invoice, BillingDebitStatus.REQUESTED)

        assertTrue(store.markCanceled(debit.id, "sub-9", now))

        assertEquals(BillingDebitStatus.CANCELED, debit.status)
        assertEquals("sub-9", debit.qontoSubscriptionId)
        assertRetried(invoice, 3, debit.id)
    }

    @Test
    fun `rejected on our side - RETRY on the failed debit, presentation not counted`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)

        val applied = store.applyCollection(debit.id, collection("rejected", group = "configuration_error"), now)

        assertEquals(BillingDebitChange.FAILED, applied.change)
        assertEquals(BillingDebitFailure.OUR_SIDE, applied.failure)
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, applied.invoiceStatus)
        assertEquals(1, applied.presentation)
        assertNull(applied.transferReason)
        assertEquals(BillingDebitStatus.FAILED, debit.status)
        assertRetried(invoice, 1, debit.id)
    }

    @Test
    fun `declined by Qonto on the last presentation - RETRY for presentation 3, never TRANSFER_DUE`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING, presentation = 3)
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)

        val applied = store.applyCollection(debit.id, collection("declined"), now)

        assertEquals(BillingDebitFailure.QONTO_DECLINED, applied.failure)
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, applied.invoiceStatus)
        assertEquals(3, applied.presentation)
        assertRetried(invoice, 3, debit.id)
    }

    @Test
    fun `refunded as unauthorized MD01 - SETTLEMENT_FAILED DEBIT_REVERSED as before, no notice`() {
        val invoice = invoice(BillingInvoiceStatus.PAID)
        val debit = debit(invoice, BillingDebitStatus.SETTLED)

        val applied = store.applyCollection(debit.id, collection("refunded", group = "no_mandate", code = "MD01"), now)

        assertEquals(BillingDebitFailure.UNAUTHORIZED_REFUND, applied.failure)
        assertEquals(BillingInvoiceStatus.SETTLEMENT_FAILED, invoice.status)
        assertEquals(BillingInvoiceSettlementProblem.DEBIT_REVERSED, invoice.settlementProblem)
        assertEquals(now, invoice.toPayByTransferSince)
        assertEquals(1.toShort(), invoice.presentation)
        verify(exactly = 0) { noticeRepository.save(any()) }
    }

    @Test
    fun `refused by the bank on the postponed presentation - TRANSFER_DUE POSTPONEMENT_FAILED, dated for the curator card (V124)`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING, presentation = 3)
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)

        store.applyCollection(debit.id, collection("rejected", group = "insufficient_funds", code = "AM04"), now)

        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, invoice.status)
        assertEquals(org.commonlink.entity.BillingInvoiceTransferReason.POSTPONEMENT_FAILED, invoice.transferReason)
        assertEquals(now, invoice.toPayByTransferSince)
        assertEquals(now, BillingInvoiceDisplay.toPayByTransferSince(invoice))
        assertEquals(BillingInvoiceNoticeKind.TRANSFER, saved.single().kind)
    }

    @Test
    fun `refused by the bank after a RETRY - counted from the unchanged presentation, REFUSED notice for presentation 2`() {
        // A RETRY left the invoice at presentation 1; its new presentation is refused by the bank.
        val invoice = invoice(BillingInvoiceStatus.DEBITING, presentation = 1)
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)

        store.applyCollection(debit.id, collection("rejected", group = "insufficient_funds", code = "AM04"), now)

        assertEquals(BillingInvoiceStatus.NOTICE_DUE, invoice.status)
        assertEquals(2.toShort(), invoice.presentation)
        assertEquals(BillingInvoiceNoticeKind.REFUSED, saved.single().kind)
        assertEquals(2.toShort(), saved.single().presentation)
    }
}
