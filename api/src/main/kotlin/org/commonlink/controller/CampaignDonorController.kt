package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.commonlink.dto.CampaignDonorDto
import org.commonlink.dto.CampaignDonorSort
import org.commonlink.dto.DonationDto
import org.commonlink.service.DonorAggregateService
import org.commonlink.dto.PageResponse
import org.commonlink.dto.toPageResponse
import org.commonlink.util.SortParams
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/campaigns/{campaignId}")
@Tag(name = "Campaign Donors", description = "Per-campaign donor aggregates and donation history")
class CampaignDonorController(private val donorAggregateService: DonorAggregateService) {

    /**
     * Donor aggregates of a campaign, sorted server-side on the whole set before paging; see
     * [DonorAggregateService.listDonors]. [sort] and [direction] are parsed against a whitelist ([SortParams]) and
     * [page]/[size] bounded: any other value → 400, like every sorted list endpoint.
     */
    @GetMapping("/donors")
    @Operation(
        summary = "List donors",
        description = "Returns a paginated list of donor aggregates for a campaign. " +
            "Anonymous donors appear as 'Anonyme' and are excluded from name search. Sorted on the whole set before " +
            "paging, ties broken by donor id: sort = amount (default) | date | name | count; direction = asc | " +
            "desc (default). Page size max ${DonorAggregateService.MAX_PAGE_SIZE}.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Donor list returned", content = [Content()]),
        ApiResponse(
            responseCode = "400", description = "Unknown sort or direction, page < 0 or size outside 1..100",
            content = [Content()],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Campaign not found", content = [Content()]),
    )
    fun listDonors(
        @PathVariable campaignId: UUID,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        @RequestParam(required = false) search: String?,
        @Parameter(
            description = "Column to sort on (case-insensitive)",
            schema = Schema(allowableValues = ["amount", "date", "name", "count"], defaultValue = "amount"),
        )
        @RequestParam(defaultValue = "amount") sort: String,
        @Parameter(
            description = "Sort direction (case-insensitive)",
            schema = Schema(allowableValues = ["asc", "desc"], defaultValue = "desc"),
        )
        @RequestParam(defaultValue = "desc") direction: String,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PageResponse<CampaignDonorDto>> {
        val associationId = UUID.fromString(principal.username)
        return ResponseEntity.ok(
            donorAggregateService.listDonors(
                campaignId, associationId, search,
                SortParams.key<CampaignDonorSort>(sort), SortParams.direction(direction), page, size,
            ).toPageResponse(),
        )
    }

    @GetMapping("/donors/{donorId}/donations")
    @Operation(
        summary = "List donations by donor",
        description = "Returns a paginated list of donations made by a specific donor on the campaign, newest first.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Donation list returned", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Campaign not found", content = [Content()]),
    )
    fun listDonorDonations(
        @PathVariable campaignId: UUID,
        @PathVariable donorId: UUID,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PageResponse<DonationDto>> {
        val associationId = UUID.fromString(principal.username)
        return ResponseEntity.ok(
            donorAggregateService.listDonorDonations(campaignId, donorId, associationId, page, size).toPageResponse(),
        )
    }

    @GetMapping("/donations/{donationId}")
    @Operation(
        summary = "Get a donation",
        description = "Returns a single donation scoped to the campaign.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Donation returned", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Campaign or donation not found", content = [Content()]),
    )
    fun getDonation(
        @PathVariable campaignId: UUID,
        @PathVariable donationId: UUID,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<DonationDto> {
        val associationId = UUID.fromString(principal.username)
        return ResponseEntity.ok(donorAggregateService.getDonation(campaignId, donationId, associationId))
    }
}
