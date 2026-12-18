package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.dto.DirectDebitMandateRevocationBlocker
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.CampaignStatus
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.CampaignRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * [DirectDebitMandateRevocationGuard] on mocks: a published, paused or reverting campaign blocks first, then an invoice
 * not paid or a donation still to bill; nothing → no blocker.
 */
class DirectDebitMandateRevocationGuardTest {

    private val campaignRepository = mockk<CampaignRepository>()
    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val monthlyInvoiceService = mockk<MonthlyInvoiceService>()
    private val guard = DirectDebitMandateRevocationGuard(campaignRepository, invoiceRepository, monthlyInvoiceService)
    private val associationId = UUID.randomUUID()
    private val published = setOf(CampaignStatus.LIVE, CampaignStatus.PAUSED, CampaignStatus.REVERT_REQUESTED)

    @BeforeEach
    fun setUp() {
        every { campaignRepository.existsByAssociationIdAndStatusIn(associationId, published) } returns false
        every { invoiceRepository.existsByAssociationIdAndStatusNot(associationId, BillingInvoiceStatus.PAID) } returns false
        every { monthlyInvoiceService.hasDonationsToBill(associationId) } returns false
    }

    @Test
    fun `nothing published nor due - no blocker`() {
        assertNull(guard.blockerOf(associationId))
    }

    @Test
    fun `a published, paused or reverting campaign blocks first, nothing else read`() {
        every { campaignRepository.existsByAssociationIdAndStatusIn(associationId, published) } returns true
        every { invoiceRepository.existsByAssociationIdAndStatusNot(associationId, BillingInvoiceStatus.PAID) } returns true

        assertEquals(DirectDebitMandateRevocationBlocker.CAMPAIGN, guard.blockerOf(associationId))
        verify(exactly = 0) { invoiceRepository.existsByAssociationIdAndStatusNot(any(), any()) }
    }

    @Test
    fun `an invoice not paid, or a donation still to bill, blocks as INVOICE`() {
        every { invoiceRepository.existsByAssociationIdAndStatusNot(associationId, BillingInvoiceStatus.PAID) } returns true
        assertEquals(DirectDebitMandateRevocationBlocker.INVOICE, guard.blockerOf(associationId))

        every { invoiceRepository.existsByAssociationIdAndStatusNot(associationId, BillingInvoiceStatus.PAID) } returns false
        every { monthlyInvoiceService.hasDonationsToBill(associationId) } returns true
        assertEquals(DirectDebitMandateRevocationBlocker.INVOICE, guard.blockerOf(associationId))
    }
}
