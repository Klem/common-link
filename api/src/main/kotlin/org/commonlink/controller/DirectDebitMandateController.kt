package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.commonlink.dto.DirectDebitMandateSignatureRequest
import org.commonlink.dto.DirectDebitMandateSignatureResponse
import org.commonlink.dto.DirectDebitMandateStateResponse
import org.commonlink.security.ClientIpResolver
import org.commonlink.service.DirectDebitMandateDocumentService
import org.commonlink.service.DirectDebitMandateService
import org.commonlink.service.DirectDebitMandateSignatureService
import org.commonlink.service.DirectDebitMandateStandingService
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
 * `POST /replacement` (account change, lapsed mandate) answers like `POST /signature`, except 409 `NO_ACTIVE_MANDATE`
 * without a signed mandate to replace (instead of `MANDATE_ALREADY_ACTIVE`).
 *
 * `POST /signature/resume` ("Reprendre la signature", S6.2) answers 200 with the link of the mandate awaiting its
 * signature, 409 `SIGNATURE_LINK_EXPIRED` (no link to reopen), `SIGNATURE_ALREADY_IN_PROGRESS` or
 * `MANDATE_ALREADY_ACTIVE`, 404 without association profile, 502 `QONTO_UNAVAILABLE`, 503 `QONTO_NOT_CONFIGURED`.
 *
 * `POST /revocation` answers 200 with the new state, 409 `NO_ACTIVE_MANDATE` (nothing to revoke),
 * `SIGNATURE_ALREADY_IN_PROGRESS`, `REVOCATION_BLOCKED_BY_CAMPAIGN` or `REVOCATION_BLOCKED_BY_INVOICE` (F6 bis), 422 `MANDATE_NOT_CANCELABLE`, 404 without association profile, 502
 * `QONTO_UNAVAILABLE`, 503 `QONTO_NOT_CONFIGURED`.
 *
 * `GET /` answers 200 with the state of the "Mandat de prélèvement" tab (database only), 404 without association profile.
 *
 * `GET /pdf` answers 200 with the stored PDF of the mandate the tab shows (signed, else revoked while it suspends the
 * collection), 404 `NO_ACTIVE_MANDATE` without one, 404 without association profile.
 */
@RestController
@RequestMapping("/api/association/direct-debit-mandate")
@Tag(name = "Direct debit mandate", description = "SEPA direct debit mandate of the association, signed on Qonto's page")
class DirectDebitMandateController(
    private val signatureService: DirectDebitMandateSignatureService,
    private val clientIpResolver: ClientIpResolver,
    private val documentService: DirectDebitMandateDocumentService,
    private val mandateService: DirectDebitMandateService,
    private val standingService: DirectDebitMandateStandingService,
) {

    /** State of the association's mandate for the "Mandat de prélèvement" tab: read from the database only. */
    @GetMapping
    @Operation(
        summary = "State of the SEPA direct debit mandate",
        description = "NONE, SIGNATURE_IN_PROGRESS, ACTIVE, LAPSED (36 months without a debit: publication refused, " +
            "collection not blocked) or REVOKED; collectSuspended tells whether a revocation suspends the collection " +
            "(REVOKED, or SIGNATURE_IN_PROGRESS after a revocation). Also whether a replacement awaits its signature, " +
            "the mandate shown (the signed one, else the revoked one while it suspends the collection: RUM, masked " +
            "account, date, signer, role, place, lapse date, last debit, revocation date, PDF), the request awaiting " +
            "its signature (date, signer, role), the last signer declared (to prefill the form) and CommonLink as " +
            "creditor (name, ICS). Never calls Qonto.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "State of the mandate"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for this user", content = [Content()]),
    )
    fun state(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<DirectDebitMandateStateResponse> =
        ResponseEntity.ok(standingService.stateFor(UUID.fromString(principal.username)))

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

    /**
     * "Reprendre la signature": reopens the link of the mandate awaiting its signature, never creates a new mandate
     * (a new one needs the declaration again, box ticked).
     */
    @PostMapping("/signature/resume")
    @Operation(
        summary = "Reopen the signing link of the SEPA direct debit mandate awaiting its signature",
        description = "Re-reads at Qonto the mandate awaiting its signature and returns its signing link while Qonto " +
            "offers it. Never creates a mandate: when the link is no longer offered (expired, declined, canceled), the " +
            "answer is 409 SIGNATURE_LINK_EXPIRED and the signer declares again through POST /signature or " +
            "POST /replacement.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Signing link"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for this user", content = [Content()]),
        ApiResponse(
            responseCode = "409",
            description = "SIGNATURE_LINK_EXPIRED: no link to reopen; SIGNATURE_ALREADY_IN_PROGRESS: the request is " +
                "still being created at Qonto; MANDATE_ALREADY_ACTIVE: signed meanwhile",
            content = [Content()],
        ),
        ApiResponse(responseCode = "502", description = "QONTO_UNAVAILABLE: Qonto refused or did not answer", content = [Content()]),
        ApiResponse(responseCode = "503", description = "QONTO_NOT_CONFIGURED: Qonto not connected", content = [Content()]),
    )
    fun resumeSignature(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<DirectDebitMandateSignatureResponse> =
        ResponseEntity.ok(DirectDebitMandateSignatureResponse(signatureService.resumeSignature(UUID.fromString(principal.username)).signUrl))

    /**
     * Requests the signature of a new mandate that replaces the signed one (account change, lapsed mandate; decisions
     * 14 and 26): same rules and trace as [requestSignature]. The signed mandate stays in force until the new one is
     * signed; it is then replaced and canceled at Qonto.
     */
    @PostMapping("/replacement")
    @Operation(
        summary = "Request the signature of a mandate replacing the signed one",
        description = "Account change or lapsed mandate. Same checks, trace and signing link as the signature request; " +
            "requires a signed mandate, which stays in force until the new one is signed, then is canceled at Qonto.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Signing link"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for this user", content = [Content()]),
        ApiResponse(
            responseCode = "409",
            description = "Donation collection not set up yet; or NO_ACTIVE_MANDATE; or SIGNATURE_ALREADY_IN_PROGRESS",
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
    fun requestReplacement(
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
            replacement = true,
        )
        return ResponseEntity.ok(DirectDebitMandateSignatureResponse(link.signUrl))
    }

    /**
     * Revokes the association's mandate (decisions 17 and 28): cancels at Qonto the mandate awaiting its signature, then
     * the signed one. Collection is then suspended. Returns the new state.
     */
    @PostMapping("/revocation")
    @Operation(
        summary = "Revoke the SEPA direct debit mandate",
        description = "Cancels at Qonto the mandate awaiting its signature, if any, then the signed one: collection is " +
            "suspended and the next publication requires a new mandate. Refused (409) while a signed mandate must " +
            "stay in force: a campaign published or paused, an invoice not paid, a donation still to bill. When Qonto " +
            "refuses (a debit being processed): 422 MANDATE_NOT_CANCELABLE, the mandate stays in force.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "New state of the mandate"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for this user", content = [Content()]),
        ApiResponse(
            responseCode = "409",
            description = "NO_ACTIVE_MANDATE: nothing to revoke; SIGNATURE_ALREADY_IN_PROGRESS: a request is being " +
                "created; REVOCATION_BLOCKED_BY_CAMPAIGN: a campaign is published or paused; REVOCATION_BLOCKED_BY_INVOICE: " +
                "an invoice is not paid or a donation is still to bill",
            content = [Content()],
        ),
        ApiResponse(
            responseCode = "422",
            description = "MANDATE_NOT_CANCELABLE: Qonto refuses to cancel the mandate now",
            content = [Content()],
        ),
        ApiResponse(responseCode = "502", description = "QONTO_UNAVAILABLE: Qonto refused or did not answer", content = [Content()]),
        ApiResponse(responseCode = "503", description = "QONTO_NOT_CONFIGURED: Qonto not connected", content = [Content()]),
    )
    fun revoke(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<DirectDebitMandateStateResponse> {
        val userId = UUID.fromString(principal.username)
        mandateService.revoke(userId)
        return ResponseEntity.ok(standingService.stateFor(userId))
    }

    /**
     * « Annuler cette demande » (Q6): cancels at Qonto the mandate awaiting its signature; the signed mandate, if any,
     * stays in force. Returns the new state.
     */
    @PostMapping("/signature/cancellation")
    @Operation(
        summary = "Cancel the SEPA direct debit mandate request awaiting its signature",
        description = "Cancels at Qonto the mandate awaiting its signature (first signature, new signature after a " +
            "revocation, or replacement). The signed mandate, if any, stays in force; nothing is suspended and no " +
            "invoice changes. The signer then declares again through POST /signature or POST /replacement.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "New state of the mandate"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(responseCode = "404", description = "No association profile for this user", content = [Content()]),
        ApiResponse(
            responseCode = "409",
            description = "NO_PENDING_REQUEST: no mandate awaits its signature; SIGNATURE_ALREADY_IN_PROGRESS: the " +
                "request is still being created at Qonto",
            content = [Content()],
        ),
        ApiResponse(
            responseCode = "422",
            description = "MANDATE_NOT_CANCELABLE: Qonto refuses to cancel the mandate now",
            content = [Content()],
        ),
        ApiResponse(responseCode = "502", description = "QONTO_UNAVAILABLE: Qonto refused or did not answer", content = [Content()]),
        ApiResponse(responseCode = "503", description = "QONTO_NOT_CONFIGURED: Qonto not connected", content = [Content()]),
    )
    fun cancelRequest(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<DirectDebitMandateStateResponse> {
        val userId = UUID.fromString(principal.username)
        mandateService.cancelRequest(userId)
        return ResponseEntity.ok(standingService.stateFor(userId))
    }

    /** The PDF of the mandate the tab shows (signed, else revoked), as stored when it was signed: database only. */
    @GetMapping("/pdf", produces = [MediaType.APPLICATION_PDF_VALUE])
    @Operation(
        summary = "Download the PDF of the SEPA direct debit mandate shown in the tab",
        description = "The PDF produced by CommonLink when the mandate was signed (RUM, masked account, creditor and " +
            "ICS, signer, date and place), for the signed mandate, else the revoked one while it suspends the " +
            "collection. Never regenerated. Not the text signed on Qonto's page.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "The PDF, as an attachment"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not an association", content = [Content()]),
        ApiResponse(
            responseCode = "404",
            description = "NO_ACTIVE_MANDATE: no signed mandate nor revoked one suspending the collection, or no PDF " +
                "for it; or no association profile for this user",
            content = [Content()],
        ),
    )
    fun downloadPdf(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<ByteArray> {
        val pdf = documentService.currentPdf(UUID.fromString(principal.username))
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${pdf.fileName}\"")
            .body(pdf.pdfBytes)
    }
}
