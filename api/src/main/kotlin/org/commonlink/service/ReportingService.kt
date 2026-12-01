package org.commonlink.service

import org.commonlink.dto.BudgetVarianceDto
import org.commonlink.dto.SectionVarianceDto
import org.commonlink.dto.TotalsVarianceDto
import org.commonlink.entity.BudgetSide
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignBudgetSectionRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DonationRepository
import org.commonlink.repository.PayoutRepository
import org.commonlink.security.DonorReadScope
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.util.UUID

/**
 * Computes budget variance (prévu vs réalisé) for a campaign.
 *
 * An operation counts under the section whose code its account starts with, longest code first
 * ([BudgetSectionMatcher]): payout "606-mat" → section "60"; donation "7541" → section "75" or "754".
 * Only CONFIRMED payouts and donations with confirmedAt != null count as réalisé.
 */
@Service
class ReportingService(
    private val campaignRepository: CampaignRepository,
    private val associationProfileRepository: AssociationProfileRepository,
    private val sectionRepository: CampaignBudgetSectionRepository,
    private val payoutRepository: PayoutRepository,
    private val donationRepository: DonationRepository,
    private val donorReadScope: DonorReadScope,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Returns the budget variance report for [campaignId] — association-owned path.
     *
     * @throws UserNotFoundException if [userId] does not match an association profile.
     * @throws NotFoundException if [campaignId] does not exist or does not belong to the association.
     */
    fun getVariance(campaignId: UUID, userId: UUID): BudgetVarianceDto {
        val associationId = resolveAssociationId(userId)
        assertCampaignOwnership(campaignId, associationId)
        return computeVariance(campaignId)
    }

    /**
     * Donor-scoped variant of [getVariance]: same computation, donor read-scope instead of
     * association ownership. Used by the donor-facing "bilan de campagne" (see
     * [DonorCampaignReportService]).
     *
     * @throws org.springframework.security.access.AccessDeniedException if [donorId] has no
     *   confirmed donation on [campaignId].
     */
    fun getVarianceForDonor(campaignId: UUID, donorId: UUID): BudgetVarianceDto {
        donorReadScope.assertHasDonatedTo(donorId, campaignId)
        return computeVariance(campaignId)
    }

    private fun computeVariance(campaignId: UUID): BudgetVarianceDto {
        val sections = sectionRepository.findAllWithItemsByCampaignId(campaignId)

        // section code → realised amount (payouts: "606-mat" → "60"; donations: "7541" → "75")
        val actualCharges = buildActualMap(
            payoutRepository.sumConfirmedAmountsByCampaignIdGroupedByTypeCode(campaignId),
            sections.filter { it.side == BudgetSide.EXPENSE }.map { it.code },
        )
        val actualProduits = buildActualMap(
            donationRepository.sumConfirmedAmountsByCampaignIdGroupedByTypeCode(campaignId),
            sections.filter { it.side == BudgetSide.REVENUE }.map { it.code },
        )

        val chargeSections = sections
            .filter { it.side == BudgetSide.EXPENSE }
            .map { sec ->
                val planned = sec.items.sumOf { it.amount }
                val actual = actualCharges.getOrDefault(sec.code, BigDecimal.ZERO)
                SectionVarianceDto(
                    sectionCode = sec.code,
                    sectionName = sec.name,
                    planned = planned,
                    actual = actual,
                    variance = actual - planned,
                )
            }

        val produitSections = sections
            .filter { it.side == BudgetSide.REVENUE }
            .map { sec ->
                val planned = sec.items.sumOf { it.amount }
                val actual = actualProduits.getOrDefault(sec.code, BigDecimal.ZERO)
                SectionVarianceDto(
                    sectionCode = sec.code,
                    sectionName = sec.name,
                    planned = planned,
                    actual = actual,
                    variance = actual - planned,
                )
            }

        val totals = TotalsVarianceDto(
            totalPlannedCharges = chargeSections.sumOf { it.planned },
            totalActualCharges = chargeSections.sumOf { it.actual },
            totalPlannedProduits = produitSections.sumOf { it.planned },
            totalActualProduits = produitSections.sumOf { it.actual },
        )

        log.debug(
            "Budget variance computed for campaign={}: {} charge sections, {} produit sections",
            campaignId, chargeSections.size, produitSections.size,
        )
        return BudgetVarianceDto(charges = chargeSections, produits = produitSections, totals = totals)
    }

    /**
     * Sums a grouped query result (typeCode, sum) per budget section, the section of each typeCode
     * being resolved by [BudgetSectionMatcher] among [sectionCodes]. A typeCode matching no section
     * is left out: it has no line in the variance report.
     */
    private fun buildActualMap(rows: List<Array<Any>>, sectionCodes: List<String>): Map<String, BigDecimal> {
        val totals = mutableMapOf<String, BigDecimal>()
        rows.forEach { row ->
            val section = BudgetSectionMatcher.sectionFor(row[0] as String, sectionCodes) ?: return@forEach
            val amount = (row[1] as Number).let { BigDecimal(it.toString()) }
            totals.merge(section, amount, BigDecimal::add)
        }
        return totals
    }

    private fun resolveAssociationId(userId: UUID): UUID =
        associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("User $userId not found") }
            .id!!

    private fun assertCampaignOwnership(campaignId: UUID, associationId: UUID) {
        campaignRepository.findById(campaignId)
            .filter { it.association.id == associationId }
            .orElseThrow { NotFoundException("Campaign $campaignId not found") }
    }
}
