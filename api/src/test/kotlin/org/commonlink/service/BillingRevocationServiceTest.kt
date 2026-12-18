package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import io.mockk.slot
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.junit.jupiter.api.Assertions.assertEquals
import java.time.YearMonth
import java.util.Optional
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * [BillingRevocationService] (billing sprint F6 bis, plan D), every collaborator mocked: the steps' order, the
 * `DEBITING` invoices resolved at Qonto (scheduled debit canceled, already sent, being created, Qonto silent, another
 * mandate), and the revocation recorded only once nothing is left to resolve. The SQL, the locks and the transitions
 * on a real database are in [org.commonlink.repository.BillingDebitPostgresTest].
 */
class BillingRevocationServiceTest {

    private val debitRepository = mockk<BillingDebitRepository>()
    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val store = mockk<BillingRevocationStore>()
    private val debitStore = mockk<BillingDebitStore>()
    private val mandateService = mockk<DirectDebitMandateService>()
    private val gateway = mockk<QontoGateway>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    private val now = Instant.parse("2027-01-11T09:00:00Z")
    private val associationId = UUID.randomUUID()
    private val account = QontoBankAccount("ba-1", "FR7616958000010000000000140", "QNTOFRP1XXX", "EUR", "active", main = true, external = false)
    private val pass = BillingQontoContext.Pass("token", account)
    private val invoiceId = UUID.randomUUID()

    private fun service() = BillingRevocationService(
        debitRepository, invoiceRepository, profileRepository, store, debitStore, mandateService, gateway, alerts,
    )
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private val mandate = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.CANCELED, qontoMandateId = "qm-1",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = now, requestedBy = UUID.randomUUID(),
        requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président", authorised = true, requestedAt = now,
        requestedIp = "127.0.0.1", endReason = DirectDebitMandateEndReason.CANCELED_OUTSIDE, createdAt = now, updatedAt = now,
    )

    private fun debit(
        status: BillingDebitStatus,
        mandateId: UUID = mandate.id!!,
        qontoStatus: String? = null,
        code: String? = null,
        invoice: UUID = invoiceId,
    ) = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoice, mandateId = mandateId, collectionDate = LocalDate.of(2027, 1, 15),
        amount = BigDecimal("96.00"), reference = "F-2027-001", status = status, qontoSubscriptionId = "sub-1",
        qontoStatus = qontoStatus, statusReasonCode = code, requestedAt = now, createdAt = now, updatedAt = now,
    )

    private fun invoice() = BillingInvoice(
        id = invoiceId, associationId = associationId, periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = BillingInvoiceStatus.TRANSFER_DUE, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        createdAt = now, updatedAt = now,
    )

    private fun collection(status: String) = QontoDirectDebitCollectionPage(
        listOf(QontoDirectDebitCollection("col-1", "sub-1", null, null, null, status, null, null, null, null)), null,
    )

    /** The revocation moved what it could and left [debit]'s invoice `DEBITING`. */
    private fun debiting(debit: BillingDebit) {
        every { store.moveDue(mandate.id!!, now) } returns listOf(invoiceId)
        every { debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoiceId) } returns listOf(debit)
        every { store.finish(mandate.id!!, null, now) } returns true
    }

    @Test
    fun `already applied by another instance - nothing else done`() {
        every { store.moveDue(mandate.id!!, now) } returns null

        assertFalse(service().apply(mandate, pass))

        verify(exactly = 0) { store.finish(any(), any(), any()) }
    }

    @Test
    fun `nothing debiting - recorded as applied`() {
        every { store.moveDue(mandate.id!!, now) } returns emptyList()
        every { store.finish(mandate.id!!, null, now) } returns true

        assertTrue(service().apply(mandate, pass))
    }

    @Test
    fun `scheduled debit - canceled at Qonto, collection canceled - debit canceled for the revocation, applied`() {
        val debit = debit(BillingDebitStatus.SCHEDULED)
        debiting(debit)
        every { gateway.cancelDirectDebitSubscription("token", "sub-1") } returns mockk()
        every { gateway.listDirectDebitCollections("token", "sub-1", 1) } returns collection("canceled")
        every { debitStore.cancelForRevocation(debit.id, now) } returns true

        assertTrue(service().apply(mandate, pass))

        verify { debitStore.cancelForRevocation(debit.id, now) }
    }

    @Test
    fun `scheduled debit - cancellation refused, collection already sent to the bank - left to its outcome, applied`() {
        val debit = debit(BillingDebitStatus.SCHEDULED)
        debiting(debit)
        every { gateway.cancelDirectDebitSubscription("token", "sub-1") } throws QontoRequestRefusedException("POST", 422, "subscription_not_cancelable")
        every { gateway.listDirectDebitCollections("token", "sub-1", 1) } returns collection("on_hold")

        assertTrue(service().apply(mandate, pass))

        verify(exactly = 0) { debitStore.cancelForRevocation(any(), any()) }
        verify { store.finish(mandate.id!!, null, now) }
    }

    @Test
    fun `scheduled debit - Qonto does not answer - retried at the next pass, not applied`() {
        val debit = debit(BillingDebitStatus.SCHEDULED)
        debiting(debit)
        every { gateway.cancelDirectDebitSubscription("token", "sub-1") } throws QontoUnavailableException("POST", 503)

        assertFalse(service().apply(mandate, pass))

        verify(exactly = 0) { store.finish(any(), any(), any()) }
    }

    @Test
    fun `debit being created - retried at the next pass, not applied`() {
        debiting(debit(BillingDebitStatus.REQUESTED))

        assertFalse(service().apply(mandate, pass))

        verify(exactly = 0) { gateway.cancelDirectDebitSubscription(any(), any()) }
        verify(exactly = 0) { store.finish(any(), any(), any()) }
    }

    @Test
    fun `revoked by the bank - the last debit rejected MD01 or AC06 per approved mandate, other refusals ignored`() {
        val otherMandate = UUID.randomUUID()
        val first = debit(BillingDebitStatus.FAILED, qontoStatus = "rejected", code = "MD01")
        val last = debit(BillingDebitStatus.REVERSED, qontoStatus = "returned", code = "AC06")
        val insufficient = debit(BillingDebitStatus.FAILED, mandateId = otherMandate, qontoStatus = "rejected", code = "AM04")
        every { debitRepository.findRejectedUnderApprovedMandates() } returns listOf(first, insufficient, last)

        assertEquals(listOf(last.id), service().findRevokedByBank().map { it.id })
    }

    @Test
    fun `revoked by the bank - canceled at Qonto as REVOKED_BY_BANK`() {
        val rejected = debit(BillingDebitStatus.FAILED, qontoStatus = "rejected", code = "MD01")
        every { mandateService.cancel(mandate.id!!, DirectDebitMandateEndReason.REVOKED_BY_BANK) } returns
            DirectDebitMandateTransition(mandate.id!!, DirectDebitMandateStatus.APPROVED, DirectDebitMandateStatus.CANCELED)

        assertTrue(service().cancelRevokedByBank(rejected))

        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `revoked by the bank - Qonto refuses - alerted to finances, retried at the next pass`() {
        val rejected = debit(BillingDebitStatus.FAILED, qontoStatus = "rejected", code = "MD01")
        every { mandateService.cancel(mandate.id!!, DirectDebitMandateEndReason.REVOKED_BY_BANK) } throws
            DirectDebitMandateNotCancelableException("mandate_not_cancelable")
        every { invoiceRepository.findById(invoiceId) } returns Optional.of(invoice())
        every { profileRepository.findById(associationId) } returns Optional.empty()
        val subject = slot<String>()

        assertFalse(service().cancelRevokedByBank(rejected))

        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, capture(subject), any()) }
        assertTrue(subject.captured.contains("révoqué par la banque"))
    }

    @Test
    fun `applied after a revocation by the bank - e-mail 7 cites the invoice of the last debit rejected for it`() {
        val byBank = DirectDebitMandate(
            id = mandate.id, associationId = associationId, status = DirectDebitMandateStatus.CANCELED, qontoMandateId = "qm-1",
            qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = now, requestedBy = UUID.randomUUID(),
            requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président", authorised = true, requestedAt = now,
            requestedIp = "127.0.0.1", endReason = DirectDebitMandateEndReason.REVOKED_BY_BANK, createdAt = now, updatedAt = now,
        )
        val rejectedInvoice = UUID.randomUUID()
        every { store.moveDue(mandate.id!!, now) } returns emptyList()
        every { debitRepository.findByMandateIdOrderByCreatedAtAsc(mandate.id!!) } returns listOf(
            debit(BillingDebitStatus.FAILED, qontoStatus = "rejected", code = "MD01", invoice = rejectedInvoice),
            debit(BillingDebitStatus.FAILED, qontoStatus = "rejected", code = "AM04"),
        )
        every { store.finish(mandate.id!!, rejectedInvoice, now) } returns true

        assertTrue(service().apply(byBank, pass))
    }

    @Test
    fun `debit on another mandate or already collected - nothing to cancel, applied`() {
        every { store.moveDue(mandate.id!!, now) } returns listOf(invoiceId)
        every { debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoiceId) } returnsMany listOf(
            listOf(debit(BillingDebitStatus.SCHEDULED, mandateId = UUID.randomUUID())),
            listOf(debit(BillingDebitStatus.COLLECTED)),
        )
        every { store.finish(mandate.id!!, null, now) } returns true

        assertTrue(service().apply(mandate, pass))
        assertTrue(service().apply(mandate, pass))

        verify(exactly = 0) { gateway.cancelDirectDebitSubscription(any(), any()) }
    }
}
