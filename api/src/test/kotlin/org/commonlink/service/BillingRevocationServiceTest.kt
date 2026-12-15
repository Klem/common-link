package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.BillingDebitRepository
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
    private val store = mockk<BillingRevocationStore>()
    private val debitStore = mockk<BillingDebitStore>()
    private val gateway = mockk<QontoGateway>()

    private val now = Instant.parse("2027-01-11T09:00:00Z")
    private val associationId = UUID.randomUUID()
    private val account = QontoBankAccount("ba-1", "FR7616958000010000000000140", "QNTOFRP1XXX", "EUR", "active", main = true, external = false)
    private val pass = BillingQontoContext.Pass("token", account)
    private val invoiceId = UUID.randomUUID()

    private fun service() = BillingRevocationService(debitRepository, store, debitStore, gateway)
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private val mandate = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.CANCELED, qontoMandateId = "qm-1",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = now, requestedBy = UUID.randomUUID(),
        requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président", authorised = true, requestedAt = now,
        requestedIp = "127.0.0.1", endReason = DirectDebitMandateEndReason.CANCELED_OUTSIDE, createdAt = now, updatedAt = now,
    )

    private fun debit(status: BillingDebitStatus, mandateId: UUID = mandate.id!!) = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoiceId, mandateId = mandateId, collectionDate = LocalDate.of(2027, 1, 15),
        amount = BigDecimal("96.00"), reference = "F-2027-001", status = status, qontoSubscriptionId = "sub-1",
        requestedAt = now, createdAt = now, updatedAt = now,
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
