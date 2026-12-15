package org.commonlink.service

import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * Which invoices a newly signed mandate takes up ([BillingNewMandateStore.takenUp], billing sprint F6 bis, plan H, K2).
 * The take-up itself (locks, transitions, notice queued once, `due_announced_at`) runs on PostgreSQL in
 * [org.commonlink.repository.BillingDebitPostgresTest].
 */
class BillingNewMandateStoreTest {

    private val associationId = UUID.randomUUID()

    /** Signed on Thursday 04/03/2027 (midnight UTC, as Qonto gives it). */
    private val mandate = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = "qm-2",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-2", signedAt = Instant.parse("2027-03-04T00:00:00Z"),
        requestedBy = UUID.randomUUID(), requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président",
        authorised = true, requestedAt = Instant.parse("2027-03-01T00:00:00Z"), requestedIp = "127.0.0.1",
        createdAt = Instant.parse("2027-03-01T00:00:00Z"), updatedAt = Instant.parse("2027-03-04T00:00:00Z"),
    )

    /** An invoice in [status], its e-mail left at [sentAt]. */
    private fun invoice(
        status: BillingInvoiceStatus,
        settlement: BillingInvoiceSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        sentAt: Instant = Instant.parse("2027-03-01T01:00:00Z"),
    ) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2027, 2),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"), status = status,
        qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-010", issueDate = LocalDate.of(2027, 3, 1),
        dueDate = LocalDate.of(2027, 3, 15), sentAt = sentAt, announcedSettlement = settlement,
        announcedSettlementDate = LocalDate.of(2027, 3, 15), createdAt = sentAt, updatedAt = sentAt,
    )

    @Test
    fun `to be paid by transfer - taken up whatever the reason`() {
        BillingInvoiceTransferReason.entries.forEach { reason ->
            val invoice = invoice(BillingInvoiceStatus.TRANSFER_DUE).also { it.transferReason = reason }
            assertTrue(BillingNewMandateStore.takenUp(invoice, mandate), reason.name)
        }
    }

    @Test
    fun `settlement failed - taken up for a mandate missing or replaced only, never for another failure`() {
        BillingInvoiceSettlementProblem.entries.forEach { problem ->
            val invoice = invoice(BillingInvoiceStatus.SETTLEMENT_FAILED).also { it.settlementProblem = problem }
            val expected = problem == BillingInvoiceSettlementProblem.MANDATE_REPLACED ||
                problem == BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE
            assertTrue(BillingNewMandateStore.takenUp(invoice, mandate) == expected, problem.name)
        }
    }

    @Test
    fun `sent - by transfer, or as a debit announced before the signature (e-mail 3 trap) - taken up, announced after it - left`() {
        assertTrue(BillingNewMandateStore.takenUp(invoice(BillingInvoiceStatus.SENT, BillingInvoiceSettlement.TRANSFER), mandate))
        assertTrue(BillingNewMandateStore.takenUp(invoice(BillingInvoiceStatus.SENT), mandate))
        val sameDay = invoice(BillingInvoiceStatus.SENT, sentAt = Instant.parse("2027-03-04T08:00:00Z"))
        assertTrue(BillingNewMandateStore.takenUp(sameDay, mandate))
        val noticeAfter = invoice(BillingInvoiceStatus.SENT).also { it.noticeSentAt = Instant.parse("2027-03-05T08:00:00Z") }
        assertFalse(BillingNewMandateStore.takenUp(noticeAfter, mandate))
        val takenUpHere = invoice(BillingInvoiceStatus.SENT).also { it.announcedMandateId = mandate.id }
        assertFalse(BillingNewMandateStore.takenUp(takenUpHere, mandate))
        val takenUpEarlier = invoice(BillingInvoiceStatus.SENT, sentAt = Instant.parse("2027-03-10T08:00:00Z"))
            .also { it.announcedMandateId = UUID.randomUUID() }
        assertTrue(BillingNewMandateStore.takenUp(takenUpEarlier, mandate))
    }

    @Test
    fun `waiting for a notice - taken up from an earlier mandate, left to the notice after a failed debit`() {
        val earlier = invoice(BillingInvoiceStatus.NOTICE_DUE).also { it.announcedMandateId = UUID.randomUUID() }
        assertTrue(BillingNewMandateStore.takenUp(earlier, mandate))
        assertFalse(BillingNewMandateStore.takenUp(invoice(BillingInvoiceStatus.NOTICE_DUE), mandate))
        val here = invoice(BillingInvoiceStatus.NOTICE_DUE).also { it.announcedMandateId = mandate.id }
        assertFalse(BillingNewMandateStore.takenUp(here, mandate))
    }

    @Test
    fun `debiting, paid and the issue statuses - never taken up`() {
        listOf(BillingInvoiceStatus.DEBITING, BillingInvoiceStatus.PAID, BillingInvoiceStatus.ISSUED, BillingInvoiceStatus.BLOCKED)
            .forEach { assertFalse(BillingNewMandateStore.takenUp(invoice(it), mandate), it.name) }
    }
}
