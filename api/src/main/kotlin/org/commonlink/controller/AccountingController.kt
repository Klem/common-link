package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.commonlink.dto.AccountingCategoryDto
import org.commonlink.dto.AccountingChartDto
import org.commonlink.dto.AccountingEntriesDto
import org.commonlink.dto.AccountingSummaryDto
import org.commonlink.dto.toDto
import org.commonlink.service.accounting.AccountingCategoryResolver
import org.commonlink.service.accounting.AccountingChartScale
import org.commonlink.service.accounting.AccountingDirectionFilter
import org.commonlink.service.accounting.AccountingEntriesQuery
import org.commonlink.service.accounting.AccountingOperationService
import org.commonlink.service.accounting.AccountingSortKey
import org.commonlink.util.SortParams
import org.springframework.data.domain.Sort
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

/**
 * Read side of the accounting page (« Comptabilité ») of the authenticated association: summary, operations table and
 * chart (accounting-export sprint, EXP-3), plus the reference table of accounting categories suggested by the budget
 * editor. `ROLE_ASSOCIATION` only, enforced by the `/api/association` path matcher in
 * [org.commonlink.security.SecurityConfig]; every read is scoped to the caller's association (a campaign of another
 * association answers 404), except `/categories`, which is the same for every association.
 *
 * Parameter errors follow the project convention: an unparseable value (unknown enum, malformed date or UUID) → 400;
 * the sort and paging parameters (`sort`, `direction`, `offset`, `limit`) follow the rule of every sorted list
 * endpoint (D1, [SortParams] / [org.commonlink.util.PageParams]): any invalid value → 400; a well-formed but invalid
 * filter (from after to, search text too long, chart window too long) → 422.
 * Dates are Europe/Paris days, bounds inclusive.
 */
@RestController
@RequestMapping("/api/association/accounting")
@Tag(name = "Association · Accounting", description = "Accounting page: operations, summary, chart, custom export formats and accounting categories")
class AccountingController(
    private val accountingService: AccountingOperationService,
    private val categoryResolver: AccountingCategoryResolver,
) {

    /** Header of the accounting page; see [AccountingOperationService.summary]. */
    @GetMapping("/summary")
    @Operation(
        summary = "Accounting summary",
        description = "New operations since the last reference export (receipts and expenses never contained in a " +
            "reference export, every campaign), latest reference export, whether any export exists, total number of " +
            "operations, day of the oldest one and the number of operations per BasiCompta file.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Summary",
            content = [Content(schema = Schema(implementation = AccountingSummaryDto::class))],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for the user", content = [Content()]),
    )
    fun summary(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<AccountingSummaryDto> =
        ResponseEntity.ok(accountingService.summary(userId(principal)).toDto())

    /** One page of the operations table; see [AccountingOperationService.entries]. */
    @GetMapping("/entries")
    @Operation(
        summary = "Accounting operations",
        description = "Confirmed donations and confirmed payouts of the association, filtered by campaign and period, " +
            "then by type (IN receipts / OUT expenses) and search text (label, donor/payee, campaign, proof " +
            "reference; case- and accent-insensitive), sorted on the whole filtered set, then sliced by offset/limit. " +
            "sort = date (default) | op | type | amount; direction = asc | desc (default: desc for date and amount, " +
            "asc for op and type). Ties are ordered newest first. `counts` covers the campaign and period only " +
            "(neither type nor search).",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Page of operations",
            content = [Content(schema = Schema(implementation = AccountingEntriesDto::class))],
        ),
        ApiResponse(
            responseCode = "400",
            description = "Unparseable parameter (type, date, UUID), unknown sort or direction, offset < 0 or limit " +
                "outside 1..100",
            content = [Content()],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Campaign not found in the association", content = [Content()]),
        ApiResponse(
            responseCode = "422",
            description = "from after to, or q longer than 200 characters",
            content = [Content()],
        ),
    )
    fun entries(
        @AuthenticationPrincipal principal: UserDetails,
        @RequestParam(required = false) @Parameter(description = "One campaign of the association; all when absent")
        campaignId: UUID?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        @Parameter(description = "First day, inclusive (Europe/Paris)")
        from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        @Parameter(description = "Last day, inclusive (Europe/Paris)")
        to: LocalDate?,
        @RequestParam(defaultValue = "ALL")
        @Parameter(
            description = "Receipts (IN), expenses (OUT) or both (ALL); case-insensitive",
            schema = Schema(allowableValues = ["ALL", "IN", "OUT"]),
        )
        type: String,
        @RequestParam(required = false) @Parameter(description = "Search text, case- and accent-insensitive")
        q: String?,
        @RequestParam(defaultValue = "date")
        @Parameter(
            description = "Column to sort on (case-insensitive)",
            schema = Schema(allowableValues = ["date", "op", "type", "amount"]),
        )
        sort: String,
        @RequestParam(required = false)
        @Parameter(
            description = "Sort direction (case-insensitive); default desc for date and amount, asc for op and type",
            schema = Schema(allowableValues = ["asc", "desc"]),
        )
        direction: String?,
        @RequestParam(defaultValue = "0") @Parameter(description = "Operations to skip, ≥ 0")
        offset: Int,
        @RequestParam(defaultValue = "${AccountingOperationService.DEFAULT_LIMIT}")
        @Parameter(description = "Page size, 1..100")
        limit: Int,
    ): ResponseEntity<AccountingEntriesDto> {
        val query = AccountingEntriesQuery(
            campaignId = campaignId,
            from = from,
            to = to,
            direction = AccountingDirectionFilter.fromParam(type),
            query = q,
            sort = SortParams.key<AccountingSortKey>(sort),
            descending = direction?.let { SortParams.direction(it) == Sort.Direction.DESC },
            offset = offset,
            limit = limit,
        )
        return ResponseEntity.ok(accountingService.entries(userId(principal), query).toDto())
    }

    /** Bars of the accounting chart; see [AccountingOperationService.chart]. */
    @GetMapping("/chart")
    @Operation(
        summary = "Accounting chart",
        description = "Receipts and expenses summed per Europe/Paris day (scale week or month) or per calendar month " +
            "(scale year) over [from, to], one bar per day or month, zero when empty.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Bars",
            content = [Content(schema = Schema(implementation = AccountingChartDto::class))],
        ),
        ApiResponse(responseCode = "400", description = "Missing or unparseable parameter", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Campaign not found in the association", content = [Content()]),
        ApiResponse(responseCode = "422", description = "from after to, or window longer than 366 days", content = [Content()]),
    )
    fun chart(
        @AuthenticationPrincipal principal: UserDetails,
        @RequestParam(required = false) @Parameter(description = "One campaign of the association; all when absent")
        campaignId: UUID?,
        @RequestParam @Parameter(schema = Schema(allowableValues = ["week", "month", "year"]))
        scale: String,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        @Parameter(description = "First day, inclusive (Europe/Paris)")
        from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        @Parameter(description = "Last day, inclusive (Europe/Paris)")
        to: LocalDate,
    ): ResponseEntity<AccountingChartDto> {
        val bars = accountingService.chart(userId(principal), campaignId, AccountingChartScale.fromParam(scale), from, to)
        return ResponseEntity.ok(AccountingChartDto(bars.map { it.toDto() }))
    }

    /**
     * Accounts of the reference table of accounting categories, offered as suggestions when the association adds a
     * section to a campaign budget; see [AccountingCategoryResolver.categories]. The same for every association.
     */
    @GetMapping("/categories")
    @Operation(
        summary = "Accounting categories",
        description = "Every account of the hand-maintained reference table (PCG and ANC 2018-06), sorted by code, " +
            "with its official label and its plain category (category label, else official label).",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Accounts",
            content = [Content(array = ArraySchema(schema = Schema(implementation = AccountingCategoryDto::class)))],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
    )
    fun categories(): ResponseEntity<List<AccountingCategoryDto>> =
        ResponseEntity.ok(categoryResolver.categories().map { it.toDto() })

    /** The caller's User id (`principal.username`); the service resolves the association profile from it. */
    private fun userId(principal: UserDetails): UUID = UUID.fromString(principal.username)
}
