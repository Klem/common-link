package org.commonlink.dto

import com.fasterxml.jackson.annotation.JsonProperty
import io.swagger.v3.oas.annotations.media.Schema
import org.commonlink.entity.AccountingCategory
import org.commonlink.entity.AccountingOperationKind
import org.commonlink.repository.AccountingExportSummary
import org.commonlink.service.accounting.AccountingChartBar
import org.commonlink.service.accounting.AccountingDirection
import org.commonlink.service.accounting.AccountingEntries
import org.commonlink.service.accounting.AccountingOperation
import org.commonlink.service.accounting.AccountingSummary
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Latest baseline export (« dernier export ») of the accounting summary. */
@Schema(description = "Latest reference export of the association")
data class AccountingExportRefDto(
    val id: UUID,
    val createdAt: Instant,
    val operationCount: Int,
    val formatName: String,
    @field:Schema(description = "Name of the stored file, as a re-download delivers it")
    val fileName: String,
)

/**
 * Response of `GET /api/association/accounting/summary`. Front states: `first` (hasExports false), `new`
 * (newCount > 0), `uptodate` (newCount 0), `empty` (totalCount 0).
 */
@Schema(description = "Header of the accounting page")
data class AccountingSummaryDto(
    @field:Schema(description = "Operations no reference export contained yet (every campaign, every date)")
    val newCount: Long,
    @field:Schema(description = "Receipts (donations) among newCount")
    val newIn: Long,
    @field:Schema(description = "Expenses (payouts) among newCount")
    val newOut: Long,
    @field:Schema(description = "Latest reference export, null when none")
    val lastBaselineExport: AccountingExportRefDto?,
    @field:Schema(description = "Whether the association ever exported")
    val hasExports: Boolean,
    @field:Schema(description = "Every confirmed operation of the association")
    val totalCount: Long,
    @field:Schema(description = "Europe/Paris day of the oldest operation, null when none")
    val firstOperationDate: LocalDate?,
    @field:Schema(
        description = "Europe/Paris day of the oldest operation of each campaign, keyed by campaign id; a campaign " +
            "without operation is absent",
    )
    val firstOperationDateByCampaign: Map<UUID, LocalDate>,
    @field:Schema(description = "Operations per BasiCompta file (899 rows including the header)")
    val basicomptaRowsPerFile: Int,
)

/** One row of the operations table; amounts in euros, positive (the sign is carried by `direction`). */
@Schema(description = "A confirmed donation arrived on the association's account (IN) or a confirmed payout (OUT)")
data class AccountingEntryDto(
    @field:Schema(description = "DONATION or PAYOUT")
    val kind: AccountingOperationKind,
    @field:Schema(description = "IN (donation) or OUT (payout)")
    val direction: AccountingDirection,
    @field:Schema(description = "Internal id of the donation or payout (the payout id is the one of the proof endpoints)")
    val id: UUID,
    @field:Schema(description = "Public reference of the operation (« N° d'opération »), null when none")
    val publicRef: UUID?,
    @field:Schema(description = "Europe/Paris day of the confirmation, the date to display")
    val date: LocalDate,
    @field:Schema(description = "Europe/Paris day the money reached or left the association's account: HelloAsso's payout date for a HelloAsso donation, `date` otherwise")
    val paymentDate: LocalDate,
    @field:Schema(description = "Confirmation instant")
    val confirmedAt: Instant,
    @field:Schema(description = "« Don » for a donation, the payout's label for a payout")
    val label: String,
    @field:Schema(description = "Donor as in the Donors tab (« Anonyme » when anonymous) or payee name")
    val who: String,
    @field:Schema(description = "Tax receipt number of a donation, null when none (always null for a payout)")
    val receipt: String?,
    val campaignId: UUID,
    val campaignName: String,
    @field:Schema(description = "Accounting account, e.g. 606 or 7541")
    val code: String,
    @field:Schema(description = "Official label of the account, null when unknown")
    val accountLabel: String?,
    @field:Schema(description = "Plain category (« Non classé » when the account is unknown)")
    val category: String,
    val amount: BigDecimal,
    @field:Schema(description = "Proof of a payout, null when none (always null for a donation)")
    val proof: PayoutProofDto?,
    @field:Schema(description = "True while no reference export contained the operation")
    @get:JsonProperty("isNew")
    val isNew: Boolean,
)

/** Counters of the direction pills, on the campaign + period filter only (neither direction nor search). */
@Schema(description = "Counts per direction, before the direction filter and the search")
data class AccountingCountsDto(
    @get:JsonProperty("ALL") val all: Int,
    @get:JsonProperty("IN") val inCount: Int,
    @get:JsonProperty("OUT") val outCount: Int,
)

/** Response of `GET /api/association/accounting/entries`. */
@Schema(description = "One page of the operations table, sorted on the whole filtered set")
data class AccountingEntriesDto(
    val items: List<AccountingEntryDto>,
    @field:Schema(description = "Operations matching every filter, before offset/limit")
    val total: Int,
    val counts: AccountingCountsDto,
)

/** One bar of the accounting chart. */
@Schema(description = "Receipts and expenses of one day (week/month scale) or one month (year scale)")
data class AccountingChartBarDto(
    @field:Schema(description = "The day, or the 1st of the month for the year scale")
    val start: LocalDate,
    @get:JsonProperty("in") val inAmount: BigDecimal,
    @get:JsonProperty("out") val outAmount: BigDecimal,
)

/** Response of `GET /api/association/accounting/chart`. */
@Schema(description = "Bars of the accounting chart, one per day or month of the window, zero when empty")
data class AccountingChartDto(
    val bars: List<AccountingChartBarDto>,
)

/** Maps a summary to its DTO. */
fun AccountingSummary.toDto() = AccountingSummaryDto(
    newCount = newCount,
    newIn = newIn,
    newOut = newOut,
    lastBaselineExport = lastBaselineExport?.toDto(),
    hasExports = hasExports,
    totalCount = totalCount,
    firstOperationDate = firstOperationDate,
    firstOperationDateByCampaign = firstOperationDateByCampaign,
    basicomptaRowsPerFile = basicomptaRowsPerFile,
)

/** Maps an export's metadata to its DTO. */
fun AccountingExportSummary.toDto() = AccountingExportRefDto(id, createdAt, operationCount, formatName, fileName)

/** Maps an operation to its table row. */
fun AccountingOperation.toDto() = AccountingEntryDto(
    kind = kind,
    direction = direction,
    id = id,
    publicRef = publicRef,
    date = date,
    paymentDate = paymentDate,
    confirmedAt = confirmedAt,
    label = label,
    who = who,
    receipt = receipt,
    campaignId = campaignId,
    campaignName = campaignName,
    code = ledgerCode,
    accountLabel = accountLabel,
    category = category,
    amount = amount,
    proof = proof?.toDto(),
    isNew = isNew,
)

/** Maps a page of operations to its DTO. */
fun AccountingEntries.toDto() = AccountingEntriesDto(
    items = items.map { it.toDto() },
    total = total,
    counts = AccountingCountsDto(countAll, countIn, countOut),
)

/** Maps a chart bar to its DTO. */
fun AccountingChartBar.toDto() = AccountingChartBarDto(start, inAmount, outAmount)

/** One account of the reference table of accounting categories, for the budget editor's suggestions. */
@Schema(description = "Account of the reference table of accounting categories (PCG / ANC 2018-06)")
data class AccountingCategoryDto(
    @field:Schema(description = "Account number", example = "606")
    val code: String,
    @field:Schema(description = "Label of the account in the official text", example = "Achats non stockés de matière et fournitures")
    val officialLabel: String,
    @field:Schema(
        description = "Plain category: the category label when set, else the official label (same rule as the " +
            "« Catégorie » of the accounting page and exports)",
        example = "Matières / fournitures",
    )
    val category: String,
)

/** Maps an account of the reference table to its DTO; the category falls back to the official label. */
fun AccountingCategory.toDto() = AccountingCategoryDto(code, officialLabel, categoryLabel ?: officialLabel)
