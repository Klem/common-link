package org.commonlink.service

import org.commonlink.dto.CampaignDonorDto
import org.commonlink.dto.CampaignDonorSort
import org.commonlink.dto.DonationDto
import org.commonlink.dto.toDto
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.entity.Campaign
import org.commonlink.repository.DonationRepository
import org.commonlink.service.accounting.CsvExportWriter
import org.commonlink.service.accounting.ExportCell
import org.commonlink.service.accounting.ExportFileNames
import org.commonlink.util.PageParams
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneId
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

        /** Header row of the donors CSV: the columns of the Donors tab table. */
        val CSV_HEADERS = listOf("Nom", "Montant (€)", "Transactions", "Dernier don")

        /** Separator of the donors CSV (French Excel reads `;` as a column break). */
        const val CSV_SEPARATOR = ";"

        /** Media type of the donors CSV. */
        const val CSV_CONTENT_TYPE = "text/csv;charset=UTF-8"

        /** Zone of the « Dernier don » day in the CSV, like every date shown to an association. */
        private val PARIS: ZoneId = ZoneId.of("Europe/Paris")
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

        return rows.map { it.toDto() }
    }

    /**
     * « Don moyen » of the campaign Donors tab: average **per donor** of what each donor gave to [campaignId], i.e. the
     * sum of the confirmed donations divided by the number of distinct donors (not the average donation), two decimals
     * rounded half-up. One SQL aggregate over every confirmed donation of the campaign, independent of the list page,
     * sort and name search; anonymous donors count (an amount reveals no name).
     *
     * @return null when the campaign has no confirmed donation.
     * @throws NotFoundException if [campaignId] does not belong to the association of [userId].
     */
    fun averageDonorAmount(campaignId: UUID, userId: UUID): BigDecimal? {
        assertCampaignOwnership(campaignId, resolveAssociationId(userId))
        val totals = donationRepository.findDonorTotalsByCampaignId(campaignId)
        val total = totals.getTotalAmount()
        val donorCount = totals.getDonorCount()
        if (donorCount == 0L || total == null) return null
        return total.divide(BigDecimal.valueOf(donorCount), 2, RoundingMode.HALF_UP)
    }

    /**
     * CSV of **every** donor of [campaignId] (all pages, no name search), in the order the Donors tab shows for
     * [sort]/[direction] (ties broken by donorId, as in [listDonors]). Same rows and same anonymity rule
     * ([DonorDisplayName.forAssociation]) as the list.
     *
     * Columns [CSV_HEADERS]: name as the association sees it, total amount (two decimals, decimal comma), number of
     * confirmed donations, day of the last donation (`dd/MM/yyyy`, Europe/Paris). File conventions of
     * [CsvExportWriter]: UTF-8 with BOM, [CSV_SEPARATOR], CRLF, every field quoted, names neutralised against formula
     * injection. Built in memory from one unpaged aggregate query (one row per donor): bounded by the donor count of a
     * single campaign.
     *
     * @return the file, named `donateurs-{campaign slug}.csv`; header row only when the campaign has no donor.
     * @throws NotFoundException if [campaignId] does not belong to the association of [userId].
     */
    fun exportDonorsCsv(
        campaignId: UUID,
        userId: UUID,
        sort: CampaignDonorSort,
        direction: Sort.Direction,
    ): CampaignDonorCsv {
        val associationId = resolveAssociationId(userId)
        val campaign = assertCampaignOwnership(campaignId, associationId)
        val donors = donationRepository
            .findDonorAggregatesByCampaignId(campaignId, Pageable.unpaged(donorSort(sort, direction)))
            .content
            .map { it.toDto() }

        val csv = StringBuilder(CsvExportWriter.BOM)
        csv.append(CsvExportWriter.line(CSV_HEADERS, CSV_SEPARATOR))
        donors.forEach { donor ->
            val cells = listOf(
                ExportCell.Text(donor.displayName),
                ExportCell.Amount(donor.totalAmount),
                ExportCell.Text(donor.txCount.toString()),
                donor.lastDonationAt?.let { ExportCell.Day(it.atZone(PARIS).toLocalDate()) } ?: ExportCell.Empty,
            )
            csv.append(CsvExportWriter.line(cells.map { CsvExportWriter.render(it) }, CSV_SEPARATOR))
        }
        log.info("Donors CSV exported: campaign {}, association {}, {} donors", campaignId, associationId, donors.size)
        return CampaignDonorCsv(
            fileName = "donateurs-${ExportFileNames.slug(campaign.name)}.csv",
            content = csv.toString().toByteArray(Charsets.UTF_8),
        )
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

    /** The donor of an aggregate row as the association sees it ([DonorDisplayName.forAssociation]). */
    private fun DonationRepository.DonorAggregateRow.toDto() = CampaignDonorDto(
        donorId        = getDonorId(),
        displayName    = DonorDisplayName.forAssociation(getDisplayName(), getAnonymous()),
        totalAmount    = getTotalAmount(),
        txCount        = getTxCount(),
        lastDonationAt = getLastDonationAt(),
    )

    /**
     * The campaign [campaignId] when it belongs to [associationId].
     *
     * @throws NotFoundException when it does not exist or belongs to another association.
     */
    private fun assertCampaignOwnership(campaignId: UUID, associationId: UUID): Campaign {
        val campaign = campaignRepository.findById(campaignId)
            .orElseThrow { NotFoundException("Campaign not found: $campaignId") }
        if (campaign.association.id != associationId) throw NotFoundException("Campaign not found: $campaignId")
        log.debug("Ownership verified: campaign {} → association {}", campaignId, associationId)
        return campaign
    }

    private fun resolveAssociationId(userId: UUID): UUID =
        associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
            .id!!
}

/**
 * Donors CSV of a campaign ([DonorAggregateService.exportDonorsCsv]).
 *
 * @property fileName Name of the downloaded file.
 * @property content UTF-8 bytes, BOM included.
 */
class CampaignDonorCsv(val fileName: String, val content: ByteArray)
