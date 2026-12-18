package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.commonlink.dto.AdminBillingSuspensionDto
import org.commonlink.dto.BillingSuspendRequest
import org.commonlink.dto.BillingSuspensionLiftRequest
import org.commonlink.service.BillingSuspensionService
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Curator back-office: suspension of an association's donation collection for non-payment (billing sprint part 2, point
 * 4, F9). Under `/api/admin/associations/{associationId}/billing/suspension`, role `CURATOR` or `ADMIN` (`SecurityConfig`
 * matcher of `/api/admin/associations/`). An unknown association answers 404. The reason (POST, DELETE) is required,
 * non-blank, at most [BillingSuspensionService.REASON_MAX_LENGTH] characters → 422 otherwise. The formal notice date
 * (POST) is required (422), not after today and at least [BillingSuspensionService.FORMAL_NOTICE_MIN_DAYS] days ago,
 * Europe/Paris → 422 with `code` `BILLING_FORMAL_NOTICE_IN_FUTURE` or `BILLING_FORMAL_NOTICE_TOO_RECENT`. Refusals: 409
 * with `code` `BILLING_NOTHING_TO_PAY_BY_TRANSFER`, `BILLING_ALREADY_SUSPENDED` (POST) or `BILLING_NOT_SUSPENDED`
 * (DELETE). The curator is the authenticated user. Called by the « Factures CommonLink » card of the curator's
 * association page (`AdminInvoicesCard`).
 */
@RestController
@RequestMapping("/api/admin/associations/{associationId}/billing/suspension")
@Tag(name = "Admin · Billing", description = "CURATOR view of an association's monthly invoices and their contestation.")
@PreAuthorize("hasAnyRole('CURATOR','ADMIN')")
class AdminAssociationBillingSuspensionController(
    private val suspensionService: BillingSuspensionService,
) {

    /** The suspension state of the association. Reads the database only. */
    @GetMapping
    @Operation(
        summary = "Read the association's suspension for non-payment",
        description = "Whether the collection is suspended for non-payment (since when, by which curator, why) and " +
            "whether an invoice is « À régler par virement » (the condition of a suspension).",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "State returned",
            content = [Content(schema = Schema(implementation = AdminBillingSuspensionDto::class))],
        ),
        ApiResponse(responseCode = "400", description = "Malformed id", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Insufficient role", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Association not found", content = [Content()]),
    )
    fun state(@PathVariable associationId: UUID): ResponseEntity<AdminBillingSuspensionDto> =
        ResponseEntity.ok(suspensionService.state(associationId))

    /** Suspends the collection for non-payment: donations refused and publication blocked until it is lifted. */
    @PostMapping
    @Operation(
        summary = "Suspend the association's collection for non-payment",
        description = "Decided by the curator while an invoice is « À régler par virement », at least " +
            "${BillingSuspensionService.FORMAL_NOTICE_MIN_DAYS} days after the formal notice sent by hand (formalNoticeSentOn, " +
            "Europe/Paris: a notice of 01/03 allows a suspension from 16/03). Same effect as a revocation of the direct " +
            "debit mandate: donations refused, publication blocked, campaigns keep their status. Mandatory reason (max " +
            "${BillingSuspensionService.REASON_MAX_LENGTH} characters), journaled (BILLING_SUSPENSION_DECIDED) with the " +
            "formal notice date and the invoices due. The e-mail « La collecte de vos campagnes est suspendue » is queued " +
            "and sent to the association's contact e-mail by the billing sweep (never with the reason). Lifted by hand or " +
            "by the debit pass once nothing is due (to pay by transfer, or taken up on a new mandate and unpaid).",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Collection suspended; the state returned",
            content = [Content(schema = Schema(implementation = AdminBillingSuspensionDto::class))],
        ),
        ApiResponse(responseCode = "400", description = "Malformed id or body", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Insufficient role", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Association not found", content = [Content()]),
        ApiResponse(
            responseCode = "409",
            description = "code BILLING_NOTHING_TO_PAY_BY_TRANSFER or BILLING_ALREADY_SUSPENDED",
            content = [Content()],
        ),
        ApiResponse(
            responseCode = "422",
            description = "Missing, blank or too long reason, missing formal notice date, or code " +
                "BILLING_FORMAL_NOTICE_IN_FUTURE or BILLING_FORMAL_NOTICE_TOO_RECENT",
            content = [Content()],
        ),
    )
    fun suspend(
        @PathVariable associationId: UUID,
        @Valid @RequestBody request: BillingSuspendRequest,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<AdminBillingSuspensionDto> =
        // Never null here: @NotBlank and @NotNull answered 422 before.
        ResponseEntity.ok(
            suspensionService.suspend(
                associationId, request.reason.orEmpty(), request.formalNoticeSentOn!!, UUID.fromString(principal.username),
            ),
        )

    /** Lifts the suspension by hand (e.g. after a payment plan), whatever is still due. */
    @DeleteMapping
    @Operation(
        summary = "Lift the association's suspension for non-payment",
        description = "Restores the collection and the publication, whatever is still due (e.g. after a payment plan). " +
            "Mandatory reason (max ${BillingSuspensionService.REASON_MAX_LENGTH} characters), journaled " +
            "(BILLING_SUSPENSION_LIFTED, cause MANUAL). The e-mail « La collecte de vos campagnes reprend » is queued and " +
            "sent by the billing sweep, unless the suspension e-mail had not left yet (both canceled) or the collection " +
            "stays stopped for another reason (mandate revoked, association suspended by compliance).",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Suspension lifted; the state returned",
            content = [Content(schema = Schema(implementation = AdminBillingSuspensionDto::class))],
        ),
        ApiResponse(responseCode = "400", description = "Malformed id or body", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Insufficient role", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Association not found", content = [Content()]),
        ApiResponse(responseCode = "409", description = "code BILLING_NOT_SUSPENDED", content = [Content()]),
        ApiResponse(responseCode = "422", description = "Missing, blank or too long reason", content = [Content()]),
    )
    fun lift(
        @PathVariable associationId: UUID,
        @Valid @RequestBody request: BillingSuspensionLiftRequest,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<AdminBillingSuspensionDto> =
        ResponseEntity.ok(suspensionService.lift(associationId, request.reason.orEmpty(), UUID.fromString(principal.username)))
}
