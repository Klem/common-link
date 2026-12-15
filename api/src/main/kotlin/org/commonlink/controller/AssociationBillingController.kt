package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.commonlink.dto.AssociationBillingSummaryDto
import org.commonlink.dto.AssociationInvoiceDetailDto
import org.commonlink.dto.AssociationInvoiceSort
import org.commonlink.dto.AssociationInvoiceSummaryDto
import org.commonlink.dto.PageResponse
import org.commonlink.dto.toPageResponse
import org.commonlink.service.AssociationBillingService
import org.commonlink.util.SortParams
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * The connected association's Billing screen (billing sprint F8, part 1): its monthly invoices and the summary of the
 * current month. Under `/api/association/billing`, role `ASSOCIATION` (the `SecurityConfig` matcher of every path under
 * `/api/association/`). Read-only, database only ([AssociationBillingService]): never a call to Qonto or any provider.
 *
 * - `GET /invoices` answers 200 with a page; 400 for an unknown `sort` / `direction` or a page out of range.
 * - `GET /invoices/{id}` answers 200 with the detail; `GET /invoices/{id}/pdf` 200 with the stored PDF as an attachment.
 *   Both answer 404 for an invoice of another association, one not sent yet or blocked, or (PDF) without a stored PDF;
 *   400 for a malformed id.
 * - `GET /summary` answers 200.
 *
 * Every endpoint: 401 without JWT, 403 for another role, 404 when the user has no association profile.
 */
@RestController
@RequestMapping("/api/association/billing")
@Tag(name = "Association · Billing", description = "The connected association's monthly invoices and current-month estimate.")
class AssociationBillingController(
    private val billingService: AssociationBillingService,
) {

    /**
     * The association's invoices, paged and sorted in the query; [sort] and [direction] parsed against a whitelist
     * ([AssociationInvoiceSort], asc/desc, case-insensitive, [SortParams]): anything else → 400. Default: billed month,
     * newest first.
     */
    @GetMapping("/invoices")
    @Operation(
        summary = "List the association's monthly invoices",
        description = "Invoices sent to the association (never those not sent yet or blocked), sorted on the whole set " +
            "before paging, ties broken by id: sort = period (default, billed month) | amount (including VAT); " +
            "direction = asc | desc (default). Each row: number, billed month, amount including VAT, display status " +
            "and its date, PDF available. Page size 1 to ${AssociationBillingService.MAX_PAGE_SIZE}. Database only.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Invoice page returned",
            content = [Content(schema = Schema(implementation = PageResponse::class))],
        ),
        ApiResponse(responseCode = "400", description = "Unknown sort or direction, page out of range", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for this user", content = [Content()]),
    )
    fun listInvoices(
        @AuthenticationPrincipal principal: UserDetails,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        @Parameter(
            description = "Column to sort on (case-insensitive)",
            schema = Schema(allowableValues = ["period", "amount"], defaultValue = "period"),
        )
        @RequestParam(defaultValue = "period") sort: String,
        @Parameter(
            description = "Sort direction (case-insensitive)",
            schema = Schema(allowableValues = ["asc", "desc"], defaultValue = "desc"),
        )
        @RequestParam(defaultValue = "desc") direction: String,
    ): ResponseEntity<PageResponse<AssociationInvoiceSummaryDto>> =
        ResponseEntity.ok(
            billingService.listInvoices(
                UUID.fromString(principal.username),
                SortParams.key<AssociationInvoiceSort>(sort), SortParams.direction(direction), page, size,
            ).toPageResponse(),
        )

    /** One invoice of the association, with its lines and their donations. */
    @GetMapping("/invoices/{invoiceId}")
    @Operation(
        summary = "Detail of one of the association's invoices",
        description = "Display status and date, amounts, rates, lines (MONTH or LATE, source month, base, amount " +
            "excluding VAT) with the donations each billed (Paris day, campaign, amount), and CommonLink's bank details " +
            "(beneficiary, IBAN, BIC, reference = invoice number) only when the invoice is TO_PAY_BY_TRANSFER. " +
            "Database only.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Invoice returned",
            content = [Content(schema = Schema(implementation = AssociationInvoiceDetailDto::class))],
        ),
        ApiResponse(responseCode = "400", description = "Malformed id", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(
            responseCode = "404",
            description = "Invoice not found for this association (or not sent yet, or blocked); no association profile",
            content = [Content()],
        ),
    )
    fun invoice(
        @AuthenticationPrincipal principal: UserDetails,
        @PathVariable invoiceId: UUID,
    ): ResponseEntity<AssociationInvoiceDetailDto> =
        ResponseEntity.ok(billingService.invoice(UUID.fromString(principal.username), invoiceId))

    /** The stored PDF of one invoice of the association, as an attachment. */
    @GetMapping("/invoices/{invoiceId}/pdf", produces = [MediaType.APPLICATION_PDF_VALUE])
    @Operation(
        summary = "Download the PDF of one of the association's invoices",
        description = "The PDF issued by Qonto and stored when the invoice was sent, under its stored file name. " +
            "Never regenerated, never read from Qonto.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "The PDF, as an attachment"),
        ApiResponse(responseCode = "400", description = "Malformed id", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(
            responseCode = "404",
            description = "Invoice not found for this association (or not sent yet, or blocked), no PDF stored, or no " +
                "association profile",
            content = [Content()],
        ),
    )
    fun invoicePdf(
        @AuthenticationPrincipal principal: UserDetails,
        @PathVariable invoiceId: UUID,
    ): ResponseEntity<ByteArray> {
        val pdf = billingService.invoicePdf(UUID.fromString(principal.username), invoiceId)
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${pdf.fileName}\"")
            .body(pdf.pdfBytes)
    }

    /** The summary of the Billing screen: current-month estimate, next invoice and debit dates, transfer flag. */
    @GetMapping("/summary")
    @Operation(
        summary = "Billing summary of the association",
        description = "Estimate of the current Paris month (totals and the donations taken, null when none), the " +
            "current month (YYYY-MM), the day it is invoiced (1st of next month), the day it is debited (15th of next " +
            "month, null without a direct debit mandate in force for it) and whether an invoice is to pay by transfer. " +
            "Database only.",
    )
    @ApiResponses(
        ApiResponse(
            responseCode = "200", description = "Summary returned",
            content = [Content(schema = Schema(implementation = AssociationBillingSummaryDto::class))],
        ),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for this user", content = [Content()]),
    )
    fun summary(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<AssociationBillingSummaryDto> =
        ResponseEntity.ok(billingService.summary(UUID.fromString(principal.username)))
}
