package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.User
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UnprocessableEntityException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.commonlink.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [BillingSuspensionService] (billing sprint part 2, point 4, F9), every collaborator mocked: the reason checked and
 * trimmed before the store (rule 8, same limits as the request), the instant passed to the store, the state returned to
 * the curator card, and the automatic lifting of the debit pass with its alert to finances@.
 */
class BillingSuspensionServiceTest {

    private val store = mockk<BillingSuspensionStore>()
    private val suspensionRepository = mockk<BillingSuspensionRepository>()
    private val profileRepository = mockk<AssociationProfileRepository> { every { existsById(any()) } returns true }
    private val userRepository = mockk<UserRepository>()
    private val transferDueReader = mockk<BillingTransferDueReader> { every { hasInvoiceToPayByTransfer(any()) } returns true }
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    /** 01/02/2027, 10:00:00.123456789 in Paris. */
    private val now = Instant.parse("2027-02-01T09:00:00.123456789Z")
    private val service = BillingSuspensionService(store, suspensionRepository, profileRepository, userRepository, transferDueReader, alerts)
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private val associationId = UUID.randomUUID()
    private val curatorId = UUID.randomUUID()
    private val micros = Instant.parse("2027-02-01T09:00:00.123456Z")

    private fun suspension(suspendedAt: Instant = micros) =
        BillingSuspension(associationId = associationId, suspendedAt = suspendedAt, suspendedBy = curatorId, reason = "Impayé")

    private fun curator() = mockk<User> { every { email } returns "curator@commonlink.org" }

    @Test
    fun `suspend - the reason trimmed and the instant at the microsecond go to the store, the state comes back`() {
        val at = slot<Instant>()
        every { store.suspend(associationId, curatorId, "Facture impayée", capture(at)) } returns suspension()
        every { userRepository.findById(curatorId) } returns Optional.of(curator())

        val state = service.suspend(associationId, "  Facture impayée  ", curatorId)

        assertEquals(micros, at.captured)
        assertTrue(state.suspended)
        assertEquals(micros, state.suspendedAt)
        assertEquals("curator@commonlink.org", state.suspendedByEmail)
        assertEquals("Impayé", state.reason)
        assertTrue(state.hasInvoiceToPayByTransfer)
    }

    @Test
    fun `suspend and lift - 422 for a blank or too long reason, the store never called`() {
        val tooLong = "x".repeat(BillingSuspensionService.REASON_MAX_LENGTH + 1)
        listOf("", "   ", tooLong).forEach { reason ->
            assertThrows<UnprocessableEntityException> { service.suspend(associationId, reason, curatorId) }
            assertThrows<UnprocessableEntityException> { service.lift(associationId, reason, curatorId) }
        }
        verify(exactly = 0) { store.suspend(any(), any(), any(), any()) }
        verify(exactly = 0) { store.liftManually(any(), any(), any(), any()) }
    }

    @Test
    fun `lift - the reason trimmed goes to the store, the state returned is not suspended`() {
        every { store.liftManually(associationId, curatorId, "Échéancier", micros) } returns suspension()

        val state = service.lift(associationId, " Échéancier ", curatorId)

        assertFalse(state.suspended)
        assertNull(state.suspendedAt)
        assertNull(state.reason)
        assertNull(state.suspendedByEmail)
    }

    @Test
    fun `state - the suspension in force, none, and 404 for an unknown association`() {
        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns suspension()
        every { userRepository.findById(curatorId) } returns Optional.empty()
        val suspended = service.state(associationId)
        assertTrue(suspended.suspended)
        assertNull(suspended.suspendedByEmail)

        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns null
        every { transferDueReader.hasInvoiceToPayByTransfer(associationId) } returns false
        val none = service.state(associationId)
        assertFalse(none.suspended)
        assertFalse(none.hasInvoiceToPayByTransfer)

        every { profileRepository.existsById(associationId) } returns false
        assertThrows<NotFoundException> { service.state(associationId) }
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
        assertTrue(detail.captured.contains("plus aucune facture « à régler par virement »"))
        assertTrue(detail.captured.contains("prochaine étape"))
        assertTrue(detail.captured.contains("aucun e-mail n'est envoyé à l'association"))
        assertTrue(TechnicalAlertKind.BILLING_SUSPENSION_LIFTED.finance)
    }

    @Test
    fun `liftIfNothingDue - nothing lifted, nothing alerted`() {
        every { store.liftAutomatically(associationId, micros) } returns null
        assertFalse(service.liftIfNothingDue(associationId))
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }
}
