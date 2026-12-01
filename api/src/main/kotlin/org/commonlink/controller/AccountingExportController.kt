package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.commonlink.dto.AccountingExportHistoryDto
import org.commonlink.dto.AccountingExportPreviewDto
import org.commonlink.dto.AccountingExportRequestDto
import org.commonlink.dto.toDto
import org.commonlink.entity.AccountingExportOperationType
import org.commonlink.entity.AccountingExportPeriod
import org.commonlink.service.accounting.AccountingExportFile
import org.commonlink.service.accounting.AccountingExportRequest
import org.commonlink.service.accounting.AccountingExportService
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.UUID

/**
 * Accounting exports of the authenticated association (accounting-export sprint EXP-5): generate a file, count what a
 * file would contain, list past exports and re-download one byte for byte. `ROLE_ASSOCIATION` only, enforced by the
 * `/api/association` path matcher in [org.commonlink.security.SecurityConfig]; a profile, campaign or export of
 * another association answers 404.
 *
 * Errors: an unparseable body or parameter (missing/unknown enum, malformed date or UUID, `format` neither `basicompta`
 * nor a UUID) → 400; a refused export → 422 with a `code` property
 * ([org.commonlink.exception.AccountingExportErrorCode]).
 *
 * File responses carry `Content-Disposition: attachment` (UTF-8 file name, RFC 5987), [HEADER_EXPORT_ID] and
 * [HEADER_OPERATION_COUNT]; all three are exposed to the cross-origin front by the CORS configuration.
 */
@RestController
@RequestMapping("/api/association/accounting/exports")
@Tag(name = "Association · Accounting", description = "Accounting page: operations, summary, chart and custom export formats")
class AccountingExportController(
    private val exportService: AccountingExportService,
) {

    companion object {
        /** Response header: id of the export (history row). */
        const val HEADER_EXPORT_ID = "X-Export-Id"

        /** Response header: number of operations in the file. */
        const val HEADER_OPERATION_COUNT = "X-Operation-Count"

        private const val SETTINGS_DESCRIPTION =
            "SINCE = operations never contained in a reference export (tracked per operation, whatever their date); " +
                "LAST_MONTH = previous calendar month; YEAR = current calendar year; ALL; CUSTOM = from..to inclusive " +
                "(both required). Days are Europe/Paris. baseline: the association's first export is always a " +
                "reference export; afterwards baseline=true is accepted only with period SINCE, type BOTH and no " +
                "campaign (422 EXPORT_BASELINE_NOT_ALLOWED otherwise)."
    }

    /** Generates, stores and returns an export; see [AccountingExportService.export]. */
    @PostMapping
    @Operation(
        summary = "Export operations",
        description = "Generates the file of the selected operations in the chosen format (custom format: CSV/TSV " +
            "UTF-8 with BOM, CRLF, quoted fields, or XLSX with typed cells), stores it in the history and returns it. " +
            "BasiCompta: XLSX, 3 columns (date, label, signed amount), at most 898 operations per file. A .zip is " +
            "returned when proofs are joined (folder justificatifs/) or when BasiCompta needs several files " +
            "(basicompta-AAAA-MM-partie-i-sur-n.xlsx). $SETTINGS_DESCRIPTION",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "The file",
            headers = [
                Header(name = HEADER_EXPORT_ID, description = "Id of the export", schema = Schema(type = "string", format = "uuid")),
                Header(name = HEADER_OPERATION_COUNT, description = "Operations in the file", schema = Schema(type = "integer")),
            ],
            content = [Content(mediaType = "application/octet-stream")],
        ),
        ApiResponse(responseCode = "400", description = "Malformed body", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Format, campaign or association profile not found", content = [Content()]),
        ApiResponse(
            responseCode = "422",
            description = "EXPORT_PERIOD_DATES_REQUIRED, EXPORT_PERIOD_DATES_INVERTED, EXPORT_BASELINE_NOT_ALLOWED, " +
                "EXPORT_NO_OPERATIONS or EXPORT_PROOFS_TOO_LARGE (code property)",
            content = [Content()],
        ),
    )
    fun export(
        @AuthenticationPrincipal principal: UserDetails,
        @RequestBody body: AccountingExportRequestDto,
    ): ResponseEntity<ByteArray> = fileResponse(exportService.export(userId(principal), body.toRequest()))

    /** Counter of the export window; see [AccountingExportService.preview]. */
    @GetMapping("/preview")
    @Operation(
        summary = "Preview an export",
        description = "Number of operations and of export files the settings would produce, with the same validation " +
            "as the export except that 0 operations is a valid answer. $SETTINGS_DESCRIPTION",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Counter",
            content = [Content(schema = Schema(implementation = AccountingExportPreviewDto::class))],
        ),
        ApiResponse(responseCode = "400", description = "Missing or unparseable parameter", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Format, campaign or association profile not found", content = [Content()]),
        ApiResponse(
            responseCode = "422",
            description = "EXPORT_PERIOD_DATES_REQUIRED, EXPORT_PERIOD_DATES_INVERTED, EXPORT_BASELINE_NOT_ALLOWED or " +
                "EXPORT_PROOFS_TOO_LARGE (code property)",
            content = [Content()],
        ),
    )
    fun preview(
        @AuthenticationPrincipal principal: UserDetails,
        @RequestParam @Parameter(description = "'basicompta' or a custom format id") format: String,
        @RequestParam type: AccountingExportOperationType,
        @RequestParam(required = false) @Parameter(description = "One campaign of the association; all when absent")
        campaignId: UUID?,
        @RequestParam period: AccountingExportPeriod,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        @Parameter(description = "First day, inclusive (CUSTOM only)")
        from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        @Parameter(description = "Last day, inclusive (CUSTOM only)")
        to: LocalDate?,
        @RequestParam(defaultValue = "false") withProofs: Boolean,
        @RequestParam(defaultValue = "false") baseline: Boolean,
    ): ResponseEntity<AccountingExportPreviewDto> {
        val request = AccountingExportRequest(format, type, campaignId, period, from, to, withProofs, baseline)
        return ResponseEntity.ok(exportService.preview(userId(principal), request).toDto())
    }

    /** Export history, newest first; see [AccountingExportService.history]. */
    @GetMapping
    @Operation(
        summary = "List past exports",
        description = "Every export of the association, newest first, without the files. Not paginated: sort the " +
            "whole list client-side.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "History",
            content = [Content(array = ArraySchema(schema = Schema(implementation = AccountingExportHistoryDto::class)))],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for the user", content = [Content()]),
    )
    fun history(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<List<AccountingExportHistoryDto>> =
        ResponseEntity.ok(exportService.history(userId(principal)).map { it.toDto() })

    /** Re-downloads a past export; see [AccountingExportService.file]. */
    @GetMapping("/{id}/file")
    @Operation(
        summary = "Re-download an export",
        description = "The stored file of a past export, byte for byte as first downloaded, with the same headers.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "The file",
            headers = [
                Header(name = HEADER_EXPORT_ID, description = "Id of the export", schema = Schema(type = "string", format = "uuid")),
                Header(name = HEADER_OPERATION_COUNT, description = "Operations in the file", schema = Schema(type = "integer")),
            ],
            content = [Content(mediaType = "application/octet-stream")],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Export not found in the association", content = [Content()]),
    )
    fun file(
        @AuthenticationPrincipal principal: UserDetails,
        @PathVariable id: UUID,
    ): ResponseEntity<ByteArray> = fileResponse(exportService.file(userId(principal), id))

    /** The file as an attachment with its UTF-8 name, content type, export id and operation count headers. */
    private fun fileResponse(file: AccountingExportFile): ResponseEntity<ByteArray> {
        val headers = HttpHeaders()
        headers.contentType = MediaType.parseMediaType(file.contentType)
        headers.contentDisposition = ContentDisposition.attachment()
            .filename(file.fileName, StandardCharsets.UTF_8)
            .build()
        headers.set(HEADER_EXPORT_ID, file.exportId.toString())
        headers.set(HEADER_OPERATION_COUNT, file.operationCount.toString())
        return ResponseEntity.ok().headers(headers).body(file.content)
    }

    /** The caller's User id (`principal.username`); the service resolves the association profile from it. */
    private fun userId(principal: UserDetails): UUID = UUID.fromString(principal.username)
}
