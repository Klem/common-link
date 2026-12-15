package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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
 * E-mail 7 sent by [DirectDebitMandateNoticeService] (billing sprint F6 bis, plan F), every collaborator mocked: its
 * content computed when it leaves, its cancellation when nothing is left to announce, its lease. The claim query and
 * the end-to-end sending on PostgreSQL: [org.commonlink.repository.BillingDebitPostgresTest].
 */
class DirectDebitMandateNoticeServiceTest {

    private val noticeRepository = mockk<DirectDebitMandateNoticeRepository>()
    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val campaignRepository = mockk<CampaignRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val store = mockk<DirectDebitMandateNoticeStore>(relaxed = true)
    private val emailService = mockk<EmailService>(relaxed = true)
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    /** Monday 08/03/2027, 10:00 in Paris; the mandate was revoked on Friday 05/03/2027 at 23:30 in Paris. */
    private val now = Instant.parse("2027-03-08T09:00:00Z")
    private val revokedAt = Instant.parse("2027-03-05T22:30:00Z")
    private val associationId = UUID.randomUUID()
    private val account = QontoBankAccount("ba-1", "FR7616958000010000000000140", "QNTOFRP1XXX", "EUR", "active", main = true, external = false)
    private val pass = BillingQontoContext.Pass("token", account)

    private val mandate = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.CANCELED, qontoMandateId = "qm-1",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = now, requestedBy = UUID.randomUUID(),
        requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président", authorised = true, requestedAt = now,
        requestedIp = "127.0.0.1", revokedAt = revokedAt, endReason = DirectDebitMandateEndReason.CANCELED_OUTSIDE,
        createdAt = now, updatedAt = now,
    )

    private fun notice(invoiceId: UUID? = null) = DirectDebitMandateNotice(
        id = UUID.randomUUID(), mandateId = mandate.id!!, kind = DirectDebitMandateNoticeKind.REVOKED, invoiceId = invoiceId,
        createdAt = now, updatedAt = now,
    )

    private fun invoice(number: String, month: YearMonth) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = month,
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = BillingInvoiceStatus.TRANSFER_DUE, qontoInvoiceId = "qi-$number", qontoInvoiceNumber = number,
        createdAt = now, updatedAt = now,
    )

    private fun profile(contact: String?) = mockk<AssociationProfile> {
        every { contactEmail } returns contact
        every { name } returns "Asso"
    }

    private fun service() = DirectDebitMandateNoticeService(
        noticeRepository, mandateRepository, invoiceRepository, campaignRepository, profileRepository, store, emailService, alerts,
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    /** [notice] claimed, the mandate revoked with no newer one, [published] campaigns and [invoices] to pay by transfer. */
    private fun ready(notice: DirectDebitMandateNotice, published: Boolean, invoices: List<BillingInvoice>, contact: String? = "contact@asso.example") {
        every { store.claim(notice.id, now, now.minus(DirectDebitMandateNoticeService.LEASE)) } returns true
        every { mandateRepository.findById(mandate.id!!) } returns Optional.of(mandate)
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returns null
        every { campaignRepository.existsByAssociationIdAndStatusIn(associationId, DirectDebitMandateRevocationGuard.PUBLISHED) } returns published
        every { invoiceRepository.findPayableByTransfer(associationId) } returns invoices
        every { profileRepository.findById(associationId) } returns Optional.of(profile(contact))
    }

    @Test
    fun `campaign published and invoices to pay - sent with the Paris revocation day, the invoices and our IBAN, marked sent`() {
        val notice = notice()
        val invoices = listOf(invoice("F-2027-001", YearMonth.of(2026, 12)), invoice("F-2027-002", YearMonth.of(2027, 1)))
        ready(notice, published = true, invoices = invoices)
        val email = slot<MandateRevokedEmail>()
        every { emailService.sendMandateRevoked(capture(email)) } returns Unit

        assertEquals(DirectDebitMandateNoticeOutcome.SENT, service().sendRevoked(notice, pass))

        assertEquals("contact@asso.example", email.captured.recipient)
        assertEquals(LocalDate.of(2027, 3, 5), email.captured.revokedOn)
        assertTrue(email.captured.collectionSuspended)
        assertNull(email.captured.rejectedInvoiceNumber)
        assertEquals(listOf("F-2027-001", "F-2027-002"), email.captured.invoices.map { it.number })
        assertEquals(account.iban, email.captured.creditorIban)
        assertEquals("QNTOFRP1XXX", email.captured.creditorBic)
        verify { store.markSent(notice.id, now) }
    }

    @Test
    fun `revocation learned from a rejection, no campaign - the rejected invoice is named, no suspension`() {
        val rejected = invoice("F-2027-003", YearMonth.of(2027, 1))
        val notice = notice(invoiceId = rejected.id)
        ready(notice, published = false, invoices = listOf(rejected))
        every { invoiceRepository.findById(rejected.id) } returns Optional.of(rejected)
        val email = slot<MandateRevokedEmail>()
        every { emailService.sendMandateRevoked(capture(email)) } returns Unit

        assertEquals(DirectDebitMandateNoticeOutcome.SENT, service().sendRevoked(notice, pass))

        assertEquals("F-2027-003", email.captured.rejectedInvoiceNumber)
        assertFalse(email.captured.collectionSuspended)
    }

    @Test
    fun `campaign published, nothing to pay - sent without our IBAN`() {
        val notice = notice()
        ready(notice, published = true, invoices = emptyList())
        val email = slot<MandateRevokedEmail>()
        every { emailService.sendMandateRevoked(capture(email)) } returns Unit

        assertEquals(DirectDebitMandateNoticeOutcome.SENT, service().sendRevoked(notice, pass))

        assertNull(email.captured.creditorIban)
        assertTrue(email.captured.invoices.isEmpty())
    }

    @Test
    fun `nothing left to announce (paid by transfer meanwhile, no campaign) - canceled, no e-mail`() {
        val notice = notice()
        ready(notice, published = false, invoices = emptyList())

        assertEquals(DirectDebitMandateNoticeOutcome.CANCELED, service().sendRevoked(notice, pass))

        verify { store.cancel(notice.id, now) }
        verify(exactly = 0) { emailService.sendMandateRevoked(any()) }
    }

    @Test
    fun `a new mandate signed since - canceled, its invoices go to the new mandate`() {
        val notice = notice()
        ready(notice, published = true, invoices = listOf(invoice("F-2027-001", YearMonth.of(2026, 12))))
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returns
            mandate

        assertEquals(DirectDebitMandateNoticeOutcome.CANCELED, service().sendRevoked(notice, pass))

        verify { store.cancel(notice.id, now) }
        verify(exactly = 0) { emailService.sendMandateRevoked(any()) }
    }

    @Test
    fun `no contact e-mail - alerted, lease released, retried`() {
        val notice = notice()
        ready(notice, published = true, invoices = emptyList(), contact = " ")

        assertEquals(DirectDebitMandateNoticeOutcome.WAITING, service().sendRevoked(notice, pass))

        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, any(), any()) }
        verify { store.release(notice.id, now) }
        verify(exactly = 0) { emailService.sendMandateRevoked(any()) }
    }

    @Test
    fun `invoices to list but Qonto gives no IBAN - waits, no e-mail`() {
        val notice = notice()
        ready(notice, published = false, invoices = listOf(invoice("F-2027-001", YearMonth.of(2026, 12))))
        val noIban = BillingQontoContext.Pass("token", QontoBankAccount("ba-1", null, null, "EUR", "active", main = true, external = false))

        assertEquals(DirectDebitMandateNoticeOutcome.WAITING, service().sendRevoked(notice, noIban))

        verify { store.release(notice.id, now) }
        verify(exactly = 0) { emailService.sendMandateRevoked(any()) }
    }

    @Test
    fun `SMTP failure - lease released, not marked sent`() {
        val notice = notice()
        ready(notice, published = true, invoices = emptyList())
        every { emailService.sendMandateRevoked(any()) } throws IllegalStateException("smtp down")

        assertEquals(DirectDebitMandateNoticeOutcome.WAITING, service().sendRevoked(notice, pass))

        verify { store.release(notice.id, now) }
        verify(exactly = 0) { store.markSent(any(), any()) }
    }

    @Test
    fun `lease held by another instance - nothing read, nothing sent`() {
        val notice = notice()
        every { store.claim(notice.id, now, now.minus(DirectDebitMandateNoticeService.LEASE)) } returns false

        assertEquals(DirectDebitMandateNoticeOutcome.WAITING, service().sendRevoked(notice, pass))

        verify(exactly = 0) { mandateRepository.findById(any()) }
        verify(exactly = 0) { emailService.sendMandateRevoked(any()) }
    }

    @Test
    fun `sendDue - an unexpected failure on one notice is alerted and the next one still leaves`() {
        val broken = notice()
        val fine = notice()
        every { noticeRepository.findToSend(DirectDebitMandateNoticeKind.REVOKED, now.minus(DirectDebitMandateNoticeService.LEASE)) } returns
            listOf(broken, fine)
        every { store.claim(broken.id, any(), any()) } throws IllegalStateException("boom")
        ready(fine, published = true, invoices = emptyList())

        assertEquals(1, service().sendDue(pass))

        verify { store.release(broken.id, now) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_STEP_FAILED, any(), any()) }
        verify { store.markSent(fine.id, now) }
    }
}
