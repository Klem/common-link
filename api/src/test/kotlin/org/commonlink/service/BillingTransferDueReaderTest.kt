package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.BillingSuspensionNotice
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.BillingSuspensionNoticeRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * [BillingTransferDueReader] (rule C of Julian's answers of 17/12/2026): what keeps a suspension for non-payment in
 * force, for every status a taken-up invoice may reach, proved up to the automatic lifting
 * ([BillingSuspensionStore.liftAutomatically] on the real reader); the condition to suspend unchanged; the debit date of
 * the banner. The repository mock answers like its query: the statuses asked for, not contested.
 */
class BillingTransferDueReaderTest {

    private val now = Instant.parse("2027-02-01T09:00:00Z")
    private val associationId = UUID.randomUUID()
    private val feb15 = LocalDate.of(2027, 2, 15)
    private var rows = emptyList<BillingInvoice>()
    private val invoiceRepository = mockk<BillingInvoiceRepository> {
        every { findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(associationId, any()) } answers {
            rows.filter { it.contestedAt == null && it.status in secondArg<Collection<BillingInvoiceStatus>>() }
        }
    }
    private val reader = BillingTransferDueReader(invoiceRepository)

    /** An invoice taken up on a new mandate (unless [takenUp] is false), in [status]. */
    private fun invoice(
        status: BillingInvoiceStatus,
        problem: BillingInvoiceSettlementProblem? = null,
        takenUp: Boolean = true,
        contested: Boolean = false,
        settlement: BillingInvoiceSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        date: LocalDate? = feb15,
    ) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = status, qontoInvoiceNumber = "F-2027-001", announcedSettlement = settlement, announcedSettlementDate = date,
        settlementProblem = problem, announcedMandateId = if (takenUp) UUID.randomUUID() else null,
        contestedAt = if (contested) now else null, contestedBy = if (contested) UUID.randomUUID() else null,
        createdAt = now, updatedAt = now,
    )

    /** Whether the debit pass lifts a suspension in force while the association has [invoices]. */
    private fun lifts(vararg invoices: BillingInvoice): Boolean {
        rows = invoices.toList()
        val suspension = BillingSuspension(
            associationId = associationId, suspendedAt = now, suspendedBy = UUID.randomUUID(), reason = "Impayé",
            formalNoticeSentOn = LocalDate.of(2027, 1, 10),
        )
        val suspensions = mockk<BillingSuspensionRepository> { every { findInForceForUpdate(associationId) } returns suspension }
        val notices = mockk<BillingSuspensionNoticeRepository> { every { save(any<BillingSuspensionNotice>()) } answers { firstArg() } }
        val store = BillingSuspensionStore(suspensions, notices, mockk(), reader, mockk(relaxed = true))
        val lifted = store.liftAutomatically(associationId, now)
        assertEquals(lifted != null, suspension.liftedAt != null)
        return lifted != null
    }

    @Test
    fun `an invoice taken up on a new mandate keeps the suspension in every status until it is paid`() {
        listOf(
            invoice(BillingInvoiceStatus.NOTICE_DUE),
            invoice(BillingInvoiceStatus.SENT),
            invoice(BillingInvoiceStatus.DEBITING),
            invoice(BillingInvoiceStatus.TRANSFER_DUE),
            invoice(BillingInvoiceStatus.SETTLEMENT_FAILED, BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE),
            invoice(BillingInvoiceStatus.SETTLEMENT_FAILED, BillingInvoiceSettlementProblem.MANDATE_REPLACED),
            invoice(BillingInvoiceStatus.SETTLEMENT_FAILED, BillingInvoiceSettlementProblem.DEBIT_REVERSED),
        ).forEach { assertFalse(lifts(it), "${it.status} ${it.settlementProblem}") }

        assertTrue(lifts(invoice(BillingInvoiceStatus.PAID)))
    }

    @Test
    fun `a taken-up invoice contested, or that Qonto no longer holds as payable, does not count - another one still due does`() {
        val contested = invoice(BillingInvoiceStatus.SENT, contested = true)
        val notPayable = invoice(BillingInvoiceStatus.SETTLEMENT_FAILED, BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE)
        assertTrue(lifts(contested, notPayable))
        assertTrue(lifts())
        assertFalse(lifts(contested, notPayable, invoice(BillingInvoiceStatus.DEBITING)))
    }

    @Test
    fun `a taken-up invoice that fails again keeps the suspension through its new cycle`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        assertFalse(lifts(invoice))
        listOf(
            BillingInvoiceStatus.NOTICE_DUE, BillingInvoiceStatus.SENT, BillingInvoiceStatus.DEBITING, BillingInvoiceStatus.TRANSFER_DUE,
        ).forEach {
            invoice.status = it
            assertFalse(lifts(invoice), it.name)
        }
        invoice.status = BillingInvoiceStatus.PAID
        assertTrue(lifts(invoice))
    }

    @Test
    fun `invoices never taken up - only those to pay by transfer keep it, the normal debit cycle does not`() {
        assertFalse(lifts(invoice(BillingInvoiceStatus.TRANSFER_DUE, takenUp = false)))
        assertFalse(lifts(invoice(BillingInvoiceStatus.SENT, takenUp = false, settlement = BillingInvoiceSettlement.TRANSFER)))
        listOf(BillingInvoiceStatus.SENT, BillingInvoiceStatus.DEBITING, BillingInvoiceStatus.NOTICE_DUE).forEach {
            assertTrue(lifts(invoice(it, takenUp = false)), it.name)
        }
    }

    @Test
    fun `the condition to suspend is unchanged - an invoice taken up and waiting for its debit is not to pay by transfer`() {
        rows = listOf(invoice(BillingInvoiceStatus.NOTICE_DUE), invoice(BillingInvoiceStatus.SENT), invoice(BillingInvoiceStatus.DEBITING))
        assertFalse(reader.hasInvoiceToPayByTransfer(associationId))
        assertEquals(emptyList<BillingInvoice>(), reader.invoicesToPayByTransfer(associationId))
        assertEquals(3, reader.invoicesDue(associationId).size)

        val transfer = invoice(BillingInvoiceStatus.TRANSFER_DUE, takenUp = false)
        rows = rows + transfer
        assertEquals(listOf(transfer.id), reader.invoicesToPayByTransfer(associationId).map { it.id })
        assertEquals(4, reader.invoicesDue(associationId).size)
    }

    @Test
    fun `debit date - the single one announced, null before the e-mail, when the dates differ or without such an invoice`() {
        fun debitOn(vararg invoices: BillingInvoice): LocalDate? {
            rows = invoices.toList()
            return reader.dueInvoicesDebitOn(associationId)
        }
        val sent = invoice(BillingInvoiceStatus.SENT)
        assertEquals(feb15, debitOn(sent))
        assertEquals(feb15, debitOn(sent, invoice(BillingInvoiceStatus.DEBITING)))
        // Beside an invoice to pay by transfer, the date of the others is still given (the screen then shows the transfer).
        assertEquals(feb15, debitOn(sent, invoice(BillingInvoiceStatus.TRANSFER_DUE)))

        // NOTICE_DUE: the date stored is the one of the earlier presentation, never announced on the new mandate.
        val waiting = invoice(BillingInvoiceStatus.NOTICE_DUE, date = LocalDate.of(2027, 1, 15))
        assertNotNull(waiting.announcedSettlementDate)
        assertNull(debitOn(waiting))
        assertNull(debitOn(sent, waiting))
        assertNull(debitOn(sent, invoice(BillingInvoiceStatus.SENT, date = LocalDate.of(2027, 3, 15))))
        assertNull(debitOn())
        // An ordinary debit, paid, contested or to pay by transfer: none of them is « prélevée » after a new mandate.
        assertNull(debitOn(invoice(BillingInvoiceStatus.SENT, takenUp = false)))
        assertNull(debitOn(invoice(BillingInvoiceStatus.PAID)))
        assertNull(debitOn(invoice(BillingInvoiceStatus.SENT, contested = true)))
        assertNull(debitOn(invoice(BillingInvoiceStatus.TRANSFER_DUE)))
    }
}
