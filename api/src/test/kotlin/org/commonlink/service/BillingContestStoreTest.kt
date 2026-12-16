package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceNoticeRepository
import org.commonlink.repository.BillingInvoiceRepository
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
 * [BillingContestStore.lift] (billing sprint F6 plan F, C8; Julian's rule of 15/12/2026): lifted once the reminder day of
 * the announced debit has come → presented again (`NOTICE_DUE`, notice `RETRY` without a debit, the presentation kept),
 * never by hand; lifted before → left `SENT`, no notice. Repositories mocked; the same path on a real database is in
 * [org.commonlink.repository.BillingDebitPostgresTest].
 */
class BillingContestStoreTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val debitRepository = mockk<BillingDebitRepository>()
    private val noticeRepository = mockk<BillingInvoiceNoticeRepository>()
    private val store = BillingContestStore(invoiceRepository, debitRepository, noticeRepository)

    private val associationId = UUID.randomUUID()
    private val now = Instant.parse("2027-01-11T09:00:00Z")
    private val collectionDate = LocalDate.of(2027, 1, 15)

    /** A contested `SENT` invoice announced as a debit on Friday 15/01/2027 (reminder day: Sunday 10/01), presentation 2. */
    private fun contested() = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = BillingInvoiceStatus.SENT, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        issueDate = LocalDate.of(2027, 1, 1), dueDate = collectionDate, sentAt = Instant.parse("2027-01-01T01:00:00Z"),
        sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        announcedSettlementDate = collectionDate, issuedAt = Instant.parse("2027-01-01T00:30:00Z"),
        createdAt = Instant.parse("2027-01-01T00:00:00Z"), updatedAt = Instant.parse("2027-01-01T01:00:00Z"),
    ).also {
        it.presentation = 2
        it.contestedAt = Instant.parse("2027-01-05T09:00:00Z")
        it.contestedBy = UUID.randomUUID()
        every { invoiceRepository.findForUpdate(it.id) } returns it
    }

    @Test
    fun `lifted on or after the reminder day - NOTICE_DUE with a RETRY notice without a debit, presentation kept`() {
        val invoice = contested()
        val notice = slot<BillingInvoiceNotice>()
        every { noticeRepository.save(capture(notice)) } answers { notice.captured }

        val lifted = store.lift(associationId, invoice.id, LocalDate.of(2027, 1, 11), now)

        assertTrue(lifted.tooLate)
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, invoice.status)
        assertNull(invoice.settlementProblem)
        assertNull(invoice.contestedAt)
        assertNull(invoice.contestedBy)
        assertEquals(2.toShort(), invoice.presentation)
        assertEquals(BillingInvoiceNoticeKind.RETRY, notice.captured.kind)
        assertEquals(invoice.id, notice.captured.invoiceId)
        assertNull(notice.captured.debitId)
        assertEquals(2.toShort(), notice.captured.presentation)
    }

    @Test
    fun `lifted before the reminder day - SENT again, no notice`() {
        val invoice = contested()

        val lifted = store.lift(associationId, invoice.id, LocalDate.of(2027, 1, 9), now)

        assertFalse(lifted.tooLate)
        assertEquals(BillingInvoiceStatus.SENT, invoice.status)
        verify(exactly = 0) { noticeRepository.save(any()) }
    }
}
