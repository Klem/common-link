package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.junit.jupiter.api.Assertions.assertEquals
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
 * [BillingTransferWatcher] (billing sprint F6, plan D), every collaborator mocked: an invoice paid at Qonto by a transfer
 * is settled without a debit, its scheduled debit canceled when the collection stopped, an alert J21 when the debit
 * already left for the bank, nothing while a debit is being created or Qonto does not answer. The transitions are
 * proven on PostgreSQL with the demo Qonto in [org.commonlink.repository.BillingDebitPostgresTest].
 */
class BillingTransferWatcherTest {

    private val debitRepository = mockk<BillingDebitRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val store = mockk<BillingDebitStore>(relaxed = true)
    private val gateway = mockk<QontoGateway>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    private val now = Instant.parse("2027-01-13T09:00:00Z")
    private val associationId = UUID.randomUUID()
    private val account = QontoBankAccount("ba-1", "FR7616958000010000000000140", "QNTOFRP1XXX", "EUR", "active", main = true, external = false)
    private val pass = BillingQontoContext.Pass("token", account)
    private val ttc = BigDecimal("96.00")
    private val paidAt = Instant.parse("2027-01-11T23:00:00Z")

    private fun watcher() = BillingTransferWatcher(debitRepository, profileRepository, store, gateway, alerts)
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private fun invoice(status: BillingInvoiceStatus) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = ttc,
        status = status, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        issueDate = LocalDate.of(2027, 1, 1), dueDate = LocalDate.of(2027, 1, 15), sentAt = Instant.parse("2027-01-01T01:00:00Z"),
        sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        announcedSettlementDate = LocalDate.of(2027, 1, 15), issuedAt = Instant.parse("2027-01-01T00:30:00Z"),
        createdAt = Instant.parse("2027-01-01T00:00:00Z"), updatedAt = Instant.parse("2027-01-01T01:00:00Z"),
    )

    private fun debit(invoice: BillingInvoice, status: BillingDebitStatus) = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoice.id, mandateId = UUID.randomUUID(), collectionDate = LocalDate.of(2027, 1, 15),
        amount = ttc, reference = "F-2027-001", requestedAt = now, claimedAt = now, createdAt = now, updatedAt = now,
        status = status, qontoSubscriptionId = "qs-1",
    )

    private fun collection(status: String) =
        QontoDirectDebitCollection("qc-1", "qs-1", ttc, LocalDate.of(2027, 1, 15), "F-2027-001", status, null, null, null, "RUM-1")

    /** The Qonto invoice is [status] (paid on 12/01/2027 when paid); [debit] is the invoice's last debit. */
    private fun qonto(invoice: BillingInvoice, status: String, debit: BillingDebit? = null) {
        every { gateway.getInvoice("token", "qi-1") } returns QontoInvoice(
            id = "qi-1", number = "F-2027-001", status = status, totalAmount = ttc, vatAmount = BigDecimal("16.00"),
            issueDate = null, dueDate = null, paidAt = if (status == "paid") "2027-01-12" else null, attachmentId = null,
            clientId = "qc-1", paymentIban = null, paymentBic = null, performanceStart = null, performanceEnd = null,
        )
        every { debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id) } returns listOfNotNull(debit)
        every { profileRepository.findById(associationId) } returns Optional.empty()
        every { store.markPaidAtQonto(invoice.id, any(), any()) } returns true
        every { store.cancelForTransfer(any(), any(), any()) } returns true
    }

    @Test
    fun `not paid at Qonto - nothing changes, the re-read is recorded`() {
        val invoice = invoice(BillingInvoiceStatus.SENT)
        qonto(invoice, "unpaid")

        assertEquals(BillingTransferOutcome.NOT_PAID, watcher().check(invoice, pass))

        verify { store.markCheckedAtQonto(invoice.id, now) }
        verify(exactly = 0) { store.markPaidAtQonto(any(), any(), any()) }
    }

    @Test
    fun `paid by a transfer with no debit under way - PAID on Qonto's date, whatever the status still due`() {
        listOf(BillingInvoiceStatus.SENT, BillingInvoiceStatus.NOTICE_DUE, BillingInvoiceStatus.TRANSFER_DUE, BillingInvoiceStatus.SETTLEMENT_FAILED)
            .forEach { status ->
                val invoice = invoice(status)
                qonto(invoice, "paid")

                assertEquals(BillingTransferOutcome.SETTLED, watcher().check(invoice, pass), status.name)

                verify { store.markPaidAtQonto(invoice.id, paidAt, now) }
            }
        verify(exactly = 0) { gateway.cancelDirectDebitSubscription(any(), any()) }
    }

    @Test
    fun `paid while a debit is scheduled - canceled at Qonto, collection canceled - debit CANCELED, PAID`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)
        qonto(invoice, "paid", debit)
        every { gateway.cancelDirectDebitSubscription("token", "qs-1") } returns mockk()
        every { gateway.listDirectDebitCollections("token", "qs-1", 1) } returns QontoDirectDebitCollectionPage(listOf(collection("canceled")), null)

        assertEquals(BillingTransferOutcome.SETTLED, watcher().check(invoice, pass))

        verify { store.cancelForTransfer(debit.id, paidAt, now) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `cancellation refused after an answer lost - the canceled collection decides - PAID`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)
        qonto(invoice, "paid", debit)
        every { gateway.cancelDirectDebitSubscription("token", "qs-1") } throws
            QontoRequestRefusedException("POST", 422, "subscription_not_cancelable")
        every { gateway.listDirectDebitCollections("token", "qs-1", 1) } returns QontoDirectDebitCollectionPage(listOf(collection("canceled")), null)

        assertEquals(BillingTransferOutcome.SETTLED, watcher().check(invoice, pass))

        verify { store.cancelForTransfer(debit.id, paidAt, now) }
    }

    @Test
    fun `canceled too late - the collection already left for the bank - alert J21 with the debit date, debit kept`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)
        qonto(invoice, "paid", debit)
        every { gateway.cancelDirectDebitSubscription("token", "qs-1") } returns mockk()
        every { gateway.listDirectDebitCollections("token", "qs-1", 1) } returns QontoDirectDebitCollectionPage(listOf(collection("pending")), null)

        assertEquals(BillingTransferOutcome.OVERLAP, watcher().check(invoice, pass))

        verify(exactly = 0) { store.cancelForTransfer(any(), any(), any()) }
        verify {
            alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_TRANSFER_OVERLAP, match { it.contains("prélèvement du 15/01/2027") }, any())
        }
    }

    @Test
    fun `paid while the debit is collected - alert J21, no cancellation attempted`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        qonto(invoice, "paid", debit(invoice, BillingDebitStatus.COLLECTED))

        assertEquals(BillingTransferOutcome.OVERLAP, watcher().check(invoice, pass))

        verify(exactly = 0) { gateway.cancelDirectDebitSubscription(any(), any()) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_TRANSFER_OVERLAP, any(), any()) }
    }

    @Test
    fun `paid while the debit is being created - nothing this pass`() {
        val invoice = invoice(BillingInvoiceStatus.DEBITING)
        qonto(invoice, "paid", debit(invoice, BillingDebitStatus.REQUESTED))

        assertEquals(BillingTransferOutcome.WAITING, watcher().check(invoice, pass))

        verify(exactly = 0) { gateway.cancelDirectDebitSubscription(any(), any()) }
        verify(exactly = 0) { store.markPaidAtQonto(any(), any(), any()) }
    }

    @Test
    fun `Qonto does not answer - nothing recorded, re-read at the next pass`() {
        val invoice = invoice(BillingInvoiceStatus.SENT)
        every { gateway.getInvoice("token", "qi-1") } throws QontoUnavailableException("GET", 503)

        assertEquals(BillingTransferOutcome.WAITING, watcher().check(invoice, pass))

        verify(exactly = 0) { store.markCheckedAtQonto(any(), any()) }
    }
}
