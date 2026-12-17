package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.config.BillingProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.AssociationStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.BillingSuspensionLiftCause
import org.commonlink.entity.BillingSuspensionNotice
import org.commonlink.entity.BillingSuspensionNoticeKind
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingSuspensionNoticeRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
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
 * [BillingSuspensionNoticeService] (Julian's answers of 17/12/2026, plan step D): the content of the suspension e-mail
 * as it leaves (D4, D6), when each e-mail is canceled (lifted before it left, D3), its retry after a failure, the alert
 * without a contact e-mail, and the lease. The notice rows are kept in memory behind a store that applies the conditions
 * of its UPDATEs; the SQL itself is proved by [org.commonlink.repository.BillingSuspensionSchemaPostgresTest], the texts
 * by [SmtpEmailServiceTest].
 */
class BillingSuspensionNoticeServiceTest {

    /** Tuesday 16/03/2027, 10:00 in Paris. */
    private val now = Instant.parse("2027-03-16T09:00:00Z")
    private val associationId = UUID.randomUUID()
    private val suspension = BillingSuspension(
        associationId = associationId, suspendedAt = Instant.parse("2027-03-15T23:30:00Z"), suspendedBy = UUID.randomUUID(),
        reason = "Motif confidentiel du curateur", formalNoticeSentOn = LocalDate.of(2027, 3, 1),
    )

    private val notices = mutableListOf<BillingSuspensionNotice>()
    private var contact: String? = " contact@asso.example "
    private var compliance = AssociationStatus.ACTIVE
    private var due = emptyList<BillingInvoice>()
    private var standing = standing()

    private fun standing(revoked: Boolean = false, suspendedSince: Instant? = null) = DirectDebitMandateStanding(
        active = null, inFlight = null, lapsesOn = null, lapsed = false, suspendedByRevocation = revoked, nonPaymentSuspendedSince = suspendedSince,
    )

    private val noticeRepository = mockk<BillingSuspensionNoticeRepository> {
        every { findToSend(any()) } answers {
            notices.filter { open(it) && (it.claimedAt == null || it.claimedAt!! < firstArg<Instant>()) }.sortedBy { it.createdAt }
        }
        every { findBySuspensionIdAndKind(suspension.id, any()) } answers { notices.firstOrNull { it.kind == secondArg() } }
    }
    private val store = mockk<BillingSuspensionNoticeStore> {
        every { claim(any(), any(), any()) } answers {
            val notice = notice(firstArg())
            val free = open(notice) && (notice.claimedAt == null || notice.claimedAt!! < thirdArg<Instant>())
            if (free) notice.claimedAt = secondArg()
            free
        }
        every { release(any(), any()) } answers { notice(firstArg()).claimedAt = null }
        every { markSent(any(), any()) } answers { notice(firstArg()).let { if (open(it)) { it.sentAt = secondArg(); true } else false } }
        every { cancel(any(), any()) } answers { notice(firstArg()).let { if (open(it)) { it.canceledAt = secondArg(); true } else false } }
    }
    private val suspensionRepository = mockk<BillingSuspensionRepository> { every { findById(suspension.id) } returns Optional.of(suspension) }
    private val profile = mockk<AssociationProfile> {
        every { name } returns "Les Amis"
        every { contactEmail } answers { contact }
        every { status } answers { compliance }
    }
    private val profileRepository = mockk<AssociationProfileRepository> { every { findById(associationId) } returns Optional.of(profile) }
    private val transferDueReader = mockk<BillingTransferDueReader> { every { invoicesDue(associationId) } answers { due } }
    private val standingService = mockk<DirectDebitMandateStandingService>().also { mock ->
        every { mock.standing(associationId) } answers { standing }
    }
    private val emails = mockk<EmailService>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)
    private val suspendedEmails = mutableListOf<CollectionSuspendedEmail>()
    private val resumedEmails = mutableListOf<CollectionResumedEmail>()

    init {
        every { emails.sendCollectionSuspended(capture(suspendedEmails)) } returns Unit
        every { emails.sendCollectionResumed(capture(resumedEmails)) } returns Unit
    }

    private val service = BillingSuspensionNoticeService(
        noticeRepository, suspensionRepository, profileRepository, transferDueReader, standingService, store, emails, alerts,
        BillingProperties(), "https://app.example.org/",
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private fun open(notice: BillingSuspensionNotice) = notice.sentAt == null && notice.canceledAt == null

    private fun notice(id: UUID) = notices.single { it.id == id }

    private fun queue(kind: BillingSuspensionNoticeKind, createdAt: Instant = now): BillingSuspensionNotice =
        BillingSuspensionNotice(suspensionId = suspension.id, kind = kind, createdAt = createdAt, updatedAt = createdAt).also { notices += it }

    /** The suspension e-mail already sent, then the suspension lifted and its e-mail queued. */
    private fun liftedAfterItsEmail(): BillingSuspensionNotice {
        queue(BillingSuspensionNoticeKind.SUSPENDED, now.minusSeconds(86_400)).sentAt = now.minusSeconds(86_000)
        lift()
        return queue(BillingSuspensionNoticeKind.LIFTED)
    }

    private fun lift() {
        suspension.liftedAt = now
        suspension.liftCause = BillingSuspensionLiftCause.AUTOMATIC
    }

    private fun invoice(number: String, status: BillingInvoiceStatus = BillingInvoiceStatus.TRANSFER_DUE, takenUp: Boolean = false) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = status, qontoInvoiceNumber = number, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        announcedMandateId = if (takenUp) UUID.randomUUID() else null, createdAt = now, updatedAt = now,
    )

    @Test
    fun `suspension e-mail - dates of the notice and of the suspension in Paris, invoices due, Billing screen, sent once`() {
        val notice = queue(BillingSuspensionNoticeKind.SUSPENDED)
        due = listOf(invoice("F-2026-011"), invoice("F-2026-012"))

        assertEquals(1, service.sendDue())
        assertEquals(0, service.sendDue())

        val email = suspendedEmails.single()
        assertEquals("contact@asso.example", email.recipient)
        assertEquals(LocalDate.of(2027, 3, 1), email.formalNoticeSentOn)
        // Suspended at 00:30 in Paris on 16/03.
        assertEquals(LocalDate.of(2027, 3, 16), email.suspendedOn)
        assertEquals(listOf("F-2026-011", "F-2026-012"), email.invoiceNumbers)
        assertTrue(email.byTransfer)
        assertEquals("https://app.example.org/fr/dashboard/association/billing", email.invoicesPageUrl)
        assertFalse(email.toString().contains("contact@"))
        assertEquals(now, notice.sentAt)
    }

    @Test
    fun `suspension e-mail - still leaves when an invoice was taken up on a new mandate meanwhile, without the transfer`() {
        queue(BillingSuspensionNoticeKind.SUSPENDED)
        due = listOf(invoice("F-2026-011"), invoice("F-2026-012", BillingInvoiceStatus.NOTICE_DUE, takenUp = true))

        assertEquals(1, service.sendDue())

        assertEquals(listOf("F-2026-011", "F-2026-012"), suspendedEmails.single().invoiceNumbers)
        assertFalse(suspendedEmails.single().byTransfer)
    }

    @Test
    fun `lifted before the suspension e-mail left - both canceled in the same sweep, nothing sent`() {
        val suspended = queue(BillingSuspensionNoticeKind.SUSPENDED, now.minusSeconds(600))
        due = listOf(invoice("F-2026-011"))
        lift()
        val lifted = queue(BillingSuspensionNoticeKind.LIFTED)

        assertEquals(0, service.sendDue())

        assertEquals(now, suspended.canceledAt)
        assertEquals(now, lifted.canceledAt)
        verify(exactly = 0) { emails.sendCollectionSuspended(any()) }
        verify(exactly = 0) { emails.sendCollectionResumed(any()) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `lifted while another instance sends the suspension e-mail - the lifting one waits for its outcome, then leaves`() {
        val suspended = queue(BillingSuspensionNoticeKind.SUSPENDED, now.minusSeconds(600)).also { it.claimedAt = now.minusSeconds(5) }
        lift()
        val lifted = queue(BillingSuspensionNoticeKind.LIFTED)

        assertEquals(0, service.sendDue())
        assertNull(suspended.canceledAt)
        assertTrue(open(lifted))
        assertNull(lifted.claimedAt)

        suspended.sentAt = now
        assertEquals(1, service.sendDue())
        assertEquals("contact@asso.example", resumedEmails.single().recipient)
        assertEquals(now, lifted.sentAt)
    }

    @Test
    fun `lifting e-mail - sent once the suspension one left, never again`() {
        val lifted = liftedAfterItsEmail()
        assertEquals(1, service.sendDue())
        assertEquals(0, service.sendDue())
        assertEquals(1, resumedEmails.size)
        assertEquals(now, lifted.sentAt)
    }

    @Test
    fun `lifting e-mail - canceled while the collection stays stopped - mandate revoked, compliance, suspended again`() {
        val cases = listOf<Pair<CollectionStopReason, () -> Unit>>(
            CollectionStopReason.MANDATE_REVOKED to { standing = standing(revoked = true) },
            CollectionStopReason.COMPLIANCE_SUSPENDED to { compliance = AssociationStatus.SUSPENDED },
            CollectionStopReason.SUSPENDED_AGAIN to { standing = standing(suspendedSince = now) },
        )
        cases.forEach { (reason, stop) ->
            notices.clear()
            standing = standing()
            compliance = AssociationStatus.ACTIVE
            assertNull(service.stillStopped(associationId))
            stop()
            val lifted = liftedAfterItsEmail()

            assertEquals(0, service.sendDue(), reason.name)

            assertEquals(reason, service.stillStopped(associationId))
            assertNotNull(lifted.canceledAt, reason.name)
        }
        verify(exactly = 0) { emails.sendCollectionResumed(any()) }
    }

    @Test
    fun `an SMTP failure is alerted and releases the lease, the next sweep sends it - for each e-mail`() {
        val subjects = mutableListOf<String>()
        every { alerts.reportForSubject(TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING, capture(subjects), any()) } returns Unit
        val notice = queue(BillingSuspensionNoticeKind.SUSPENDED)
        due = listOf(invoice("F-2026-011"))
        every { emails.sendCollectionSuspended(any()) } throws IllegalStateException("smtp")
        assertEquals(0, service.sendDue())
        assertTrue(open(notice))
        assertNull(notice.claimedAt)
        every { emails.sendCollectionSuspended(any()) } returns Unit
        assertEquals(1, service.sendDue())
        assertEquals(now, notice.sentAt)

        notices.clear()
        val lifted = liftedAfterItsEmail()
        every { emails.sendCollectionResumed(any()) } throws IllegalStateException("smtp")
        assertEquals(0, service.sendDue())
        assertTrue(open(lifted))
        every { emails.sendCollectionResumed(any()) } returns Unit
        assertEquals(1, service.sendDue())
        assertEquals(
            listOf(
                "association Les Amis ($associationId), e-mail de suspension refusé à l'envoi",
                "association Les Amis ($associationId), e-mail de reprise de la collecte refusé à l'envoi",
            ),
            subjects,
        )
    }

    @Test
    fun `no contact e-mail - alerted to finances, kept to send, sent once it is filled in`() {
        val subject = slot<String>()
        every { alerts.reportForSubject(TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING, capture(subject), any()) } returns Unit
        val notice = queue(BillingSuspensionNoticeKind.SUSPENDED)
        due = listOf(invoice("F-2026-011"))
        listOf(null, "", "  ").forEach {
            contact = it
            assertEquals(0, service.sendDue())
            assertTrue(open(notice))
            assertNull(notice.claimedAt)
        }
        assertEquals("association Les Amis ($associationId), e-mail de suspension sans adresse", subject.captured)
        assertTrue(TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING.finance)

        contact = "contact@asso.example"
        assertEquals(1, service.sendDue())

        notices.clear()
        contact = null
        val lifted = liftedAfterItsEmail()
        assertEquals(0, service.sendDue())
        assertTrue(open(lifted))
        assertEquals("association Les Amis ($associationId), e-mail de reprise de la collecte sans adresse", subject.captured)
    }

    @Test
    fun `nothing due while still suspended - waits for the lifting, alerted, never an e-mail without an invoice`() {
        val notice = queue(BillingSuspensionNoticeKind.SUSPENDED)

        assertEquals(0, service.sendDue())

        assertTrue(open(notice))
        assertNull(notice.claimedAt)
        verify(exactly = 1) {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING, match { it.endsWith("e-mail de suspension sans facture due") }, any(),
            )
        }
    }

    @Test
    fun `a notice under another instance's lease is left to it, an unexpected failure is alerted and the others go on`() {
        val claimed = queue(BillingSuspensionNoticeKind.SUSPENDED, now.minusSeconds(60)).also { it.claimedAt = now.minusSeconds(30) }
        assertEquals(BillingSuspensionNoticeOutcome.WAITING, service.sendSuspended(claimed))
        assertEquals(0, service.sendDue())
        assertNotNull(claimed.claimedAt)

        notices.clear()
        val broken = BillingSuspensionNotice(
            suspensionId = UUID.randomUUID(), kind = BillingSuspensionNoticeKind.SUSPENDED, createdAt = now.minusSeconds(60), updatedAt = now,
        ).also { notices += it }
        every { suspensionRepository.findById(broken.suspensionId) } throws IllegalStateException("database")
        val healthy = queue(BillingSuspensionNoticeKind.SUSPENDED)
        due = listOf(invoice("F-2026-011"))

        assertEquals(1, service.sendDue())

        assertEquals(now, healthy.sentAt)
        assertNull(broken.claimedAt)
        assertTrue(open(broken))
        verify(exactly = 1) {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_SUSPENSION_NOTICE_WAITING, match { it.contains("échec inattendu IllegalStateException") }, any(),
            )
        }
    }
}
