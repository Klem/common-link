package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoOAuthStateInvalidException
import org.commonlink.exception.QontoWrongOrganizationException
import org.commonlink.service.QontoConnectionService
import org.commonlink.service.QontoWebhookSubscriptionOutcome
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI

/**
 * Public OAuth callback of "Connecter Qonto": `GET /api/public/webhooks/qonto` is the `redirect_uri` declared on the
 * Qonto application (same layout as Mollie Connect's callback). Qonto sends the curator's browser here with `code` and
 * `state` (or `error`); the answer is always a 302 to the curator page `{app.qonto.redirect-base-url}/admin/qonto`:
 *
 * - `?qonto=connected&webhook=subscribed|not-configured|failed`;
 * - `?qonto=error&reason=denied|missing-params|state-invalid|exchange-failed`;
 * - `?qonto=error&reason=wrong-organization&organization=<id>`: Qonto was authorized on an organization that is not
 *   CommonLink's (audit M1); nothing stored, the id Qonto returned is shown to the curator (absent when Qonto gave none).
 *
 * Under `/api/public/`, hence `permitAll()`: the `state` (single use, 10 minutes, bound to the curator who clicked)
 * is what authenticates the callback. Never logs the code nor the state.
 */
@RestController
@RequestMapping("/api/public/webhooks/qonto")
@Tag(name = "Public · Qonto OAuth callback", description = "Public return point of Qonto's authorization page, authenticated by the single-use state.")
class QontoOAuthCallbackController(
    private val connectionService: QontoConnectionService,
    private val properties: QontoProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Exchanges the authorization code and redirects the browser to the curator page.
     *
     * @param code Authorization code (absent when the curator denied).
     * @param state CSRF state issued by `POST /api/admin/qonto/connection/authorize`.
     * @param error OAuth error (e.g. `access_denied`).
     */
    @GetMapping
    @Operation(
        summary = "Qonto OAuth callback (public)",
        description = "Called by the curator's browser after the Qonto authorization. Always redirects to the curator page: " +
            "?qonto=connected&webhook=subscribed|not-configured|failed, or ?qonto=error&reason=denied|missing-params|" +
            "state-invalid|exchange-failed|wrong-organization (wrong-organization: the authorized Qonto organization is " +
            "not CommonLink's, nothing stored, its id in &organization=).",
    )
    @ApiResponses(
        ApiResponse(responseCode = "302", description = "Redirect to the curator Qonto page", content = [Content()]),
    )
    fun callback(
        @RequestParam(required = false) code: String?,
        @RequestParam(required = false) state: String?,
        @RequestParam(required = false) error: String?,
    ): ResponseEntity<Void> {
        val query: Map<String, String> = when {
            error != null -> {
                log.warn("Qonto authorization denied or failed: {}", error.filter { it.isLetterOrDigit() || it == '_' }.take(MAX_ERROR_LENGTH))
                mapOf("qonto" to "error", "reason" to "denied")
            }
            code.isNullOrBlank() || state.isNullOrBlank() -> {
                log.warn("Qonto callback without code or state")
                mapOf("qonto" to "error", "reason" to "missing-params")
            }
            else -> try {
                val outcome = connectionService.handleCallback(code, state)
                mapOf("qonto" to "connected", "webhook" to webhookParam(outcome))
            } catch (ex: QontoOAuthStateInvalidException) {
                log.warn("Qonto callback refused: {}", ex.message)
                mapOf("qonto" to "error", "reason" to "state-invalid")
            } catch (ex: QontoWrongOrganizationException) {
                // Already logged by the service (curator id only); the organization id goes to the curator page.
                val received = ex.receivedOrganizationId?.let(::sanitizeOrganizationId)?.takeIf { it.isNotEmpty() }
                buildMap {
                    put("qonto", "error")
                    put("reason", "wrong-organization")
                    received?.let { put("organization", it) }
                }
            } catch (ex: QontoException) {
                log.warn("Qonto code exchange failed: {}", ex.javaClass.simpleName)
                mapOf("qonto" to "error", "reason" to "exchange-failed")
            }
        }
        val builder = UriComponentsBuilder.fromUriString("${properties.redirectBaseUrl}/admin/qonto")
        query.forEach { (k, v) -> builder.queryParam(k, v) }
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(builder.build().toUriString())).build()
    }

    /** Value of the `webhook` query parameter sent back to the front for [outcome]. */
    private fun webhookParam(outcome: QontoWebhookSubscriptionOutcome): String = when (outcome) {
        QontoWebhookSubscriptionOutcome.SUBSCRIBED -> "subscribed"
        QontoWebhookSubscriptionOutcome.NOT_CONFIGURED -> "not-configured"
        QontoWebhookSubscriptionOutcome.FAILED -> "failed"
    }

    /**
     * A Qonto organization id (a UUID) reduced to ASCII letters, digits and hyphens, then cut, before it goes into the
     * redirect URL: the value comes from Qonto and is put in a query string unencoded.
     */
    private fun sanitizeOrganizationId(id: String): String =
        id.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }.take(MAX_ORGANIZATION_ID_LENGTH)

    private companion object {
        /** An OAuth error code is short; it is reduced to letters, digits and underscores, then cut, before logging. */
        const val MAX_ERROR_LENGTH = 64

        /** Longest organization id sent back to the curator page (a UUID has 36 characters). */
        const val MAX_ORGANIZATION_ID_LENGTH = 64
    }
}
