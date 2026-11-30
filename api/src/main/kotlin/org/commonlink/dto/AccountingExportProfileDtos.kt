package org.commonlink.dto

import io.swagger.v3.oas.annotations.media.Schema
import org.commonlink.entity.AccountingExportProfile
import org.commonlink.entity.ExportField
import org.commonlink.entity.ExportFileType
import org.commonlink.entity.ExportProfileColumn
import org.commonlink.service.accounting.ExportProfileDraft
import org.commonlink.service.accounting.ExportProfileDraftColumn
import java.time.Instant
import java.util.UUID

/**
 * One column of an [ExportProfileRequest]. [field] is required (an unknown or missing field is a 400); [header] is
 * nullable so that a missing header gets the `EXPORT_PROFILE_HEADER_REQUIRED` 422 code.
 */
@Schema(description = "Column of a custom export format")
data class ExportProfileColumnRequest(
    @field:Schema(description = "Information rendered in the column")
    val field: ExportField,
    @field:Schema(description = "Column header; trimmed, non-blank, at most 100 characters, unique case-insensitively")
    val header: String?,
)

/**
 * Body of `POST` and `PUT /api/association/accounting/export-profiles`. Name and columns are nullable so that their
 * absence gets its own 422 code (see [org.commonlink.service.accounting.AccountingExportProfileService]); an unknown
 * file type or field is a 400. [version] is the optimistic-locking version the client read: required by the PUT,
 * ignored by the POST.
 */
@Schema(description = "Custom export format to create or replace")
data class ExportProfileRequest(
    @field:Schema(description = "Format name; trimmed, non-blank, at most 100 characters, unique case-insensitively in the association")
    val name: String?,
    @field:Schema(description = "File type")
    val fileType: ExportFileType,
    @field:Schema(description = "';' or ',' for CSV (required); must be null for XLSX and TSV", nullable = true)
    val separator: String? = null,
    @field:Schema(description = "Ordered columns; at least one, each field at most once")
    val columns: List<ExportProfileColumnRequest?>?,
    @field:Schema(
        description = "Version of the format as read (`ExportProfileDto.version`); required on PUT (400 when absent, " +
            "409 EXPORT_PROFILE_CONFLICT when stale), ignored on POST",
        nullable = true,
    )
    val version: Long? = null,
) {
    /**
     * Service input of this body.
     *
     * @throws IllegalArgumentException (400) when [columns] contains a `null` element (malformed body).
     */
    fun toDraft(): ExportProfileDraft = ExportProfileDraft(
        name = name,
        fileType = fileType,
        separator = separator,
        columns = columns?.map {
            requireNotNull(it) { "columns must not contain null" }
            ExportProfileDraftColumn(it.field, it.header)
        },
    )
}

/** Column of an [ExportProfileDto]. */
@Schema(description = "Column of a custom export format")
data class ExportProfileColumnDto(
    val field: ExportField,
    val header: String,
)

/** A custom export format of the association (response of the `export-profiles` endpoints). */
@Schema(description = "Custom export format")
data class ExportProfileDto(
    val id: UUID,
    val name: String,
    val fileType: ExportFileType,
    @field:Schema(description = "';' or ',' for CSV, null otherwise", nullable = true)
    val separator: String?,
    val columns: List<ExportProfileColumnDto>,
    val createdAt: Instant,
    val updatedAt: Instant,
    @field:Schema(description = "Optimistic-locking version; send it back with the next PUT of this format")
    val version: Long,
)

/** Maps a column to its DTO. */
fun ExportProfileColumn.toDto() = ExportProfileColumnDto(field, header)

/**
 * Maps a saved profile to its DTO.
 *
 * @throws IllegalStateException when the profile was never persisted (no version yet).
 */
fun AccountingExportProfile.toDto() = ExportProfileDto(
    id = id,
    name = name,
    fileType = fileType,
    separator = separator,
    columns = columns.map { it.toDto() },
    createdAt = createdAt,
    updatedAt = updatedAt,
    version = checkNotNull(version) { "Export profile $id has no version: not persisted" },
)
