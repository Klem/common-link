package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.commonlink.dto.AdminBillingInvoiceDto
import org.commonlink.dto.BillingContestLiftRequest
import org.commonlink.dto.BillingContestRequest
import org.commonlink.dto.BillingContestResultDto
import org.commonlink.service.BillingContestService
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Curator back-office: an association's monthly invoices and their contestation (billing sprint F6, plan F, C13). Under
 * `/api/admin/associations/{associationId}/billing/invoices`, role `CURATOR` or `ADMIN` (`SecurityConfig` matcher of
 * `/api/admin/associations/`). An invoice of another association answers 404. Refusals: 409 with `code`
 * `BILLING_INVOICE_NOT_CONTESTABLE`, `BILLING_INVOICE_ALREADY_CONTESTED` or `BILLING_INVOICE_NOT_CONTESTED`; 422 for a
 * missing message date or answer, a blank or too long answer, or with `code` `BILLING_CONTEST_MESSAGE_IN_FUTURE`. The
 * curator is the authenticated user, never the body. Called by the « Factures CommonLink » card of the curator's
 * association page (`AdminInvoicesCard`).
 */
@RestController
@RequestMapping("/api/admin/associations/{associationId}/billing/invoices")
@Tag(name = "Admin · Billing", description = "CURATOR view of an association's monthly invoices and their contestation.")
@PreAuthorize("hasAnyRole('CURATOR','ADMIN')")
class AdminAssociationBillingController(
    private val contestService: BillingContestService,
) {

    /** The association's invoices, most recent month first, each with its last debit and contestations. Reads the database only. */
    @GetMapping
    @Operation(
        summary = "List the association's monthly invoices",
        description = "Number, month, amount including VAT, status, presentation under way, date announced, " +
            "contestation in force, last debit (status, date) and every contestation (day the association sent its " +
            "message, curators, answer, article 36 deadlines; oldest first) of each invoice, most recent month first.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Invoices returned",
            content = [Content(array = ArraySchema(schema = Schema(implementation = AdminBillingInvoiceDto::class)))],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Insufficient role", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Association not found", content = [Content()]),
    )
    fun list(@PathVariable associationId: UUID): ResponseEntity<List<AdminBillingInvoiceDto>> =
        ResponseEntity.ok(contestService.list(associationId))

    /**
     * Contests the invoice, with the day the association sent its message: nothing more is debited, reminded nor announced
     * for it until the contestation is lifted.
     */
    @PostMapping("/{invoiceId}/contest")
    @Operation(
        summary = "Contest an invoice",
        description = "Stops every automatic step of the invoice (debit, reminder, notice) until the contestation is " +
            "lifted; a scheduled debit is canceled at Qonto by the next debit pass. debitAlreadySent = its last debit " +
            "already left for the bank and can no longer be stopped. Refused for an invoice not sent yet or paid. " +
            "messageSentOn (mandatory, not after today in Europe/Paris) = the day the association sent its message, from " +
            "which the article 36 deadlines run; the contestation is kept after its lifting.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Invoice contested",
            content = [Content(schema = Schema(implementation = BillingContestResultDto::class))],
        ),
        ApiResponse(responseCode = "400", description = "Malformed id or body", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Insufficient role", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Invoice not found for this association", content = [Content()]),
        ApiResponse(
            responseCode = "409",
            description = "code BILLING_INVOICE_NOT_CONTESTABLE (not sent yet, or paid) or BILLING_INVOICE_ALREADY_CONTESTED",
            content = [Content()],
        ),
        ApiResponse(
            responseCode = "422", description = "Missing messageSentOn, or code BILLING_CONTEST_MESSAGE_IN_FUTURE",
            content = [Content()],
        ),
    )
    fun contest(
        @PathVariable associationId: UUID,
        @PathVariable invoiceId: UUID,
        @Valid @RequestBody request: BillingContestRequest,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<BillingContestResultDto> =
        // Never null here: @NotNull answered 422 before.
        ResponseEntity.ok(
            contestService.contest(associationId, invoiceId, request.messageSentOn!!, UUID.fromString(principal.username)),
        )

    /**
     * Lifts the contestation, with the answer given to the association: the debit pass takes the invoice back where it was,
     * or presents it again if too late.
     */
    @PostMapping("/{invoiceId}/resume")
    @Operation(
        summary = "Lift the contestation of an invoice",
        description = "The debit pass takes the invoice back where it was. An invoice announced as a debit whose " +
            "reminder day is reached can no longer be debited in time: it becomes NOTICE_DUE, a new presentation of the " +
            "same amount is announced to the association by e-mail (not counted, never a transfer), and the finance " +
            "team is alerted. An invoice paid while contested is lifted the same way, with no other effect. answer " +
            "(mandatory, max ${BillingContestService.ANSWER_MAX_LENGTH} characters) = the answer given to the association, " +
            "kept with the contestation, never sent by the application.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Contestation lifted; the invoice as it now stands",
            content = [Content(schema = Schema(implementation = AdminBillingInvoiceDto::class))],
        ),
        ApiResponse(responseCode = "400", description = "Malformed id or body", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Insufficient role", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Invoice not found for this association", content = [Content()]),
        ApiResponse(responseCode = "409", description = "code BILLING_INVOICE_NOT_CONTESTED", content = [Content()]),
        ApiResponse(responseCode = "422", description = "Missing, blank or too long answer", content = [Content()]),
    )
    fun resume(
        @PathVariable associationId: UUID,
        @PathVariable invoiceId: UUID,
        @Valid @RequestBody request: BillingContestLiftRequest,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<AdminBillingInvoiceDto> =
        ResponseEntity.ok(
            contestService.lift(associationId, invoiceId, request.answer.orEmpty(), UUID.fromString(principal.username)),
        )
}
