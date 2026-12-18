package org.commonlink.service

import org.commonlink.dto.DirectDebitMandateRevocationBlocker
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.CampaignStatus
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.CampaignRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * What keeps an association from revoking its signed SEPA direct debit mandate (billing sprint F6 bis, decision 12 of
 * billing part 2): a campaign published or paused, or something still to pay. Database reads only, never a call to Qonto.
 * Read by the revocation ([DirectDebitMandateService.revoke], refused with a coded 409) and by the "Mandat de
 * prélèvement" tab ([DirectDebitMandateStandingService.stateFor], which hides the button).
 *
 * - **Campaign**: one of the association's campaigns is `LIVE`, `PAUSED` or `REVERT_REQUESTED` ([PUBLISHED]).
 * - **Invoice**: one of its invoices is not `PAID` (whatever its other status), or a donation collected and not billed
 *   yet would be taken by a coming pass of the 1st ([MonthlyInvoiceService.hasDonationsToBill]; donations below the
 *   F3 floor, never billed automatically, do not count).
 */
@Service
class DirectDebitMandateRevocationGuard(
    private val campaignRepository: CampaignRepository,
    private val invoiceRepository: BillingInvoiceRepository,
    private val monthlyInvoiceService: MonthlyInvoiceService,
) {
    companion object {
        /** Campaign statuses that keep the mandate in force: published, paused, or waiting for a revert to draft. */
        val PUBLISHED = setOf(CampaignStatus.LIVE, CampaignStatus.PAUSED, CampaignStatus.REVERT_REQUESTED)
    }

    /**
     * What keeps association [associationId] from revoking its mandate, the campaign first; null when nothing does.
     */
    @Transactional(readOnly = true)
    fun blockerOf(associationId: UUID): DirectDebitMandateRevocationBlocker? = when {
        campaignRepository.existsByAssociationIdAndStatusIn(associationId, PUBLISHED) -> DirectDebitMandateRevocationBlocker.CAMPAIGN
        invoiceRepository.existsByAssociationIdAndStatusNot(associationId, BillingInvoiceStatus.PAID) ||
            monthlyInvoiceService.hasDonationsToBill(associationId) -> DirectDebitMandateRevocationBlocker.INVOICE
        else -> null
    }
}
