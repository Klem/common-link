package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.dto.DirectDebitMandateRevocationBlocker
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Optional
import java.util.UUID

/**
 * The automatic end of a signed mandate ([DirectDebitMandateEndService], billing sprint F6 bis, plan G), every
 * collaborator mocked: which mandates end, the reason sent to Qonto, a refusal alerted. On PostgreSQL:
 * [org.commonlink.repository.BillingDebitPostgresTest].
 */
class DirectDebitMandateEndServiceTest {

    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val campaignRepository = mockk<CampaignRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val guard = mockk<DirectDebitMandateRevocationGuard>()
    private val mandateService = mockk<DirectDebitMandateService>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    private val now = Instant.parse("2027-03-08T09:00:00Z")
    private val inFlight = listOf(DirectDebitMandateStatus.REQUESTED, DirectDebitMandateStatus.PENDING_SIGNATURE)

    private fun mandate(associationId: UUID = UUID.randomUUID()) = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = "qm-1",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = now, requestedBy = UUID.randomUUID(),
        requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président", authorised = true, requestedAt = now,
        requestedIp = "127.0.0.1", createdAt = now, updatedAt = now,
    )

    private fun service() = DirectDebitMandateEndService(mandateRepository, campaignRepository, profileRepository, guard, mandateService, alerts)

    /** The association of [mandate]: [closed] campaign, [pending] request, [blocker] keeping the mandate. */
    private fun association(
        mandate: DirectDebitMandate,
        closed: Boolean = true,
        pending: Boolean = false,
        blocker: DirectDebitMandateRevocationBlocker? = null,
    ) {
        val id = mandate.associationId
        every { campaignRepository.existsByAssociationIdAndStatusIn(id, DirectDebitMandateEndService.CLOSED) } returns closed
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(id, inFlight) } returns if (pending) mandate(id) else null
        every { guard.blockerOf(id) } returns blocker
    }

    @Test
    fun `selection - campaign closed, nothing due, no request pending - only that mandate ends`() {
        val ends = mandate()
        val neverPublished = mandate()
        val campaignLive = mandate()
        val invoiceDue = mandate()
        val accountChange = mandate()
        every { mandateRepository.findApproved() } returns listOf(ends, neverPublished, campaignLive, invoiceDue, accountChange)
        association(ends)
        association(neverPublished, closed = false)
        association(campaignLive, blocker = DirectDebitMandateRevocationBlocker.CAMPAIGN)
        association(invoiceDue, blocker = DirectDebitMandateRevocationBlocker.INVOICE)
        association(accountChange, pending = true)

        assertEquals(listOf(ends.id), service().findToEnd().map { it.id })
    }

    @Test
    fun `end - canceled at Qonto as AUTOMATIC_END, no alert`() {
        val mandate = mandate()
        every { mandateService.cancel(mandate.id!!, DirectDebitMandateEndReason.AUTOMATIC_END) } returns
            DirectDebitMandateTransition(mandate.id!!, DirectDebitMandateStatus.APPROVED, DirectDebitMandateStatus.CANCELED)

        assertTrue(service().end(mandate))

        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `end - Qonto refuses - alerted, retried at the next pass`() {
        val mandate = mandate()
        every { profileRepository.findById(mandate.associationId) } returns Optional.empty()
        every { mandateService.cancel(mandate.id!!, DirectDebitMandateEndReason.AUTOMATIC_END) } throws
            DirectDebitMandateNotCancelableException("debit being processed")

        assertFalse(service().end(mandate))

        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, any(), any()) }
    }

    @Test
    fun `end - Qonto does not answer, or still shows the mandate in force - alerted`() {
        val unanswered = mandate()
        val inForce = mandate()
        every { profileRepository.findById(any()) } returns Optional.empty()
        every { mandateService.cancel(unanswered.id!!, DirectDebitMandateEndReason.AUTOMATIC_END) } throws
            DirectDebitMandateUpstreamException("timeout")
        every { mandateService.cancel(inForce.id!!, DirectDebitMandateEndReason.AUTOMATIC_END) } returns
            DirectDebitMandateTransition(inForce.id!!, DirectDebitMandateStatus.APPROVED, DirectDebitMandateStatus.APPROVED)

        assertFalse(service().end(unanswered))
        assertFalse(service().end(inForce))

        verify(exactly = 2) { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, any(), any()) }
    }
}
