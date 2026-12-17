package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.User
import org.commonlink.exception.BillingSuspensionErrorCode
import org.commonlink.exception.BillingSuspensionUnprocessableException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UnprocessableEntityException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.commonlink.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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
 * [BillingSuspensionService] (billing sprint part 2, point 4, F9), every collaborator mocked: the reason checked and
 * trimmed before the store (rule 8, same limits as the request), the formal notice date (15 days, Paris), the instant
 * passed to the store, the state returned to the curator card, the automatic lifting of the debit pass with its alert to
 * finances@, and the alert of a mandate signed while the suspension is in force.
 */
class BillingSuspensionServiceTest {

    private val store = mockk<BillingSuspensionStore>()
    private val suspensionRepository = mockk<BillingSuspensionRepository>()
    private val profileRepository = mockk<AssociationProfileRepository> { every { existsById(any()) } returns true }
    private val userRepository = mockk<UserRepository>()
    private val transferDueReader = mockk<BillingTransferDueReader> { every { hasInvoiceToPayByTransfer(any()) } returns true }
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)
    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val noticeService = mockk<BillingSuspensionNoticeService> {
        every { stillStopped(any()) } returns null
        every { suspensionEmailSent(any()) } returns true
    }

    /** 01/02/2027, 10:00:00.123456789 in Paris. */
    private val now = Instant.parse("2027-02-01T09:00:00.123456789Z")
    private val service = BillingSuspensionService(
        store, suspensionRepository, profileRepository, userRepository, invoiceRepository, transferDueReader, noticeService, alerts,
    )
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private val associationId = UUID.randomUUID()
    private val curatorId = UUID.randomUUID()
    private val micros = Instant.parse("2027-02-01T09:00:00.123456Z")

    /** Exactly 15 days before 01/02/2027: the last day allowed. */
    private val noticeOn = LocalDate.of(2027, 1, 17)

    private fun suspension(suspendedAt: Instant = micros) =
        BillingSuspension(associationId = associationId, suspendedAt = suspendedAt, suspendedBy = curatorId, reason = "Impayé", formalNoticeSentOn = noticeOn)

    private fun curator() = mockk<User> { every { email } returns "curator@commonlink.org" }

    @Test
    fun `suspend - the reason trimmed and the instant at the microsecond go to the store, the state comes back`() {
        val at = slot<Instant>()
        every { store.suspend(associationId, curatorId, "Facture impayée", noticeOn, capture(at)) } returns suspension()
        every { userRepository.findById(curatorId) } returns Optional.of(curator())

        val state = service.suspend(associationId, "  Facture impayée  ", noticeOn, curatorId)

        assertEquals(micros, at.captured)
        assertTrue(state.suspended)
        assertEquals(micros, state.suspendedAt)
        assertEquals("curator@commonlink.org", state.suspendedByEmail)
        assertEquals("Impayé", state.reason)
        assertEquals(noticeOn, state.formalNoticeSentOn)
        assertTrue(state.hasInvoiceToPayByTransfer)
    }

    @Test
    fun `suspend and lift - 422 for a blank or too long reason, the store never called`() {
        val tooLong = "x".repeat(BillingSuspensionService.REASON_MAX_LENGTH + 1)
        listOf("", "   ", tooLong).forEach { reason ->
            assertThrows<UnprocessableEntityException> { service.suspend(associationId, reason, noticeOn, curatorId) }
            assertThrows<UnprocessableEntityException> { service.lift(associationId, reason, curatorId) }
        }
        verify(exactly = 0) { store.suspend(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { store.liftManually(any(), any(), any(), any()) }
    }

    @Test
    fun `suspend - 422 for a formal notice of 14 days or less, and for one in the future, the store never called`() {
        listOf(
            LocalDate.of(2027, 1, 18) to BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_TOO_RECENT,
            LocalDate.of(2027, 2, 1) to BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_TOO_RECENT,
            LocalDate.of(2027, 2, 2) to BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_IN_FUTURE,
        ).forEach { (day, code) ->
            val ex = assertThrows<BillingSuspensionUnprocessableException>(day.toString()) { service.suspend(associationId, "motif", day, curatorId) }
            assertEquals(code, ex.code, day.toString())
        }
        verify(exactly = 0) { store.suspend(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `suspend - the 15 days are counted on the Paris day - a notice of 1 March allows 16 March from midnight in Paris`() {
        val march1 = LocalDate.of(2027, 3, 1)
        every { store.suspend(any(), any(), any(), march1, any()) } returns suspension()
        every { userRepository.findById(curatorId) } returns Optional.empty()

        // 15/03 at 23:59 in Paris: one day too early.
        service.clock = Clock.fixed(Instant.parse("2027-03-15T22:59:00Z"), ZoneOffset.UTC)
        assertEquals(
            BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_TOO_RECENT,
            assertThrows<BillingSuspensionUnprocessableException> { service.suspend(associationId, "motif", march1, curatorId) }.code,
        )
        // 16/03 at 00:30 in Paris, still 15/03 in UTC.
        service.clock = Clock.fixed(Instant.parse("2027-03-15T23:30:00Z"), ZoneOffset.UTC)
        assertTrue(service.suspend(associationId, "motif", march1, curatorId).suspended)
    }

    @Test
    fun `lift - the reason trimmed goes to the store, the state returned is not suspended`() {
        every { store.liftManually(associationId, curatorId, "Échéancier", micros) } returns suspension()

        val state = service.lift(associationId, " Échéancier ", curatorId)

        assertFalse(state.suspended)
        assertNull(state.suspendedAt)
        assertNull(state.reason)
        assertNull(state.suspendedByEmail)
        assertNull(state.formalNoticeSentOn)
    }

    @Test
    fun `state - the suspension in force, none, and 404 for an unknown association`() {
        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns suspension()
        every { userRepository.findById(curatorId) } returns Optional.empty()
        val suspended = service.state(associationId)
        assertTrue(suspended.suspended)
        assertNull(suspended.suspendedByEmail)
        assertEquals(noticeOn, suspended.formalNoticeSentOn)

        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns null
        every { transferDueReader.hasInvoiceToPayByTransfer(associationId) } returns false
        val none = service.state(associationId)
        assertFalse(none.suspended)
        assertFalse(none.hasInvoiceToPayByTransfer)

        every { profileRepository.existsById(associationId) } returns false
        assertThrows<NotFoundException> { service.state(associationId) }
    }

    /** The alert raised by one automatic lifting: subject and detail. */
    private fun liftAlert(): Pair<String, String> {
        val subject = slot<String>()
        val detail = slot<String>()
        every { alerts.reportForSubject(TechnicalAlertKind.BILLING_SUSPENSION_LIFTED, capture(subject), capture(detail)) } returns Unit
        assertTrue(service.liftIfNothingDue(associationId))
        return subject.captured to detail.captured
    }

    @Test
    fun `liftIfNothingDue - the alert says the collection is restored and its e-mail leaves, or why not`() {
        every { store.liftAutomatically(associationId, micros) } returns suspension()
        every { profileRepository.findById(associationId) } returns Optional.of(mockk<AssociationProfile> { every { name } returns "Les Amis" })

        liftAlert().second.let {
            assertTrue(it.contains("la collecte des dons et la publication des campagnes sont rétablies"), it)
            assertTrue(it.contains("l'e-mail « La collecte de vos campagnes reprend » part à l'association"), it)
            assertFalse(it.contains("aucun e-mail"), it)
        }

        // The suspension e-mail had not left: neither e-mail leaves.
        every { noticeService.suspensionEmailSent(any()) } returns false
        liftAlert().second.let {
            assertTrue(it.contains("sont rétablies"), it)
            assertTrue(it.contains("l'e-mail de suspension n'était pas encore parti : il est annulé"), it)
            assertFalse(it.contains("part à l'association"), it)
        }

        // Still stopped for another reason: never « rétablies ».
        listOf(
            CollectionStopReason.MANDATE_REVOKED to "mandat de prélèvement révoqué",
            CollectionStopReason.COMPLIANCE_SUSPENDED to "association suspendue par la conformité",
        ).forEach { (reason, label) ->
            every { noticeService.stillStopped(associationId) } returns reason
            liftAlert().second.let {
                assertTrue(it.contains("la collecte des dons reste arrêtée ($label)"), it)
                assertTrue(it.contains("ne partira pas"), it)
                assertFalse(it.contains("rétablies"), it)
            }
        }
    }

    private fun mandate() = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = "qm-2",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-2", signedAt = Instant.parse("2027-01-28T00:00:00Z"), requestedBy = curatorId,
        requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président", authorised = true, requestedAt = now,
        requestedIp = "127.0.0.1", createdAt = now, updatedAt = now,
    )

    private fun takenUp(number: String, total: String) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 11),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal(total),
        status = BillingInvoiceStatus.NOTICE_DUE, qontoInvoiceNumber = number, createdAt = now, updatedAt = now,
    )

    @Test
    fun `mandate signed while suspended - alerted to finances with the invoices taken up and the next step, none when not suspended`() {
        val signed = mandate()
        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns null
        assertFalse(service.alertMandateSignedWhileSuspended(signed))
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }

        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns suspension(Instant.parse("2027-01-20T10:00:00Z"))
        every { profileRepository.findById(associationId) } returns Optional.of(mockk<AssociationProfile> { every { name } returns "Les Amis" })
        every { invoiceRepository.findByAssociationIdAndAnnouncedMandateIdOrderByPeriodMonthAsc(associationId, signed.id!!) } returns
            listOf(takenUp("F-2026-011", "96.00"), takenUp("F-2026-012", "1200.00"))
        val subject = slot<String>()
        val detail = slot<String>()
        every { alerts.reportForSubject(TechnicalAlertKind.BILLING_MANDATE_SIGNED_WHILE_SUSPENDED, capture(subject), capture(detail)) } returns Unit

        assertTrue(service.alertMandateSignedWhileSuspended(signed))

        assertEquals(
            "association Les Amis ($associationId), mandat de prélèvement ${signed.id} signé le 28/01/2027 pendant la suspension du 20/01/2027",
            subject.captured,
        )
        assertTrue(detail.captured.contains("factures reprises : n° F-2026-011 (montant TTC 96.00 EUR), n° F-2026-012 (montant TTC 1200.00 EUR)"), detail.captured)
        assertTrue(
            detail.captured.contains(
                "prochaine étape : la suspension reste en vigueur jusqu'au règlement des factures reprises ; le curateur décide de la lever ou non",
            ),
            detail.captured,
        )
        assertEquals(
            "Nouveau mandat de prélèvement signé pendant une suspension pour impayé",
            TechnicalAlertKind.BILLING_MANDATE_SIGNED_WHILE_SUSPENDED.title,
        )
        assertTrue(TechnicalAlertKind.BILLING_MANDATE_SIGNED_WHILE_SUSPENDED.finance)

        // Nothing taken up (a refund contested as unauthorized stays to pay by transfer): still alerted, without promising a debit.
        every { invoiceRepository.findByAssociationIdAndAnnouncedMandateIdOrderByPeriodMonthAsc(associationId, signed.id!!) } returns emptyList()
        assertTrue(service.alertMandateSignedWhileSuspended(signed))
        assertTrue(detail.captured.contains("aucune facture reprise sur ce mandat"), detail.captured)
        assertFalse(detail.captured.contains("prélevées"), detail.captured)
        assertTrue(detail.captured.contains("le curateur décide de la lever ou non"), detail.captured)
    }

    @Test
    fun `liftIfNothingDue - lifted, alerted to finances with the association, what happened and the next step`() {
        every { store.liftAutomatically(associationId, micros) } returns suspension(Instant.parse("2027-01-20T23:30:00Z"))
        every { profileRepository.findById(associationId) } returns Optional.of(mockk<AssociationProfile> { every { name } returns "Les Amis" })
        val subject = slot<String>()
        val detail = slot<String>()

        assertTrue(service.liftIfNothingDue(associationId))

        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_SUSPENSION_LIFTED, capture(subject), capture(detail)) }
        // Suspended at 00:30 in Paris on 21/01: the Paris day is named.
        assertEquals("association Les Amis ($associationId), suspension pour impayé du 21/01/2027 levée", subject.captured)
        assertTrue(detail.captured.contains("plus aucune facture due"))
        assertTrue(detail.captured.contains("prochaine étape"))
        assertTrue(TechnicalAlertKind.BILLING_SUSPENSION_LIFTED.finance)
    }

    @Test
    fun `liftIfNothingDue - nothing lifted, nothing alerted`() {
        every { store.liftAutomatically(associationId, micros) } returns null
        assertFalse(service.liftIfNothingDue(associationId))
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }
}
