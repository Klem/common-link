package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [BillingContestService] (billing sprint F6, plan F), every collaborator mocked: the list (404, last debit of each
 * invoice), the alert when a contestation is lifted too late, and the pass step canceling the scheduled debit of a
 * contested invoice (canceled, answer lost, already sent, nothing to cancel). The store's transitions are proven on
 * PostgreSQL in [org.commonlink.repository.BillingDebitPostgresTest].
 */
class BillingContestServiceTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val debitRepository = mockk<BillingDebitRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val contestStore = mockk<BillingContestStore>()
    private val debitStore = mockk<BillingDebitStore>(relaxed = true)
    private val gateway = mockk<QontoGateway>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    /** Monday 11/01/2027, 10:00 in Paris. */
    private val now = Instant.parse("2027-01-11T09:00:00Z")
    private val associationId = UUID.randomUUID()
    private val curatorId = UUID.randomUUID()
    private val pass = BillingQontoContext.Pass(
        "token", QontoBankAccount("ba-1", "FR7616958000010000000000140", "QNTOFRP1XXX", "EUR", "active", main = true, external = false),
    )

    private fun service() = BillingContestService(invoiceRepository, debitRepository, profileRepository, contestStore, debitStore, gateway, alerts)
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private fun invoice(status: BillingInvoiceStatus = BillingInvoiceStatus.DEBITING, month: YearMonth = YearMonth.of(2026, 12)) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = month,
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = status, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        issueDate = LocalDate.of(2027, 1, 1), dueDate = LocalDate.of(2027, 1, 15), sentAt = Instant.parse("2027-01-01T01:00:00Z"),
        sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        announcedSettlementDate = LocalDate.of(2027, 1, 15), issuedAt = Instant.parse("2027-01-01T00:30:00Z"),
        createdAt = Instant.parse("2027-01-01T00:00:00Z"), updatedAt = Instant.parse("2027-01-01T01:00:00Z"),
        contestedAt = now,
    )

    private fun debit(invoice: BillingInvoice, status: BillingDebitStatus, date: LocalDate = LocalDate.of(2027, 1, 15)) = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoice.id, mandateId = UUID.randomUUID(), collectionDate = date,
        amount = BigDecimal("96.00"), reference = "F-2027-001", requestedAt = now, claimedAt = now, createdAt = now, updatedAt = now,
        status = status, qontoSubscriptionId = "qs-1",
    )

    private fun collections(status: String?) = QontoDirectDebitCollectionPage(
        listOfNotNull(status?.let { QontoDirectDebitCollection("qc-1", "qs-1", BigDecimal("96.00"), LocalDate.of(2027, 1, 15), "F-2027-001", it, null, null, null, "RUM-1") }),
        null,
    )

    private fun lastDebit(invoice: BillingInvoice, debit: BillingDebit?) {
        every { debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id) } returns listOfNotNull(debit)
        every { profileRepository.findById(associationId) } returns Optional.empty()
    }

    @Test
    fun `list - 404 for an unknown association, each invoice with its last debit`() {
        every { profileRepository.existsById(associationId) } returns false
        assertThrows<NotFoundException> { service().list(associationId) }

        every { profileRepository.existsById(associationId) } returns true
        val december = invoice()
        val november = invoice(BillingInvoiceStatus.PAID, YearMonth.of(2026, 11))
        every { invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(associationId) } returns listOf(december, november)
        val first = debit(december, BillingDebitStatus.FAILED, LocalDate.of(2027, 1, 15))
        val second = debit(december, BillingDebitStatus.SCHEDULED, LocalDate.of(2027, 1, 21))
        every { debitRepository.findByInvoiceIdInOrderByCreatedAtAsc(listOf(december.id, november.id)) } returns listOf(first, second)

        val list = service().list(associationId)

        assertEquals(listOf("2026-12", "2026-11"), list.map { it.periodMonth })
        assertEquals(BillingDebitStatus.SCHEDULED, list[0].lastDebitStatus)
        assertEquals(LocalDate.of(2027, 1, 21), list[0].lastDebitCollectionDate)
        assertEquals(null, list[1].lastDebitStatus)
    }

    @Test
    fun `lift too late - alert with the debit date and the new presentation, lift in time - no alert`() {
        val invoice = invoice(BillingInvoiceStatus.NOTICE_DUE)
        lastDebit(invoice, null)
        every { contestStore.lift(associationId, invoice.id, LocalDate.of(2027, 1, 11), now) } returns BillingContestLifted(invoice, tooLate = true)

        service().lift(associationId, invoice.id, curatorId)

        val detail = slot<String>()
        verify {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED,
                match { it.contains("contestation levée trop tard") && it.contains("15/01/2027") },
                capture(detail),
            )
        }
        assertTrue(detail.captured.contains("15/01/2027"))
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))
        assertFalse(detail.captured.contains("virement ou"))

        every { contestStore.lift(associationId, invoice.id, any(), any()) } returns BillingContestLifted(invoice, tooLate = false)
        service().lift(associationId, invoice.id, curatorId)
        verify(exactly = 1) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `contested with a scheduled debit - canceled at Qonto, collection canceled - debit CANCELED, SENT again`() {
        val invoice = invoice()
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)
        lastDebit(invoice, debit)
        every { gateway.cancelDirectDebitSubscription("token", "qs-1") } returns mockk()
        every { gateway.listDirectDebitCollections("token", "qs-1", 1) } returns collections("canceled")
        every { debitStore.cancelForContest(debit.id, now) } returns true

        assertTrue(service().cancelContested(invoice, pass))

        verify { debitStore.cancelForContest(debit.id, now) }
    }

    @Test
    fun `cancellation refused after an answer lost - the canceled collection decides`() {
        val invoice = invoice()
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)
        lastDebit(invoice, debit)
        every { gateway.cancelDirectDebitSubscription("token", "qs-1") } throws QontoRequestRefusedException("POST", 422, "subscription_not_cancelable")
        every { gateway.listDirectDebitCollections("token", "qs-1", 1) } returns collections("canceled")
        every { debitStore.cancelForContest(debit.id, now) } returns true

        assertTrue(service().cancelContested(invoice, pass))
    }

    @Test
    fun `collection already left for the bank - alerted, debit kept`() {
        val invoice = invoice()
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)
        lastDebit(invoice, debit)
        every { gateway.cancelDirectDebitSubscription("token", "qs-1") } returns mockk()
        every { gateway.listDirectDebitCollections("token", "qs-1", 1) } returns collections("pending")

        assertFalse(service().cancelContested(invoice, pass))

        verify(exactly = 0) { debitStore.cancelForContest(any(), any()) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, match { it.contains("15/01/2027") }, any()) }
    }

    @Test
    fun `collected or being created - nothing to cancel, Qonto not called`() {
        listOf(BillingDebitStatus.COLLECTED, BillingDebitStatus.REQUESTED).forEach { status ->
            val invoice = invoice()
            lastDebit(invoice, debit(invoice, status))

            assertFalse(service().cancelContested(invoice, pass))
        }
        verify(exactly = 0) { gateway.cancelDirectDebitSubscription(any(), any()) }
    }
}
