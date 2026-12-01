package org.commonlink.dto

import org.commonlink.util.SortKey
import org.springframework.data.domain.Page
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Aggregated view of a donor's contributions to a single campaign.
 *
 * [displayName] is already masked by the service: anonymous donors are presented as "Anonyme".
 * [donorId] is always present (UUID is not PII) to support detail deep-links from the frontend.
 */
data class CampaignDonorDto(
    val donorId: UUID,
    val displayName: String,
    val totalAmount: BigDecimal,
    val txCount: Long,
    val lastDonationAt: Instant?,
)

/**
 * Response of `GET /api/campaigns/{campaignId}/donors`: one page of donor aggregates (same fields as [PageResponse],
 * flat, so the front keeps reading it as a page) plus a campaign-wide statistic of the Donors tab.
 *
 * @property averageAmount « Don moyen » of the Donors tab: average **per donor** of the total each donor gave to the
 *   campaign (sum of the confirmed donations / number of distinct donors), two decimals, rounded half-up. Computed on
 *   every donor of the campaign, independently of the page, the sort and the name search; anonymous donors count (an
 *   amount reveals no name). Null when the campaign has no confirmed donation.
 */
data class CampaignDonorListResponse(
    val content: List<CampaignDonorDto>,
    val totalElements: Long,
    val totalPages: Int,
    val number: Int,
    val size: Int,
    val first: Boolean,
    val last: Boolean,
    val averageAmount: BigDecimal?,
) {
    companion object {
        /** [page] flattened with the campaign-wide [averageAmount]. */
        fun of(page: Page<CampaignDonorDto>, averageAmount: BigDecimal?) = CampaignDonorListResponse(
            content = page.content,
            totalElements = page.totalElements,
            totalPages = page.totalPages,
            number = page.number,
            size = page.size,
            first = page.isFirst,
            last = page.isLast,
            averageAmount = averageAmount,
        )
    }
}

/**
 * Sortable columns of a campaign's Donors tab (`sort` query parameter of `GET /api/campaigns/{campaignId}/donors`).
 * The enum is the whitelist, parsed by [org.commonlink.util.SortParams.key] (anything else → 400); the service maps
 * each entry to a property of the donor aggregate query.
 *
 * @property param Value of the `sort` query parameter (lowercase, like the other sortable endpoints).
 */
enum class CampaignDonorSort(override val param: String) : SortKey {
    /** Total confirmed amount of the donor on the campaign (default). */
    AMOUNT("amount"),

    /** Last confirmed donation instant. */
    DATE("date"),

    /** Display name as shown (« Anonyme » for an anonymous donor). */
    NAME("name"),

    /** Number of confirmed donations. */
    COUNT("count"),
}
