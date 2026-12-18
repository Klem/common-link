package org.commonlink.service

import org.junit.jupiter.api.Assertions.assertNull
import org.commonlink.dto.BillingInvoiceDisplayStatus
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * [BillingInvoiceDisplay.of]: one test per rule of the display status (billing sprint F8, lot B), plus the edges: the
 * debit date itself, a contested invoice later paid, a notice for an earlier date or canceled, and every DEBITING
 * combination giving a status.
 */
class BillingInvoiceDisplayTest {

    private val now = Instant.parse("2027-01-01T08:00:00Z")
    private val debitDate = LocalDate.of(2027, 1, 15)
    private val beforeDebit = LocalDate.of(2027, 1, 10)

    private fun invoice(
        status: BillingInvoiceStatus,
        settlement: BillingInvoiceSettlement? = BillingInvoiceSettlement.DIRECT_DEBIT,
        date: LocalDate? = debitDate,
    ) = BillingInvoice(
        id = UUID.randomUUID(),
        associationId = UUID.randomUUID(),
        periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("100.00"),
        feeRate = BigDecimal("0.0800"),
        netAmount = BigDecimal("8.00"),
        vatRate = BigDecimal("0.2000"),
        vatAmount = BigDecimal("1.60"),
        totalAmount = BigDecimal("9.60"),
        status = status,
        announcedSettlement = settlement,
        announcedSettlementDate = date,
        createdAt = now,
        updatedAt = now,
    )

    private fun debit(invoice: BillingInvoice, status: BillingDebitStatus, date: LocalDate = debitDate) = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoice.id, mandateId = UUID.randomUUID(), collectionDate = date,
        amount = invoice.totalAmount, reference = "F-2027-001", status = status, requestedAt = now, createdAt = now,
        updatedAt = now,
    )

    private fun notice(
        invoice: BillingInvoice,
        kind: BillingInvoiceNoticeKind,
        date: LocalDate? = debitDate,
        sent: Boolean = true,
        canceled: Boolean = false,
    ) = BillingInvoiceNotice(
        id = UUID.randomUUID(), invoiceId = invoice.id, debitId = UUID.randomUUID(), kind = kind, presentation = 2,
        collectionDate = date, sentAt = if (sent) now else null, canceledAt = if (canceled) now else null,
        createdAt = now, updatedAt = now,
    )

    private fun display(status: BillingInvoiceDisplayStatus, date: LocalDate? = null) = BillingInvoiceDisplay(status, date)

    @Test
    fun `PAID - settled on the Paris day of paidAt`() {
        // 23:30 UTC on 14 January is already 15 January in Paris.
        val invoice = invoice(BillingInvoiceStatus.PAID).apply { paidAt = Instant.parse("2027-01-14T23:30:00Z") }
        assertEquals(display(BillingInvoiceDisplayStatus.SETTLED, LocalDate.of(2027, 1, 15)),
            BillingInvoiceDisplay.of(invoice, debit(invoice, BillingDebitStatus.SETTLED), emptyList(), debitDate))
    }

    @Test
    fun `contested and not paid - contested without date`() {
        val invoice = invoice(BillingInvoiceStatus.SENT).apply { contestedAt = now }
        assertEquals(display(BillingInvoiceDisplayStatus.CONTESTED), BillingInvoiceDisplay.of(invoice, null, emptyList(), beforeDebit))
    }

    @Test
    fun `contested then paid - settled wins`() {
        val invoice = invoice(BillingInvoiceStatus.PAID).apply {
            contestedAt = now
            paidAt = Instant.parse("2027-01-20T10:00:00Z")
        }
        assertEquals(display(BillingInvoiceDisplayStatus.SETTLED, LocalDate.of(2027, 1, 20)),
            BillingInvoiceDisplay.of(invoice, null, emptyList(), beforeDebit))
    }

    @Test
    fun `TRANSFER_DUE - to pay by transfer`() {
        val invoice = invoice(BillingInvoiceStatus.TRANSFER_DUE)
        assertEquals(display(BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER),
            BillingInvoiceDisplay.of(invoice, debit(invoice, BillingDebitStatus.FAILED), emptyList(), beforeDebit))
    }

    @Test
    fun `SENT as a transfer invoice - to pay by transfer`() {
        val invoice = invoice(BillingInvoiceStatus.SENT, BillingInvoiceSettlement.TRANSFER)
        assertEquals(display(BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER), BillingInvoiceDisplay.of(invoice, null, emptyList(), beforeDebit))
    }

    @Test
    fun `SETTLEMENT_FAILED - to pay by transfer for MD01 or no mandate in force only, Julian 15-12`() {
        val expected = mapOf(
            BillingInvoiceSettlementProblem.DEBIT_REVERSED to true,
            BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE to true,
            BillingInvoiceSettlementProblem.MANDATE_REPLACED to true,
            BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE to false,
        )
        // Every problem the enum holds is decided here: a new one must be added on purpose.
        assertEquals(BillingInvoiceSettlementProblem.entries.toSet(), expected.keys)
        expected.forEach { (problem, transfer) ->
            val invoice = invoice(BillingInvoiceStatus.SETTLEMENT_FAILED).apply { settlementProblem = problem }
            assertEquals(transfer, BillingInvoiceDisplay.isToPayByTransfer(invoice), problem.name)
            assertEquals(transfer, BillingInvoiceDisplay.of(invoice, null, emptyList(), beforeDebit).status == BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER, problem.name)
        }
        // Without a problem (never written): not a transfer.
        assertFalse(BillingInvoiceDisplay.isToPayByTransfer(invoice(BillingInvoiceStatus.SETTLEMENT_FAILED)))
        assertEquals(display(BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER),
            BillingInvoiceDisplay.of(invoice(BillingInvoiceStatus.SETTLEMENT_FAILED).apply { settlementProblem = BillingInvoiceSettlementProblem.DEBIT_REVERSED }, null, emptyList(), beforeDebit))
    }

    @Test
    fun `SETTLEMENT_FAILED on an invoice canceled at Qonto - never to pay by transfer, never our bank details`() {
        val invoice = invoice(BillingInvoiceStatus.SETTLEMENT_FAILED).apply {
            settlementProblem = BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE
        }
        assertEquals(false, BillingInvoiceDisplay.isToPayByTransfer(invoice))
        assertNotEquals(BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER, BillingInvoiceDisplay.of(invoice, null, emptyList(), beforeDebit).status)
    }

    @Test
    fun `NOTICE_DUE - refused after a FAILED debit, refunded after a REVERSED one, refused without debit (Q2)`() {
        val invoice = invoice(BillingInvoiceStatus.NOTICE_DUE)
        assertEquals(display(BillingInvoiceDisplayStatus.REFUSED),
            BillingInvoiceDisplay.of(invoice, debit(invoice, BillingDebitStatus.FAILED), emptyList(), debitDate))
        assertEquals(display(BillingInvoiceDisplayStatus.REFUNDED),
            BillingInvoiceDisplay.of(invoice, debit(invoice, BillingDebitStatus.REVERSED), emptyList(), debitDate))
        assertEquals(display(BillingInvoiceDisplayStatus.REFUSED), BillingInvoiceDisplay.of(invoice, null, emptyList(), debitDate))
    }

    @Test
    fun `early transfer deadline - only after e-mail 5 for the announced date, until that day, never contested`() {
        val invoice = invoice(BillingInvoiceStatus.SENT)
        val deadline = BillingPeriod.transferDeadlineOf(debitDate)
        val postponed = notice(invoice, BillingInvoiceNoticeKind.POSTPONED)
        assertEquals(deadline, BillingInvoiceDisplay.earlyTransferDeadline(invoice, listOf(postponed), deadline))
        assertNull(BillingInvoiceDisplay.earlyTransferDeadline(invoice, listOf(postponed), deadline.plusDays(1)))
        listOf(
            listOf(notice(invoice, BillingInvoiceNoticeKind.RETRY)),
            listOf(notice(invoice, BillingInvoiceNoticeKind.REFUSED)),
            listOf(notice(invoice, BillingInvoiceNoticeKind.POSTPONED, date = LocalDate.of(2026, 12, 15))),
            listOf(notice(invoice, BillingInvoiceNoticeKind.POSTPONED, sent = false)),
            emptyList(),
        ).forEach { notices ->
            assertNull(BillingInvoiceDisplay.earlyTransferDeadline(invoice, notices, beforeDebit.minusDays(5)), notices.map { it.kind }.toString())
        }
        assertNull(BillingInvoiceDisplay.earlyTransferDeadline(invoice(BillingInvoiceStatus.DEBITING), listOf(postponed), beforeDebit.minusDays(5)))
        val contested = invoice(BillingInvoiceStatus.SENT).apply { contestedAt = now }
        assertNull(BillingInvoiceDisplay.earlyTransferDeadline(contested, listOf(notice(contested, BillingInvoiceNoticeKind.POSTPONED)), beforeDebit.minusDays(5)))
    }

    @Test
    fun `NOTICE_DUE with a RETRY still to send - postponed without a date, whatever the last debit`() {
        val invoice = invoice(BillingInvoiceStatus.NOTICE_DUE)
        val retry = notice(invoice, BillingInvoiceNoticeKind.RETRY, date = null, sent = false)
        listOf(null, debit(invoice, BillingDebitStatus.FAILED), debit(invoice, BillingDebitStatus.REFUSED), debit(invoice, BillingDebitStatus.CANCELED))
            .forEach { last ->
                assertEquals(display(BillingInvoiceDisplayStatus.POSTPONED), BillingInvoiceDisplay.of(invoice, last, listOf(retry), debitDate), last?.status?.name)
            }
        assertFalse(BillingInvoiceDisplay.isToPayByTransfer(invoice))
        // An earlier RETRY, sent, then a REFUSED still to send: the pending one decides.
        val sentRetry = notice(invoice, BillingInvoiceNoticeKind.RETRY, date = LocalDate.of(2027, 1, 5))
        val refused = notice(invoice, BillingInvoiceNoticeKind.REFUSED, date = null, sent = false)
        assertEquals(display(BillingInvoiceDisplayStatus.REFUSED),
            BillingInvoiceDisplay.of(invoice, debit(invoice, BillingDebitStatus.FAILED), listOf(sentRetry, refused), debitDate))
        // A canceled RETRY does not count.
        val canceled = notice(invoice, BillingInvoiceNoticeKind.RETRY, date = null, sent = false, canceled = true)
        assertEquals(display(BillingInvoiceDisplayStatus.REFUNDED),
            BillingInvoiceDisplay.of(invoice, debit(invoice, BillingDebitStatus.REVERSED), listOf(canceled), debitDate))
    }

    @Test
    fun `SENT as a debit without notice - debit scheduled on the announced date`() {
        val invoice = invoice(BillingInvoiceStatus.SENT)
        assertEquals(display(BillingInvoiceDisplayStatus.DEBIT_SCHEDULED, debitDate), BillingInvoiceDisplay.of(invoice, null, emptyList(), beforeDebit))
    }

    @Test
    fun `SENT after a notice for the announced date - refused, refunded or postponed retry, a sent RETRY reads postponed dated`() {
        val retry = LocalDate.of(2027, 1, 27)
        val invoice = invoice(BillingInvoiceStatus.SENT, date = retry)
        mapOf(
            BillingInvoiceNoticeKind.REFUSED to BillingInvoiceDisplayStatus.REFUSED_RETRY,
            BillingInvoiceNoticeKind.REFUNDED to BillingInvoiceDisplayStatus.REFUNDED_RETRY,
            BillingInvoiceNoticeKind.POSTPONED to BillingInvoiceDisplayStatus.POSTPONED,
            BillingInvoiceNoticeKind.RETRY to BillingInvoiceDisplayStatus.POSTPONED,
        ).forEach { (kind, expected) ->
            val failed = debit(invoice, BillingDebitStatus.FAILED)
            assertEquals(display(expected, retry),
                BillingInvoiceDisplay.of(invoice, failed, listOf(notice(invoice, kind, retry)), beforeDebit), kind.name)
        }
    }

    @Test
    fun `a notice for an earlier date is ignored - the latest one for the date counts`() {
        val retry = LocalDate.of(2027, 2, 15)
        val invoice = invoice(BillingInvoiceStatus.SENT, date = retry)
        val older = notice(invoice, BillingInvoiceNoticeKind.REFUSED, LocalDate.of(2027, 1, 27))
        assertEquals(display(BillingInvoiceDisplayStatus.DEBIT_SCHEDULED, retry),
            BillingInvoiceDisplay.of(invoice, null, listOf(older), beforeDebit))
        val postponed = notice(invoice, BillingInvoiceNoticeKind.POSTPONED, retry)
        assertEquals(display(BillingInvoiceDisplayStatus.POSTPONED, retry),
            BillingInvoiceDisplay.of(invoice, null, listOf(older, postponed), beforeDebit))
    }

    @Test
    fun `a canceled or unsent notice is ignored`() {
        val invoice = invoice(BillingInvoiceStatus.SENT)
        val canceled = notice(invoice, BillingInvoiceNoticeKind.REFUSED, canceled = true)
        val unsent = notice(invoice, BillingInvoiceNoticeKind.REFUNDED, sent = false)
        assertEquals(display(BillingInvoiceDisplayStatus.DEBIT_SCHEDULED, debitDate),
            BillingInvoiceDisplay.of(invoice, null, listOf(canceled, unsent), beforeDebit))
    }

    @Test
    fun `DEBITING before the debit date - still scheduled, qualified by its notice`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        listOf(BillingDebitStatus.REQUESTED, BillingDebitStatus.SCHEDULED).forEach { status ->
            assertEquals(display(BillingInvoiceDisplayStatus.DEBIT_SCHEDULED, debitDate),
                BillingInvoiceDisplay.of(invoice, debit(invoice, status), emptyList(), debitDate.minusDays(1)), status.name)
        }
        assertEquals(display(BillingInvoiceDisplayStatus.REFUSED_RETRY, debitDate),
            BillingInvoiceDisplay.of(invoice, debit(invoice, BillingDebitStatus.SCHEDULED),
                listOf(notice(invoice, BillingInvoiceNoticeKind.REFUSED)), debitDate.minusDays(1)))
    }

    @Test
    fun `DEBITING on the debit date itself - debit sent on the debit's date`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        assertEquals(display(BillingInvoiceDisplayStatus.DEBIT_SENT, debitDate),
            BillingInvoiceDisplay.of(invoice, debit(invoice, BillingDebitStatus.SCHEDULED), emptyList(), debitDate))
    }

    @Test
    fun `DEBITING with a COLLECTED debit - debit sent, even before the date`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        assertEquals(display(BillingInvoiceDisplayStatus.DEBIT_SENT, debitDate),
            BillingInvoiceDisplay.of(invoice, debit(invoice, BillingDebitStatus.COLLECTED), emptyList(), beforeDebit))
    }

    @Test
    fun `DEBITING in a transient state - always a status, never an exception`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        listOf(BillingDebitStatus.SETTLED, BillingDebitStatus.FAILED, BillingDebitStatus.REVERSED).forEach { status ->
            assertEquals(display(BillingInvoiceDisplayStatus.DEBIT_SENT, debitDate),
                BillingInvoiceDisplay.of(invoice, debit(invoice, status), emptyList(), beforeDebit), status.name)
        }
        assertEquals(display(BillingInvoiceDisplayStatus.DEBIT_SCHEDULED, debitDate), BillingInvoiceDisplay.of(invoice, null, emptyList(), beforeDebit))
    }

    @Test
    fun `isToPayByTransfer - paid, contested or a debit invoice never is`() {
        assertTrue(BillingInvoiceDisplay.isToPayByTransfer(invoice(BillingInvoiceStatus.TRANSFER_DUE)))
        assertFalse(BillingInvoiceDisplay.isToPayByTransfer(invoice(BillingInvoiceStatus.TRANSFER_DUE).apply { contestedAt = now }))
        assertFalse(BillingInvoiceDisplay.isToPayByTransfer(invoice(BillingInvoiceStatus.PAID, BillingInvoiceSettlement.TRANSFER)))
        assertFalse(BillingInvoiceDisplay.isToPayByTransfer(invoice(BillingInvoiceStatus.SENT)))
        assertFalse(BillingInvoiceDisplay.isToPayByTransfer(invoice(BillingInvoiceStatus.SENT, settlement = null)))
        BillingInvoiceDisplay.TRANSFER_CANDIDATE_STATUSES.forEach { assertTrue(it in BillingInvoiceDisplay.VISIBLE_STATUSES) }
    }

    @Test
    fun `toPayByTransferSince - the recorded entry, the e-mail of a transfer invoice, null otherwise (B4a)`() {
        val entered = Instant.parse("2027-01-20T10:00:00Z")
        val sent = Instant.parse("2027-01-01T01:00:00Z")

        assertEquals(entered, BillingInvoiceDisplay.toPayByTransferSince(invoice(BillingInvoiceStatus.TRANSFER_DUE).apply { toPayByTransferSince = entered }))
        assertNull(BillingInvoiceDisplay.toPayByTransferSince(invoice(BillingInvoiceStatus.TRANSFER_DUE)), "entered before V124")
        assertEquals(
            entered,
            BillingInvoiceDisplay.toPayByTransferSince(
                invoice(BillingInvoiceStatus.SETTLEMENT_FAILED).apply {
                    settlementProblem = BillingInvoiceSettlementProblem.DEBIT_REVERSED
                    toPayByTransferSince = entered
                },
            ),
        )
        assertEquals(
            sent,
            BillingInvoiceDisplay.toPayByTransferSince(
                invoice(BillingInvoiceStatus.SENT, BillingInvoiceSettlement.TRANSFER).apply { sentAt = sent; toPayByTransferSince = entered },
            ),
        )
        // Not « à régler par virement »: no date, whatever is recorded.
        assertNull(BillingInvoiceDisplay.toPayByTransferSince(invoice(BillingInvoiceStatus.TRANSFER_DUE).apply { toPayByTransferSince = entered; contestedAt = now }))
        assertNull(
            BillingInvoiceDisplay.toPayByTransferSince(
                invoice(BillingInvoiceStatus.SETTLEMENT_FAILED).apply {
                    settlementProblem = BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE
                    toPayByTransferSince = entered
                },
            ),
        )
        assertNull(BillingInvoiceDisplay.toPayByTransferSince(invoice(BillingInvoiceStatus.PAID).apply { toPayByTransferSince = entered }))
    }
}
