package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.commonlink.dto.QontoAuthorizationResponse
import org.commonlink.dto.QontoConnectionResponse
import org.commonlink.service.QontoConnectionService
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Curator space, "Qonto" page: OAuth connection of CommonLink's own Qonto organization (decision n°31 of the SEPA
 * mandate sprint). **CURATOR only** (route matcher in [org.commonlink.security.SecurityConfig] and
 * [PreAuthorize]), without the `ADMIN` role the other admin routes accept.
 *
 * - `GET /api/admin/qonto/connection` → 200 [QontoConnectionResponse] (database only, no call to Qonto).
 * - `POST /api/admin/qonto/connection/authorize` → 200 [QontoAuthorizationResponse]; 503 `QONTO_NOT_CONFIGURED`.
 * - 401 without JWT, 403 for any other role.
 *
 * The OAuth callback itself is public: [QontoOAuthCallbackController].
 */
@RestController
@RequestMapping("/api/admin/qonto")
@Tag(name = "Admin · Qonto", description = "CURATOR-only OAuth connection of CommonLink's Qonto organization.")
@PreAuthorize("hasRole('CURATOR')")
class AdminQontoController(
    private val connectionService: QontoConnectionService,
) {

    /** The Qonto connection as stored: state, granted and missing scopes, webhook subscription. */
    @GetMapping("/connection")
    @Operation(
        summary = "Qonto connection state",
        description = "Reads the database only: connection state, who connected it, granted and missing scopes, " +
            "webhook subscription state, demo mode.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Connection state"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not a curator", content = [Content()]),
    )
    fun connection(): ResponseEntity<QontoConnectionResponse> = ResponseEntity.ok(connectionService.status())

    /**
     * Starts "Connecter Qonto": issues a single-use `state` bound to the curator (10 minutes) and returns the URL the
     * browser opens.
     */
    @PostMapping("/connection/authorize")
    @Operation(
        summary = "Start the Qonto OAuth authorization",
        description = "Returns Qonto's authorization URL (or, in demo mode, our own callback with a demo code). " +
            "The browser opens it; Qonto then redirects to the public callback.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Authorization URL"),
        ApiResponse(responseCode = "401", description = "No JWT", content = [Content()]),
        ApiResponse(responseCode = "403", description = "Not a curator", content = [Content()]),
        ApiResponse(responseCode = "503", description = "QONTO_NOT_CONFIGURED: OAuth application not configured", content = [Content()]),
    )
    fun authorize(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<QontoAuthorizationResponse> {
        val curatorId = UUID.fromString(principal.username)
        return ResponseEntity.ok(QontoAuthorizationResponse(connectionService.authorizationUrl(curatorId)))
    }
}
