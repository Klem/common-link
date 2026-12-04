package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.commonlink.dto.DirectDebitMandateSignatureRequest
import org.commonlink.dto.DirectDebitMandateSignatureResponse
import org.commonlink.security.ClientIpResolver
import org.commonlink.service.DirectDebitMandateDocumentService
import org.commonlink.service.DirectDebitMandateSignatureService
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * SEPA direct debit mandate of the connected association (SEPA mandate sprint), role ASSOCIATION
 * (`/api/association/` in `SecurityConfig`). The association is the one of the connected user: no path parameter, so
 * no other association can be reached.
 *
 * `POST /signature` answers:
 * - 200 with Qonto's signing link;
 * - 422 with a `code` for each signer rule (`SIGNER_NAME_REQUIRED`, `SIGNER_NAME_TOO_LONG`, `SIGNER_ROLE_REQUIRED`,
 *   `SIGNER_ROLE_TOO_LONG`, `SIGNATURE_PLACE_REQUIRED`, `SIGNATURE_PLACE_TOO_LONG`, `AUTHORISATION_REQUIRED`);
 * - 409 without code while "Encaissement des dons" is not done, 409 `MANDATE_ALREADY_ACTIVE`, 409
 *   `SIGNATURE_ALREADY_IN_PROGRESS`;
 * - 404 when the user has no association profile;
 * - 502 `QONTO_UNAVAILABLE`, 503 `QONTO_NOT_CONFIGURED`.
 *
 * `GET /pdf` answers 200 with the stored PDF of the signed mandate, 404 `NO_ACTIVE_MANDATE` without one, 404 without
 * association profile.
 */
@RestController
@RequestMapping("/api/association/direct-debit-mandate")
@Tag(name = "Direct debit mandate", description = "SEPA direct debit mandate of the association, signed on Qonto's page")
class DirectDebitMandateController(
    private val signatureService: DirectDebitMandateSignatureService,
    private val clientIpResolver: ClientIpResolver,
    private val documentService: DirectDebitMandateDocumentService,
) {

    /**
     * Records the signature request (signer, place, box, time, IP) and returns the link of Qonto's signing page. A
     * pending link is reused when the same person asks again under the same name, role and place.
     */
    @PostMapping("/signature")
    @Operation(
        summary = "Request the signature of the SEPA direct debit mandate",
        description = "Checks the signer declaration, records it with the connected user, time and IP, makes sure the " +
            "association is a Qonto client, creates the mandate at Qonto and returns its signing link. The signature " +
            "happens on Qonto's page only, which does not ask for the place of signature: it is declared here. A " +
            "link still awaiting its signature is reused for the same person under the same name, role and place; " +
            "otherwise it is canceled and a new mandate is created.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Signing link"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for this user", content = [Content()]),
        ApiResponse(
            responseCode = "409",
            description = "Donation collection not set up yet; or MANDATE_ALREADY_ACTIVE; or SIGNATURE_ALREADY_IN_PROGRESS",
            content = [Content()],
        ),
        ApiResponse(
            responseCode = "422",
            description = "SIGNER_NAME_REQUIRED, SIGNER_NAME_TOO_LONG, SIGNER_ROLE_REQUIRED, SIGNER_ROLE_TOO_LONG, " +
                "SIGNATURE_PLACE_REQUIRED, SIGNATURE_PLACE_TOO_LONG or AUTHORISATION_REQUIRED",
            content = [Content()],
        ),
        ApiResponse(responseCode = "502", description = "QONTO_UNAVAILABLE: Qonto refused or did not answer", content = [Content()]),
        ApiResponse(responseCode = "503", description = "QONTO_NOT_CONFIGURED: Qonto not connected", content = [Content()]),
    )
    fun requestSignature(
        @AuthenticationPrincipal principal: UserDetails,
        @RequestBody body: DirectDebitMandateSignatureRequest,
        request: HttpServletRequest,
    ): ResponseEntity<DirectDebitMandateSignatureResponse> {
        val link = signatureService.requestSignature(
            userId = UUID.fromString(principal.username),
            signerName = body.signerName,
            signerRole = body.signerRole,
            signaturePlace = body.signaturePlace,
            authorised = body.authorised == true,
            ip = clientIpResolver.resolve(request),
        )
        return ResponseEntity.ok(DirectDebitMandateSignatureResponse(link.signUrl))
    }

    /** The PDF of the association's signed mandate, as stored when it was signed: read from the database only. */
    @GetMapping("/pdf", produces = [MediaType.APPLICATION_PDF_VALUE])
    @Operation(
        summary = "Download the PDF of the signed SEPA direct debit mandate",
        description = "The PDF produced by CommonLink when the active mandate was signed (RUM, masked account, creditor " +
            "and ICS, signer, date and place). Never regenerated. Not the text signed on Qonto's page.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "The PDF, as an attachment"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(
            responseCode = "404",
            description = "NO_ACTIVE_MANDATE: no signed mandate, or no PDF for it; or no association profile for this user",
            content = [Content()],
        ),
    )
    fun downloadPdf(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<ByteArray> {
        val pdf = documentService.activePdf(UUID.fromString(principal.username))
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${pdf.fileName}\"")
            .body(pdf.pdfBytes)
    }
}
