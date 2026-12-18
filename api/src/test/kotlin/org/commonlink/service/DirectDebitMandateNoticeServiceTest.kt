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

    /** No suspension for non-payment in force unless a test says so. */
    private val suspensionRepository = mockk<org.commonlink.repository.BillingSuspensionRepository> {
        every { findFirstByAssociationIdAndLiftedAtIsNull(any()) } returns null
    }

    private fun service() = DirectDebitMandateNoticeService(
        noticeRepository, mandateRepository, invoiceRepository, campaignRepository, profileRepository, suspensionRepository,
        store, emailService, alerts,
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
        every { noticeRepository.findToSend(DirectDebitMandateNoticeKind.SIGNED_WITH_DUE, any()) } returns emptyList()
        every { store.claim(broken.id, any(), any()) } throws IllegalStateException("boom")
        ready(fine, published = true, invoices = emptyList())

        assertEquals(1, service().sendDue(pass))

        verify { store.release(broken.id, now) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_STEP_FAILED, any(), any()) }
        verify { store.markSent(fine.id, now) }
    }

    // ── New mandate (F6 bis plan H) ─────────────────────────────────────────────

    /** Signed on Thursday 04/03/2027 (midnight UTC, as Qonto gives it), in force. */
    private val signed = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = "qm-2",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-2", signedAt = Instant.parse("2027-03-04T00:00:00Z"),
        iban = "FR7630004000031234567890143", requestedBy = UUID.randomUUID(), requestedByEmail = "x@example.org",
        signerName = "A B", signerRole = "Président", authorised = true, requestedAt = now, requestedIp = "127.0.0.1",
        createdAt = now, updatedAt = now,
    )

    private fun signedNotice(collectionDate: LocalDate? = null) = DirectDebitMandateNotice(
        id = UUID.randomUUID(), mandateId = signed.id!!, kind = DirectDebitMandateNoticeKind.SIGNED_WITH_DUE,
        collectionDate = collectionDate, createdAt = now, updatedAt = now,
    )

    /** An invoice taken up on [signed], waiting for its notice; due on [due]. */
    private fun takenUp(number: String, month: YearMonth, due: LocalDate = LocalDate.of(2027, 2, 15), contested: Boolean = false) =
        invoice(number, month).also {
            it.status = BillingInvoiceStatus.NOTICE_DUE
            it.announcedMandateId = signed.id
            it.dueDate = due
            if (contested) {
                it.contestedAt = now
                it.contestedBy = UUID.randomUUID()
            }
        }

    /** [notice] claimed, the mandate [mandate], [invoices] taken up on it. */
    /**
     * [notice] claimed for [mandate] (the new one by default), [invoices] announced on it, [previous] the association's
     * older mandates (newest first) and [published] whether a campaign is published or paused.
     */
    private fun readySigned(
        notice: DirectDebitMandateNotice,
        invoices: List<BillingInvoice>,
        contact: String? = "contact@asso.example",
        mandate: DirectDebitMandate = signed,
        previous: List<DirectDebitMandate> = emptyList(),
        published: Boolean = false,
    ) {
        every { store.claim(notice.id, now, now.minus(DirectDebitMandateNoticeService.LEASE)) } returns true
        every { mandateRepository.findById(signed.id!!) } returns Optional.of(mandate)
        every { mandateRepository.findByAssociationIdOrderByCreatedAtDesc(associationId) } returns listOf(mandate) + previous
        every { campaignRepository.existsByAssociationIdAndStatusIn(associationId, DirectDebitMandateRevocationGuard.PUBLISHED) } returns published
        every { invoiceRepository.findByAssociationIdAndAnnouncedMandateIdOrderByPeriodMonthAsc(associationId, signed.id!!) } returns invoices
        every { profileRepository.findById(associationId) } returns Optional.of(profile(contact))
    }

    @Test
    fun `new mandate - date fixed first (first 15th at least 10 days after today), e-mail with RUM and masked account, invoices made SENT`() {
        val notice = signedNotice()
        val invoices = listOf(takenUp("F-2027-001", YearMonth.of(2026, 12)), takenUp("F-2027-002", YearMonth.of(2027, 1)))
        readySigned(notice, invoices + invoice("F-2027-009", YearMonth.of(2027, 2)))
        val email = slot<MandateSignedEmail>()
        every { emailService.sendMandateSigned(capture(email)) } returns Unit

        assertEquals(DirectDebitMandateNoticeOutcome.SENT, service().sendSigned(notice))

        val date = BillingPeriod.postponementDateOf(LocalDate.of(2027, 3, 8))
        assertEquals(LocalDate.of(2027, 4, 15), date)
        assertEquals(date, email.captured.collectionDate)
        assertEquals(LocalDate.of(2027, 3, 4), email.captured.signedOn)
        assertEquals("FR76 •••• •••• •••• •••• 0143", email.captured.maskedIban)
        assertFalse(email.captured.collectionResumed)
        assertEquals(listOf("F-2027-001", "F-2027-002"), email.captured.invoices.map { it.number })
        assertEquals(BigDecimal("192.00"), email.captured.total())
        io.mockk.verifyOrder {
            store.fixDate(notice.id, date, now)
            emailService.sendMandateSigned(any())
            store.markSignedSent(notice.id, signed.id!!, invoices.map { it.id }, date, now)
        }
    }

    @Test
    fun `new mandate - the collection resumes only after a revocation while a campaign is published or paused`() {
        val email = slot<MandateSignedEmail>()
        every { emailService.sendMandateSigned(capture(email)) } returns Unit
        val replaced = ended(DirectDebitMandateEndReason.REPLACED)
        val revokedByAssociation = ended(DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION)
        val cases = listOf(
            Triple(listOf(revokedByAssociation), true, true),
            Triple(listOf(revokedByAssociation), false, false),
            Triple(listOf(replaced), true, false),
            Triple(emptyList<DirectDebitMandate>(), true, false),
        )
        cases.forEach { (previous, published, resumed) ->
            val notice = signedNotice()
            readySigned(notice, listOf(takenUp("F-2027-001", YearMonth.of(2026, 12))), previous = previous, published = published)
            assertEquals(DirectDebitMandateNoticeOutcome.SENT, service().sendSigned(notice))
            assertEquals(resumed, email.captured.collectionResumed, "previous=${previous.map { it.endReason }} published=$published")
        }
    }

    @Test
    fun `new mandate - the collection never resumes while a suspension for non-payment is in force`() {
        val email = slot<MandateSignedEmail>()
        every { emailService.sendMandateSigned(capture(email)) } returns Unit
        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns mockk()
        val notice = signedNotice()
        readySigned(
            notice, listOf(takenUp("F-2027-001", YearMonth.of(2026, 12))),
            previous = listOf(ended(DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION)), published = true,
        )

        assertEquals(DirectDebitMandateNoticeOutcome.SENT, service().sendSigned(notice))

        assertFalse(email.captured.collectionResumed)
    }

    /** A signed mandate of the association, ended for [reason] before the new one. */
    private fun ended(reason: DirectDebitMandateEndReason) = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.CANCELED, qontoMandateId = "qm-0",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-0", signedAt = now, requestedBy = UUID.randomUUID(),
        requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président", authorised = true, requestedAt = now,
        requestedIp = "127.0.0.1", revokedAt = revokedAt, endReason = reason, createdAt = now, updatedAt = now,
    )

    @Test
    fun `new mandate - a date already fixed is reused while 10 days ahead, replaced once too close, never before a due date`() {
        val kept = signedNotice(collectionDate = LocalDate.of(2027, 5, 15))
        readySigned(kept, listOf(takenUp("F-2027-001", YearMonth.of(2026, 12))))
        assertEquals(DirectDebitMandateNoticeOutcome.SENT, service().sendSigned(kept))
        verify(exactly = 0) { store.fixDate(kept.id, any(), any()) }
        verify { store.markSignedSent(kept.id, signed.id!!, any(), LocalDate.of(2027, 5, 15), now) }

        val stale = signedNotice(collectionDate = LocalDate.of(2027, 3, 15))
        readySigned(stale, listOf(takenUp("F-2027-001", YearMonth.of(2026, 12), due = LocalDate.of(2027, 6, 15))))
        assertEquals(DirectDebitMandateNoticeOutcome.SENT, service().sendSigned(stale))
        verify { store.fixDate(stale.id, LocalDate.of(2027, 6, 15), now) }
    }

    @Test
    fun `new mandate - no longer in force, or nothing left waiting - canceled, no e-mail`() {
        val revoked = signedNotice()
        readySigned(revoked, listOf(takenUp("F-2027-001", YearMonth.of(2026, 12))), mandate = mandate)
        assertEquals(DirectDebitMandateNoticeOutcome.CANCELED, service().sendSigned(revoked))
        verify { store.cancel(revoked.id, now) }

        val empty = signedNotice()
        readySigned(empty, listOf(invoice("F-2027-001", YearMonth.of(2026, 12))))
        assertEquals(DirectDebitMandateNoticeOutcome.CANCELED, service().sendSigned(empty))
        verify { store.cancel(empty.id, now) }
        verify(exactly = 0) { emailService.sendMandateSigned(any()) }
    }

    @Test
    fun `new mandate - a contested invoice is left out and alerted, the others announced`() {
        val notice = signedNotice()
        val contested = takenUp("F-2027-001", YearMonth.of(2026, 12), contested = true)
        val fine = takenUp("F-2027-002", YearMonth.of(2027, 1))
        readySigned(notice, listOf(contested, fine))
        val email = slot<MandateSignedEmail>()
        every { emailService.sendMandateSigned(capture(email)) } returns Unit

        assertEquals(DirectDebitMandateNoticeOutcome.SENT, service().sendSigned(notice))

        assertEquals(listOf("F-2027-002"), email.captured.invoices.map { it.number })
        verify { store.markSignedSent(notice.id, signed.id!!, listOf(fine.id), any(), now) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, match { it.contains("F-2027-001") }, any()) }
    }

    @Test
    fun `new mandate - no contact address alerted, an SMTP failure released - waiting, never marked sent`() {
        val noAddress = signedNotice()
        readySigned(noAddress, listOf(takenUp("F-2027-001", YearMonth.of(2026, 12))), contact = " ")
        assertEquals(DirectDebitMandateNoticeOutcome.WAITING, service().sendSigned(noAddress))
        verify { store.release(noAddress.id, now) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, any(), any()) }

        val failing = signedNotice()
        readySigned(failing, listOf(takenUp("F-2027-001", YearMonth.of(2026, 12))))
        every { emailService.sendMandateSigned(any()) } throws IllegalStateException("smtp")
        assertEquals(DirectDebitMandateNoticeOutcome.WAITING, service().sendSigned(failing))
        verify { store.release(failing.id, now) }
        verify(exactly = 0) { store.markSignedSent(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `new mandate - the pass sends the e-mails 7 first, then the new mandate e-mails`() {
        val signedOne = signedNotice()
        every { noticeRepository.findToSend(DirectDebitMandateNoticeKind.REVOKED, any()) } returns emptyList()
        every { noticeRepository.findToSend(DirectDebitMandateNoticeKind.SIGNED_WITH_DUE, any()) } returns listOf(signedOne)
        readySigned(signedOne, listOf(takenUp("F-2027-001", YearMonth.of(2026, 12))))

        assertEquals(1, service().sendDue(pass))

        io.mockk.verifyOrder {
            noticeRepository.findToSend(DirectDebitMandateNoticeKind.REVOKED, any())
            noticeRepository.findToSend(DirectDebitMandateNoticeKind.SIGNED_WITH_DUE, any())
        }
        verify { store.markSignedSent(signedOne.id, signed.id!!, any(), any(), now) }
    }
}
