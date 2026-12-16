package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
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
 * [BillingDebitFollower] (billing sprints F5 and F6), store and Qonto mocked: one alert per change of the re-read
 * collection, whose kind and next step follow what the store did with the invoice (new presentation, postponement,
 * transfer with article 31, revocation, by hand), the subject carrying the debit date; a reversal after a marking at
 * Qonto marks the invoice unpaid there at once; the invoice marked paid at once when settled; the markings retried or
 * alerted. The transitions themselves are proven on PostgreSQL ([org.commonlink.repository.BillingDebitPostgresTest]).
 */
class BillingDebitFollowerTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val store = mockk<BillingDebitStore>()
    private val gateway = mockk<QontoGateway>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    private val now = Instant.parse("2027-01-15T10:00:00Z")
    private val associationId = UUID.randomUUID()

    private fun invoice(status: BillingInvoiceStatus, marked: Boolean = false) = BillingInvoice(
        id = INVOICE_ID, associationId = associationId, periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = status, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        paidAt = if (status == BillingInvoiceStatus.PAID) Instant.parse("2027-01-22T09:00:00Z") else null,
        qontoMarkedPaidAt = if (marked) now else null, createdAt = now, updatedAt = now,
    )

    private val debit = BillingDebit(
        id = UUID.randomUUID(), invoiceId = INVOICE_ID, mandateId = UUID.randomUUID(), collectionDate = LocalDate.of(2027, 1, 15),
        amount = BigDecimal("96.00"), reference = "F-2027-001", status = BillingDebitStatus.SCHEDULED,
        qontoSubscriptionId = "sub-1", requestedAt = now, createdAt = now, updatedAt = now,
    )

    private fun follower() = BillingDebitFollower(invoiceRepository, profileRepository, store, gateway, alerts)
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private fun collection(status: String, group: String? = null, code: String? = null) = QontoDirectDebitCollection(
        "col-1", "sub-1", BigDecimal("96.00"), LocalDate.of(2027, 1, 15), "F-2027-001", status, null, code, group, "RUM-1",
    )

    /** The re-read gives [status]; the store answers [applied]; the invoice then reads [after]. */
    private fun reread(status: String, applied: BillingDebitApplied, after: BillingInvoice, group: String? = null, code: String? = null) {
        every { gateway.listDirectDebitCollections("token", "sub-1", 1) } returns
            QontoDirectDebitCollectionPage(listOf(collection(status, group, code)), null)
        every { store.applyCollection(debit.id, any(), now) } returns applied
        every { invoiceRepository.findById(INVOICE_ID) } returns Optional.of(after)
        every { profileRepository.findById(associationId) } returns Optional.empty()
    }

    private fun failed(
        change: BillingDebitChange,
        failure: BillingDebitFailure,
        status: BillingInvoiceStatus?,
        presentation: Int? = null,
        reason: BillingInvoiceTransferReason? = null,
        marked: Boolean = false,
    ) = BillingDebitApplied(change, marked, failure, status, presentation, reason)

    @Test
    fun `nothing moved - no alert, nothing marked`() {
        reread("pending", BillingDebitApplied.NONE, invoice(BillingInvoiceStatus.DEBITING))

        assertEquals(BillingDebitChange.NONE, follower().follow(debit, "token"))

        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
        verify(exactly = 0) { gateway.markInvoiceAsPaid(any(), any(), any()) }
    }

    @Test
    fun `settled - the invoice is marked paid at Qonto on the Paris day of its payment`() {
        reread("completed", BillingDebitApplied(BillingDebitChange.SETTLED), invoice(BillingInvoiceStatus.PAID))
        every { gateway.markInvoiceAsPaid("token", "qi-1", LocalDate.of(2027, 1, 22)) } returns mockk(relaxed = true)
        every { store.markQontoPaid(INVOICE_ID, now) } returns true

        assertEquals(BillingDebitChange.SETTLED, follower().follow(debit, "token"))

        verify(exactly = 1) { store.markQontoPaid(INVOICE_ID, now) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `refused for insufficient funds - FAILED alert dated, new presentation announced`() {
        reread(
            "rejected", failed(BillingDebitChange.FAILED, BillingDebitFailure.REFUSED, BillingInvoiceStatus.NOTICE_DUE, 2),
            invoice(BillingInvoiceStatus.NOTICE_DUE), group = "insufficient_funds", code = "AM04",
        )
        val subject = slot<String>()
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, capture(subject), capture(detail)) }
        assertTrue(subject.captured.contains("rejet du 15/01/2027"))
        assertTrue(detail.captured.contains("nouvelle présentation"))
        assertTrue(detail.captured.contains("insufficient_funds") && detail.captured.contains("AM04"))
    }

    @Test
    fun `second refusal - postponement to the 15th announced`() {
        reread(
            "rejected", failed(BillingDebitChange.FAILED, BillingDebitFailure.REFUSED, BillingInvoiceStatus.NOTICE_DUE, 3),
            invoice(BillingInvoiceStatus.NOTICE_DUE),
        )
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, any(), capture(detail)) }
        assertTrue(detail.captured.contains("report au prélèvement du 15"))
    }

    @Test
    fun `postponement refused - article 31 alert, transfer e-mail sent, formal notice by hand`() {
        reread(
            "rejected",
            failed(BillingDebitChange.FAILED, BillingDebitFailure.REFUSED, BillingInvoiceStatus.TRANSFER_DUE, 3, BillingInvoiceTransferReason.POSTPONEMENT_FAILED),
            invoice(BillingInvoiceStatus.TRANSFER_DUE),
        )
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_TRANSFER_DUE, any(), capture(detail)) }
        assertTrue(detail.captured.contains("article 31") && detail.captured.contains("préavis à la main"))
    }

    @Test
    fun `rejected for a revoked mandate - never presented again, the alert asks to cancel the mandate`() {
        reread(
            "rejected",
            failed(BillingDebitChange.FAILED, BillingDebitFailure.REVOCATION, BillingInvoiceStatus.TRANSFER_DUE, 1, BillingInvoiceTransferReason.MANDATE_REVOKED),
            invoice(BillingInvoiceStatus.TRANSFER_DUE), group = "no_mandate", code = "MD01",
        )
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, any(), capture(detail)) }
        assertTrue(detail.captured.contains("jamais présenté de nouveau") && detail.captured.contains("CommonLink l'annule chez Qonto au passage suivant"))
    }

    @Test
    fun `rejected for a reason on our side - presented again, not counted as a refusal, no transfer asked`() {
        reread(
            "rejected", failed(BillingDebitChange.FAILED, BillingDebitFailure.OUR_SIDE, BillingInvoiceStatus.NOTICE_DUE, 1),
            invoice(BillingInvoiceStatus.NOTICE_DUE), group = "configuration_error",
        )
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, any(), capture(detail)) }
        assertTrue(detail.captured.contains("ne compte pas comme un refus"))
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))
        assertFalse(detail.captured.contains("demander un virement"))
    }

    @Test
    fun `declined by Qonto on the 3rd presentation - presented again, never the postponement to the 15th`() {
        reread(
            "declined", failed(BillingDebitChange.FAILED, BillingDebitFailure.QONTO_DECLINED, BillingInvoiceStatus.NOTICE_DUE, 3),
            invoice(BillingInvoiceStatus.NOTICE_DUE),
        )
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, any(), capture(detail)) }
        assertTrue(detail.captured.contains("refusé ou annulé par Qonto"))
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))
        assertFalse(detail.captured.contains("report au prélèvement du 15"))
        assertFalse(detail.captured.contains("demander un virement"))
    }

    @Test
    fun `refunded after being marked paid at Qonto - marked unpaid there at once, REVERSED alert says so`() {
        reread(
            "refunded", failed(BillingDebitChange.REVERSED, BillingDebitFailure.REFUNDED, BillingInvoiceStatus.NOTICE_DUE, 2, marked = true),
            invoice(BillingInvoiceStatus.NOTICE_DUE, marked = true),
        )
        every { gateway.unmarkInvoiceAsPaid("token", "qi-1") } returns mockk(relaxed = true)
        every { store.clearQontoPaid(INVOICE_ID, now) } returns true
        val subject = slot<String>()
        val detail = slot<String>()

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_REVERSED, capture(subject), capture(detail)) }
        assertTrue(subject.captured.contains("retour du 15/01/2027"))
        assertTrue(detail.captured.contains("facture repassée « non payée » dans Qonto"))
        verify(exactly = 1) { store.clearQontoPaid(INVOICE_ID, now) }
    }

    @Test
    fun `refunded, marked paid, unmark refused by Qonto - alert asks to do it by hand`() {
        reread(
            "refunded", failed(BillingDebitChange.REVERSED, BillingDebitFailure.REFUNDED, BillingInvoiceStatus.NOTICE_DUE, 2, marked = true),
            invoice(BillingInvoiceStatus.NOTICE_DUE, marked = true),
        )
        every { gateway.unmarkInvoiceAsPaid("token", "qi-1") } throws QontoRequestRefusedException("POST", 422, "invalid")
        every { gateway.getInvoice("token", "qi-1") } returns mockk { every { status } returns "paid" }

        follower().follow(debit, "token")

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, any(), any()) }
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_REVERSED, any(), match { it.contains("repasser la facture « non payée » dans Qonto") }) }
        verify(exactly = 0) { store.clearQontoPaid(any(), any()) }
    }

    @Test
    fun `unmark refused but Qonto already shows the invoice unpaid - recorded`() {
        every { gateway.unmarkInvoiceAsPaid("token", "qi-1") } throws QontoRequestRefusedException("POST", 422, "invalid")
        every { gateway.getInvoice("token", "qi-1") } returns mockk { every { status } returns "unpaid" }
        every { store.clearQontoPaid(INVOICE_ID, now) } returns true

        assertTrue(follower().unmarkPaid(invoice(BillingInvoiceStatus.NOTICE_DUE, marked = true), "token"))

        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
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
        val paid = invoice(BillingInvoiceStatus.PAID)
        every { profileRepository.findById(associationId) } returns Optional.empty()
        every { gateway.markInvoiceAsPaid("token", "qi-1", any()) } throws QontoUnavailableException("POST")
        assertFalse(follower().markPaid(paid, "token"))
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }

        every { gateway.markInvoiceAsPaid("token", "qi-1", any()) } throws QontoRequestRefusedException("POST", 422, "invalid")
        every { gateway.getInvoice("token", "qi-1") } returns mockk { every { status } returns "unpaid" }
        assertFalse(follower().markPaid(paid, "token"))
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, any(), any()) }
        verify(exactly = 0) { store.markQontoPaid(any(), any()) }
    }

    @Test
    fun `marking paid refused, Qonto shows it paid on the day sent (our own answer lost) - recorded, no alert`() {
        val paid = invoice(BillingInvoiceStatus.PAID)
        val day = BillingPeriod.dayOf(paid.paidAt!!)
        every { gateway.markInvoiceAsPaid("token", "qi-1", any()) } throws QontoRequestRefusedException("POST", 422, "invalid")
        every { gateway.getInvoice("token", "qi-1") } returns mockk {
            every { status } returns "paid"
            every { paidAt } returns day.toString()
        }
        every { store.markQontoPaid(INVOICE_ID, now) } returns true

        assertTrue(follower().markPaid(paid, "token"))

        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `marking paid refused, Qonto shows it paid on another day (a transfer as well) - recorded, overlap alerted once`() {
        val paid = invoice(BillingInvoiceStatus.PAID)
        val day = BillingPeriod.dayOf(paid.paidAt!!)
        every { profileRepository.findById(associationId) } returns Optional.empty()
        every { gateway.markInvoiceAsPaid("token", "qi-1", any()) } throws QontoRequestRefusedException("POST", 422, "invalid")
        every { gateway.getInvoice("token", "qi-1") } returns mockk {
            every { status } returns "paid"
            every { paidAt } returns day.minusDays(2).toString()
        }
        every { store.markQontoPaid(INVOICE_ID, now) } returns true

        assertTrue(follower().markPaid(paid, "token"))

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_TRANSFER_OVERLAP, any(), any()) }
        verify { store.markQontoPaid(INVOICE_ID, now) }
    }

    private companion object {
        val INVOICE_ID: UUID = UUID.randomUUID()
    }
}
