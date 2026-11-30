package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.commonlink.dto.CreatePayoutRequest
import org.commonlink.dto.PayoutBlockingReasonsDto
import org.commonlink.dto.PayoutDto
import org.commonlink.dto.PayoutSummaryDto
import org.commonlink.dto.PageResponse
import org.commonlink.dto.toPageResponse
import org.commonlink.service.PayoutProofService
import org.commonlink.service.PayoutService
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/campaigns/{campaignId}/payments")
@Tag(name = "Payouts", description = "Campaign outgoing payments (payouts)")
class PayoutController(
    private val payoutService: PayoutService,
    private val payoutProofService: PayoutProofService,
) {

    @PostMapping
    @Operation(summary = "Create a payout", description = "Creates a new PENDING payout for a campaign.")
    @ApiResponses(
        ApiResponse(responseCode = "201", description = "Payout created",
            content = [Content(schema = Schema(implementation = PayoutDto::class))]),
        ApiResponse(responseCode = "400", description = "Validation error", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Campaign, payee, or IBAN not found", content = [Content()]),
        ApiResponse(responseCode = "409", description = "Payout blocked. When the available balance is the only " +
            "reason, the body carries `code: FUNDS_NOT_AVAILABLE` and `disbursable` (amount still usable); " +
            "otherwise no `code` (see GET blocking-reasons), or payouts are disabled on this environment.",
            content = [Content()]),
    )
    fun create(
        @PathVariable campaignId: UUID,
        @Valid @RequestBody request: CreatePayoutRequest,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PayoutDto> {
        val result = payoutService.create(campaignId, request, UUID.fromString(principal.username))
        return ResponseEntity.status(HttpStatus.CREATED).body(result)
    }

    @PostMapping("/{payoutId}/confirm")
    @Operation(summary = "Confirm a payout", description = "Transitions a PENDING payout to CONFIRMED and enqueues an on-chain job.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Payout confirmed",
            content = [Content(schema = Schema(implementation = PayoutDto::class))]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Payout not found", content = [Content()]),
        ApiResponse(responseCode = "409", description = "Payout is not in PENDING status, has a transfer in " +
            "progress, or is no longer covered by the confirmable balance: the latter carries " +
            "`code: FUNDS_NOT_AVAILABLE` and `disbursable` (amount still usable).", content = [Content()]),
    )
    fun confirm(
        @PathVariable campaignId: UUID,
        @PathVariable payoutId: UUID,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PayoutDto> =
        ResponseEntity.ok(payoutService.confirm(campaignId, payoutId, UUID.fromString(principal.username)))

    @PostMapping("/{payoutId}/cancel")
    @Operation(
        summary = "Cancel a payout",
        description = "Cancels a PENDING payout with no Bridge transfer in progress; its amount is no longer reserved.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Payout cancelled",
            content = [Content(schema = Schema(implementation = PayoutDto::class))]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Payout not found", content = [Content()]),
        ApiResponse(responseCode = "409", description = "Payout is not PENDING or has a transfer in progress", content = [Content()]),
        ApiResponse(responseCode = "502", description = "Its Bridge payment link could not be revoked", content = [Content()]),
    )
    fun cancel(
        @PathVariable campaignId: UUID,
        @PathVariable payoutId: UUID,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PayoutDto> =
        ResponseEntity.ok(payoutService.cancel(campaignId, payoutId, UUID.fromString(principal.username)))

    @GetMapping
    @Operation(summary = "List payouts", description = "Returns a paginated list of payouts for a campaign, newest first.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Payout list returned", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Campaign not found", content = [Content()]),
    )
    fun list(
        @PathVariable campaignId: UUID,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PageResponse<PayoutDto>> {
        val pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        return ResponseEntity.ok(payoutService.list(campaignId, UUID.fromString(principal.username), pageable).toPageResponse())
    }

    @GetMapping("/{payoutId}")
    @Operation(summary = "Get a payout", description = "Returns a single payout by ID.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Payout returned",
            content = [Content(schema = Schema(implementation = PayoutDto::class))]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Payout not found", content = [Content()]),
    )
    fun get(
        @PathVariable campaignId: UUID,
        @PathVariable payoutId: UUID,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PayoutDto> =
        ResponseEntity.ok(payoutService.get(campaignId, payoutId, UUID.fromString(principal.username)))

    @GetMapping("/summary")
    @Operation(summary = "Get payout summary", description = "Returns aggregated KPIs for the Payments tab.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Summary returned",
            content = [Content(schema = Schema(implementation = PayoutSummaryDto::class))]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Campaign not found", content = [Content()]),
    )
    fun summary(
        @PathVariable campaignId: UUID,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PayoutSummaryDto> =
        ResponseEntity.ok(payoutService.getSummary(campaignId, UUID.fromString(principal.username)))

    @GetMapping("/blocking-reasons")
    @Operation(
        summary = "Get payout blocking reasons",
        description = "Returns the business rules currently preventing this amount/IBAN combination from being paid out.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Blocking reasons returned (empty if not blocked)",
            content = [Content(schema = Schema(implementation = PayoutBlockingReasonsDto::class))]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Campaign or IBAN not found", content = [Content()]),
    )
    fun blockingReasons(
        @PathVariable campaignId: UUID,
        @RequestParam payeeIbanId: UUID,
        @RequestParam amount: BigDecimal,
        @RequestParam(defaultValue = "") label: String,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PayoutBlockingReasonsDto> =
        ResponseEntity.ok(
            PayoutBlockingReasonsDto(
                payoutService.computeBlockingReasons(campaignId, payeeIbanId, amount, label, UUID.fromString(principal.username))
            )
        )

    /**
     * Creates, replaces or deletes the proof (« justificatif ») of a payout, whatever its status — PUT semantics, see
     * [PayoutProofService.saveProof]: date and reference are overwritten, a new file replaces the stored one, no file
     * keeps it unless [removeFile] drops it (« Retirer le fichier »), and the proof is deleted when nothing is left.
     *
     * @param campaignId Campaign owning the payout.
     * @param payoutId The payout to prove.
     * @param date Proof document date, ISO `yyyy-MM-dd`; absent or empty clears it, unparseable gives 400.
     * @param reference Proof document reference; trimmed, blank clears it, more than 100 characters gives 422.
     * @param file New proof file (PDF, JPEG or PNG, 10 MB max); absent or empty keeps the stored one.
     * @param removeFile `true` drops the stored file (no-op without one); with a new [file] gives 422
     *   `PROOF_REMOVE_AND_REPLACE_FILE`; absent means `false`, not a boolean gives 400.
     * @param principal Authenticated association user (User UUID).
     * @return the payout with its proof (`proof: null` once deleted).
     */
    @PutMapping("/{payoutId}/proof", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @Operation(
        summary = "Save a payout proof",
        description = "Creates, replaces or deletes the proof of a payout, whatever its status (PENDING included, " +
            "so the issuance form can attach it right after issuing the payout): date and reference are " +
            "overwritten (absent or blank clears them), a new file replaces the stored one, no file keeps it, " +
            "removeFile=true drops it (never together with a new file). When date, reference and file are all empty " +
            "the proof is deleted. Stored as-is, not verified by CommonLink.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Proof saved or deleted; the payout is returned with it",
            content = [Content(schema = Schema(implementation = PayoutDto::class))]),
        ApiResponse(responseCode = "400", description = "Unparseable date, or removeFile not a boolean", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Payout not found", content = [Content()]),
        ApiResponse(responseCode = "413", description = "Request larger than the multipart limit", content = [Content()]),
        ApiResponse(responseCode = "422", description = "code PROOF_REFERENCE_TOO_LONG: reference longer than 100 " +
            "characters; code PROOF_FILE_REJECTED: file not a PDF / JPEG / PNG, larger than 10 MB, or whose bytes do " +
            "not match its type; code PROOF_REMOVE_AND_REPLACE_FILE: removeFile=true sent with a new file",
            content = [Content()]),
    )
    fun saveProof(
        @PathVariable campaignId: UUID,
        @PathVariable payoutId: UUID,
        @Parameter(description = "Proof document date, ISO yyyy-MM-dd")
        @RequestParam("date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
        @Parameter(description = "Proof document reference (e.g. invoice number), 100 characters max")
        @RequestParam("reference", required = false) reference: String?,
        @Parameter(description = "Proof file: PDF, JPEG or PNG, 10 MB max")
        @RequestParam("file", required = false) file: MultipartFile?,
        @Parameter(description = "true drops the stored file (Retirer le fichier); never together with a new file")
        @RequestParam("removeFile", required = false, defaultValue = "false") removeFile: Boolean,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<PayoutDto> =
        ResponseEntity.ok(
            payoutProofService.saveProof(
                campaignId, payoutId, UUID.fromString(principal.username), date, reference, file, removeFile,
            )
        )

    /**
     * Streams the proof file of a payout, as an attachment whose UTF-8 file name survives the header (RFC 5987
     * `filename*`), like [AssociationDocumentController.downloadDocument].
     *
     * @param campaignId Campaign owning the payout.
     * @param payoutId The proven payout.
     * @param principal Authenticated association user (User UUID).
     * @return the raw file with its content type and file name.
     */
    @GetMapping("/{payoutId}/proof/file")
    @Operation(summary = "Download a payout proof file", description = "Returns the proof file of a payout as an attachment.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "File content returned"),
        ApiResponse(responseCode = "401", description = "Missing or invalid JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Payout not found, or it has no proof file", content = [Content()]),
    )
    fun downloadProofFile(
        @PathVariable campaignId: UUID,
        @PathVariable payoutId: UUID,
        @AuthenticationPrincipal principal: UserDetails,
    ): ResponseEntity<ByteArray> {
        val file = payoutProofService.downloadFile(campaignId, payoutId, UUID.fromString(principal.username))
        val headers = HttpHeaders()
        headers.contentType = MediaType.parseMediaType(file.contentType)
        headers.contentDisposition = ContentDisposition.attachment()
            .filename(file.fileName, StandardCharsets.UTF_8)
            .build()
        return ResponseEntity.ok().headers(headers).body(file.content)
    }
}
