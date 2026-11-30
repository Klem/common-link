package org.commonlink.dto

import org.commonlink.util.SortKey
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
