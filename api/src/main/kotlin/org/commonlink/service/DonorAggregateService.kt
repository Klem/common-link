package org.commonlink.service

import org.commonlink.dto.CampaignDonorDto
import org.commonlink.dto.CampaignDonorSort
import org.commonlink.dto.DonationDto
import org.commonlink.dto.toDto
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DonationRepository
import org.commonlink.util.PageParams
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Read-only service exposing per-campaign donor aggregates and donation history.
 *
 * Anonymity rule ([DonorDisplayName.forAssociation]): when [org.commonlink.entity.DonorProfile.anonymous] is true the
 * donor's [org.commonlink.entity.DonorProfile.displayName] is replaced with "Anonyme" in all responses.
 * The donorId (UUID) and providerRef (on-chain proof) are always returned.
 */
@Service
class DonorAggregateService(
    private val donationRepository: DonationRepository,
    private val campaignRepository: CampaignRepository,
    private val associationProfileRepository: AssociationProfileRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Largest page of [listDonors] (the Donors tab asks for 12). */
        const val MAX_PAGE_SIZE = 100
    }

    /**
     * Returns a page of donor aggregates for [campaignId].
     *
     * [sort]: [CampaignDonorSort.AMOUNT] (total), [CampaignDonorSort.DATE] (lastDonationAt), [CampaignDonorSort.NAME]
     * (display name as shown to the association — anonymous donors sort as "Anonyme") or [CampaignDonorSort.COUNT]
     * (txCount), in [direction]; the controller parses both with [org.commonlink.util.SortParams] (unknown value → 400).
     * Ties are broken by donorId so pagination stays stable.
     * [search] filters by donor display name; anonymous donors are excluded from search results.
     *
     * @throws IllegalArgumentException (400) if [page] < 0 or [size] is outside 1..[MAX_PAGE_SIZE]
     *   ([org.commonlink.util.PageParams]).
     * @throws NotFoundException if [campaignId] does not belong to [associationId].
     */
    fun listDonors(
        campaignId: UUID,
        userId: UUID,
        search: String?,
        sort: CampaignDonorSort,
        direction: Sort.Direction,
        page: Int,
        size: Int,
    ): Page<CampaignDonorDto> {
        PageParams.requirePage(page, size, MAX_PAGE_SIZE)
        val associationId = resolveAssociationId(userId)
        assertCampaignOwnership(campaignId, associationId)

        val pageable = PageRequest.of(page, size, donorSort(sort, direction))

        val rows = if (!search.isNullOrBlank()) {
            donationRepository.findDonorAggregatesByCampaignIdAndSearch(campaignId, search.trim(), pageable)
        } else {
            donationRepository.findDonorAggregatesByCampaignId(campaignId, pageable)
        }

        return rows.map { row ->
            CampaignDonorDto(
                donorId       = row.getDonorId(),
                displayName   = DonorDisplayName.forAssociation(row.getDisplayName(), row.getAnonymous()),
                totalAmount   = row.getTotalAmount(),
                txCount       = row.getTxCount(),
                lastDonationAt = row.getLastDonationAt(),
            )
        }
    }

    /**
     * Returns a page of donations made by [donorId] on [campaignId], newest first.
     *
     * @throws NotFoundException if [campaignId] does not belong to [associationId].
     */
    fun listDonorDonations(
        campaignId: UUID,
        donorId: UUID,
        userId: UUID,
        page: Int,
        size: Int,
    ): Page<DonationDto> {
        val associationId = resolveAssociationId(userId)
        assertCampaignOwnership(campaignId, associationId)
        val pageable = PageRequest.of(page, size)
        return donationRepository.findByDonorIdAndCampaignId(donorId, campaignId, pageable).map { it.toDto() }
    }

    /**
     * Returns a single donation scoped to [campaignId].
     *
     * @throws NotFoundException if [donationId] does not exist or does not belong to [campaignId] / [associationId].
     */
    fun getDonation(campaignId: UUID, donationId: UUID, userId: UUID): DonationDto {
        val associationId = resolveAssociationId(userId)
        assertCampaignOwnership(campaignId, associationId)
        val donation = donationRepository.findById(donationId)
            .orElseThrow { NotFoundException("Donation not found: $donationId") }
        if (donation.campaign.id != campaignId) throw NotFoundException("Donation not found: $donationId")
        return donation.toDto()
    }

    /** Maps [sort]/[direction] to a DB sort on the aggregate query aliases, donorId as tiebreaker. */
    private fun donorSort(sort: CampaignDonorSort, direction: Sort.Direction): Sort {
        val property = when (sort) {
            CampaignDonorSort.DATE   -> "lastDonationAt"
            CampaignDonorSort.NAME   -> "sortName"
            CampaignDonorSort.COUNT  -> "txCount"
            CampaignDonorSort.AMOUNT -> "totalAmount"
        }
        return Sort.by(direction, property).and(Sort.by(Sort.Direction.ASC, "donorId"))
    }

    private fun assertCampaignOwnership(campaignId: UUID, associationId: UUID) {
        val campaign = campaignRepository.findById(campaignId)
            .orElseThrow { NotFoundException("Campaign not found: $campaignId") }
        if (campaign.association.id != associationId) throw NotFoundException("Campaign not found: $campaignId")
        log.debug("Ownership verified: campaign {} → association {}", campaignId, associationId)
    }

    private fun resolveAssociationId(userId: UUID): UUID =
        associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
            .id!!
}
