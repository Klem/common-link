package org.commonlink.dto

import io.swagger.v3.oas.annotations.media.Schema
import org.commonlink.entity.AccountingExportOperationType
import org.commonlink.entity.AccountingExportPeriod
import org.commonlink.entity.ExportFileType
import org.commonlink.repository.AccountingExportHistoryRow
import org.commonlink.service.accounting.AccountingExportPreview
import org.commonlink.service.accounting.AccountingExportRequest
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Body of `POST /api/association/accounting/exports`. A missing or unknown `format`, `type` or `period`, or a malformed
 * date / UUID, is a 400; the rules of [org.commonlink.service.accounting.AccountingExportService] answer 422 with a
 * `code` property.
 */
@Schema(description = "Export settings")
data class AccountingExportRequestDto(
    @field:Schema(description = "'basicompta' or the id of one of the association's custom formats")
    val format: String,
    @field:Schema(description = "Directions exported")
    val type: AccountingExportOperationType,
    @field:Schema(description = "One campaign of the association; every campaign when null", nullable = true)
    val campaignId: UUID? = null,
    @field:Schema(description = "SINCE = operations never contained in a reference export; LAST_MONTH, YEAR (calendar, Europe/Paris), ALL, CUSTOM")
    val period: AccountingExportPeriod,
    @field:Schema(description = "First day, inclusive (Europe/Paris); required for CUSTOM, ignored otherwise", nullable = true)
    val from: LocalDate? = null,
    @field:Schema(description = "Last day, inclusive (Europe/Paris); required for CUSTOM, ignored otherwise", nullable = true)
    val to: LocalDate? = null,
    @field:Schema(description = "Join the payouts' proof files: the response is then a .zip")
    val withProofs: Boolean = false,
    @field:Schema(description = "Reference export (« since your last export » baseline); see the endpoint description")
    val baseline: Boolean = false,
) {
    /** Service input of this body. */
    fun toRequest() = AccountingExportRequest(format, type, campaignId, period, from, to, withProofs, baseline)
}

/** Response of `GET /api/association/accounting/exports/preview`. */
@Schema(description = "Counter of the export window")
data class AccountingExportPreviewDto(
    @field:Schema(description = "Operations the settings select")
    val count: Int,
    @field:Schema(description = "Export files produced: 0 without operation, 1 for a custom format, ceil(count / 898) for BasiCompta")
    val fileCount: Int,
)

/** One row of `GET /api/association/accounting/exports`. */
@Schema(description = "Past export (the file itself is downloaded from /exports/{id}/file)")
data class AccountingExportHistoryDto(
    val id: UUID,
    val createdAt: Instant,
    @field:Schema(description = "Name of the format at export time")
    val formatName: String,
    @field:Schema(description = "File type of the format; the downloaded file may be a .zip (see fileName)")
    val fileType: ExportFileType,
    val operationType: AccountingExportOperationType,
    @field:Schema(description = "Exported campaign; null for every campaign or once the campaign is deleted", nullable = true)
    val campaignId: UUID?,
    @field:Schema(description = "Name of the exported campaign at export time; null for every campaign", nullable = true)
    val campaignName: String?,
    val period: AccountingExportPeriod,
    @field:Schema(description = "First day covered (LAST_MONTH, YEAR, CUSTOM); null for SINCE and ALL", nullable = true)
    val from: LocalDate?,
    @field:Schema(description = "Last day covered (LAST_MONTH, YEAR, CUSTOM); null for SINCE and ALL", nullable = true)
    val to: LocalDate?,
    val withProofs: Boolean,
    @field:Schema(description = "Whether this export is a reference export")
    val baseline: Boolean,
    val operationCount: Int,
    val fileName: String,
    val sizeBytes: Long,
)

/** Maps a preview to its DTO. */
fun AccountingExportPreview.toDto() = AccountingExportPreviewDto(count, fileCount)

/** Maps a history row to its DTO. */
fun AccountingExportHistoryRow.toDto() = AccountingExportHistoryDto(
    id = id,
    createdAt = createdAt,
    formatName = formatName,
    fileType = fileType,
    operationType = operationType,
    campaignId = campaignId,
    campaignName = campaignName,
    period = period,
    from = periodFrom,
    to = periodTo,
    withProofs = withProofs,
    baseline = baseline,
    operationCount = operationCount,
    fileName = fileName,
    sizeBytes = sizeBytes,
)
