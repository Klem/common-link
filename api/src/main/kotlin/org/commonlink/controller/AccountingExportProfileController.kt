package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.commonlink.dto.ExportProfileDto
import org.commonlink.dto.ExportProfileRequest
import org.commonlink.dto.toDto
import org.commonlink.service.accounting.AccountingExportProfileService
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Custom export formats (« Créer mon format ») of the authenticated association (accounting-export sprint §0.6,
 * EXP-4), next to [AccountingController] under `/api/association/accounting`. `ROLE_ASSOCIATION` only, enforced by the
 * `/api/association` path matcher in [org.commonlink.security.SecurityConfig]; a profile of another association
 * answers 404.
 *
 * Errors: an unparseable body (malformed JSON, unknown `fileType` or `field`, missing `fileType`/`field`) → 400; a rule
 * of the format editor failing → 422 with a `code` property, one per rule
 * ([org.commonlink.exception.ExportProfileErrorCode]); an update of a format changed elsewhere since it was read → 409
 * with `code` `EXPORT_PROFILE_CONFLICT`.
 */
@RestController
@RequestMapping("/api/association/accounting/export-profiles")
@Tag(name = "Association · Accounting", description = "Accounting page: operations, summary, chart and custom export formats")
class AccountingExportProfileController(
    private val profileService: AccountingExportProfileService,
) {

    /** The association's formats; see [AccountingExportProfileService.list]. */
    @GetMapping
    @Operation(
        summary = "List custom export formats",
        description = "Custom export formats of the association, sorted by name case-insensitively.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Formats",
            content = [Content(array = ArraySchema(schema = Schema(implementation = ExportProfileDto::class)))],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for the user", content = [Content()]),
    )
    fun list(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<List<ExportProfileDto>> =
        ResponseEntity.ok(profileService.list(userId(principal)).map { it.toDto() })

    /** Creates a format; see [AccountingExportProfileService.create]. */
    @PostMapping
    @Operation(
        summary = "Create a custom export format",
        description = "Name (trimmed, 1..100 characters, unique case-insensitively in the association), file type " +
            "(separator ';' or ',' required for CSV, null otherwise) and ordered columns (at least one, each field at " +
            "most once, headers trimmed, 1..100 characters, unique case-insensitively).",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "201", description = "Format created",
            content = [Content(schema = Schema(implementation = ExportProfileDto::class))],
        ),
        ApiResponse(responseCode = "400", description = "Unparseable body, unknown file type or field", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for the user", content = [Content()]),
        ApiResponse(responseCode = "422", description = "A rule failed; `code` names it", content = [Content()]),
    )
    fun create(
        @AuthenticationPrincipal principal: UserDetails,
        @RequestBody request: ExportProfileRequest,
    ): ResponseEntity<ExportProfileDto> =
        ResponseEntity.status(HttpStatus.CREATED).body(profileService.create(userId(principal), request.toDraft()).toDto())

    /**
     * Replaces a format; see [AccountingExportProfileService.update].
     *
     * @throws IllegalArgumentException (400) when the body carries no `version`.
     */
    @PutMapping("/{id}")
    @Operation(
        summary = "Update a custom export format",
        description = "Replaces name, file type, separator and columns; same rules as the creation, the format may " +
            "keep its own name. The body carries the `version` read with the format: a format changed elsewhere " +
            "since then answers 409 with `code` EXPORT_PROFILE_CONFLICT (reload, then edit again).",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Format saved",
            content = [Content(schema = Schema(implementation = ExportProfileDto::class))],
        ),
        ApiResponse(
            responseCode = "400", description = "Unparseable body or id, unknown file type or field, missing version",
            content = [Content()],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Format not found in the association", content = [Content()]),
        ApiResponse(
            responseCode = "409", description = "Format modified elsewhere since read; `code` EXPORT_PROFILE_CONFLICT",
            content = [Content()],
        ),
        ApiResponse(responseCode = "422", description = "A rule failed; `code` names it", content = [Content()]),
    )
    fun update(
        @AuthenticationPrincipal principal: UserDetails,
        @PathVariable id: UUID,
        @RequestBody request: ExportProfileRequest,
    ): ResponseEntity<ExportProfileDto> =
        ResponseEntity.ok(
            profileService.update(
                userId(principal), id, requireNotNull(request.version) { "version is required" }, request.toDraft(),
            ).toDto(),
        )

    /** Deletes a format; see [AccountingExportProfileService.delete]. */
    @DeleteMapping("/{id}")
    @Operation(
        summary = "Delete a custom export format",
        description = "Past exports made with this format stay listed and downloadable.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "204", description = "Format deleted", content = [Content()]),
        ApiResponse(responseCode = "400", description = "Unparseable id", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association account", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Format not found in the association", content = [Content()]),
    )
    fun delete(@AuthenticationPrincipal principal: UserDetails, @PathVariable id: UUID): ResponseEntity<Void> {
        profileService.delete(userId(principal), id)
        return ResponseEntity.noContent().build()
    }

    /** The caller's User id (`principal.username`); the service resolves the association profile from it. */
    private fun userId(principal: UserDetails): UUID = UUID.fromString(principal.username)
}
