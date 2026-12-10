package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.config.BillingProperties
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitReminderRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateRepository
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
 * [BillingDebitReminderService] (billing sprint F5, plan F5.4, C86), repositories and e-mail mocked: the dates read
 * (tomorrow to 5 days ahead), one e-mail per association and date listing only the invoices the mandate can debit, no
 * e-mail without mandate, without contact (alert) or when another instance holds it, and the lease released when the
 * e-mail fails. The primary key and the native statements are proven on PostgreSQL.
 */
class BillingDebitReminderServiceTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val reminderRepository = mockk<BillingDebitReminderRepository>(relaxed = true)
    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val emailService = mockk<EmailService>(relaxed = true)
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    /** Sunday 10/01/2027, 10:00 in Paris: 5 days before Friday 15/01. */
    private val now = Instant.parse("2027-01-10T09:00:00Z")
    private val date = LocalDate.of(2027, 1, 15)
    private val associationId = UUID.randomUUID()
    private val profile = mockk<AssociationProfile> {
        every { name } returns "Asso"
        every { contactEmail } returns "contact@asso.example"
    }

    private fun service() = BillingDebitReminderService(
        invoiceRepository, reminderRepository, mandateRepository, profileRepository, emailService, alerts,
        BillingProperties(), SepaCreditorProperties("CommonLink SAS", "Paris", "FR77ZZZ8B4614", "RCS"), "http://localhost:3000/",
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private fun invoice(number: String, sentAt: Instant, month: YearMonth = YearMonth.of(2026, 12)) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = month,
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = BillingInvoiceStatus.SENT, qontoInvoiceNumber = number, sentAt = sentAt,
        announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT, announcedSettlementDate = date, createdAt = now, updatedAt = now,
    )

    private val mandate = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = "qm-1",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = Instant.parse("2026-12-20T00:00:00Z"),
        iban = "FR7630006000011234567890189", requestedBy = UUID.randomUUID(), requestedByEmail = "x@example.org",
        signerName = "A B", signerRole = "Président", authorised = true, requestedAt = now, requestedIp = "127.0.0.1",
        createdAt = now, updatedAt = now,
    )

    private fun due(vararg invoices: BillingInvoice) {
        every { invoiceRepository.findToRemind(LocalDate.of(2027, 1, 11), date) } returns invoices.toList()
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returns mandate
        every { profileRepository.findById(associationId) } returns Optional.of(profile)
        every { reminderRepository.claim(associationId, date, any(), any()) } returns 1
    }

    @Test
    fun `one e-mail for the association and date, listing only the invoices announced under this mandate`() {
        val announced = invoice("F-2027-001", Instant.parse("2027-01-01T01:00:00Z"))
        // Its e-mail left on 20/12/2026, the day the mandate was signed: not announced under it, not listed.
        val before = invoice("F-2026-014", Instant.parse("2026-12-20T10:00:00Z"), YearMonth.of(2026, 11))
        due(announced, before)
        val email = slot<DirectDebitReminderEmail>()
        every { emailService.sendDirectDebitReminder(capture(email)) } returns Unit

        assertEquals(1, service().sendDue())

        assertEquals(listOf("F-2027-001"), email.captured.invoices.map { it.number })
        assertEquals("RUM-1", email.captured.uniqueMandateReference)
        assertEquals("FR77ZZZ8B4614", email.captured.creditorIcs)
        assertEquals("http://localhost:3000/fr/dashboard/association", email.captured.dashboardUrl)
        verify(exactly = 1) { reminderRepository.insertIfAbsent(associationId, date, any()) }
        verify(exactly = 1) { reminderRepository.markSent(associationId, date, any(), 1) }
    }

    @Test
    fun `no contact e-mail - no e-mail, an alert`() {
        due(invoice("F-2027-001", Instant.parse("2027-01-01T01:00:00Z")))
        every { profile.contactEmail } returns " "

        assertEquals(0, service().sendDue())

        verify(exactly = 0) { emailService.sendDirectDebitReminder(any()) }
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, any(), any()) }
    }

    @Test
    fun `no approved mandate - no e-mail`() {
        due(invoice("F-2027-001", Instant.parse("2027-01-01T01:00:00Z")))
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns null

        assertEquals(0, service().sendDue())

        verify(exactly = 0) { emailService.sendDirectDebitReminder(any()) }
    }

    @Test
    fun `already sent or held by another instance - no e-mail`() {
        due(invoice("F-2027-001", Instant.parse("2027-01-01T01:00:00Z")))
        every { reminderRepository.claim(associationId, date, any(), any()) } returns 0

        assertEquals(0, service().sendDue())

        verify(exactly = 0) { emailService.sendDirectDebitReminder(any()) }
    }

    @Test
    fun `e-mail failure - lease released, not marked sent, retried at the next pass`() {
        due(invoice("F-2027-001", Instant.parse("2027-01-01T01:00:00Z")))
        every { emailService.sendDirectDebitReminder(any()) } throws IllegalStateException("smtp down")

        assertEquals(0, service().sendDue())

        verify(exactly = 1) { reminderRepository.release(associationId, date) }
        verify(exactly = 0) { reminderRepository.markSent(any(), any(), any(), any()) }
    }
}
