package org.commonlink.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.commonlink.service.DirectDebitMandateWebhookService
import org.commonlink.service.QontoWebhookOutcome
import org.commonlink.service.TechnicalAlertKind
import org.commonlink.service.TechnicalAlertService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Receives Qonto's webhooks on `app.qonto.webhook-url` (SEPA mandate sprint S3, decision 29). Authenticity rests on the
 * `X-Qonto-Signature` HMAC of the raw body (Qonto publishes no source IP), and no state is ever taken from the body: a
 * mandate is re-read at Qonto afterwards ([DirectDebitMandateWebhookService]).
 *
 * - Signature missing or wrong → 401, nothing read.
 * - Anything else that could be handled → 200 at once (Qonto waits 1 second), the re-read runs afterwards.
 * - Failure before the body is kept (database down…) → 500 and a technical alert: Qonto retries for several days.
 *
 * The body and the signature are never logged.
 */
@RestController
@RequestMapping("/api/public/webhooks/qonto")
@Tag(name = "Webhooks")
class QontoWebhookController(
    private val webhookService: DirectDebitMandateWebhookService,
    private val technicalAlerts: ObjectProvider<TechnicalAlertService>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Accepts a signed Qonto webhook; see the class description for the answers. */
    @PostMapping("/events")
    @Operation(
        summary = "Qonto webhook",
        description = "Called by Qonto only, signed with X-Qonto-Signature (HMAC-SHA256 of the raw body with the " +
            "subscription's secret). v1/sepa-direct-debit-mandates events of CommonLink's mandates are kept as received, " +
            "then the mandate is re-read at Qonto (asynchronously); anything else is ignored without being kept.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Received (processed or ignored)", content = [Content()]),
        ApiResponse(responseCode = "401", description = "Signature missing or invalid", content = [Content()]),
        ApiResponse(responseCode = "500", description = "Not processed; Qonto retries", content = [Content()]),
    )
    fun receive(
        @RequestBody(required = false) body: ByteArray?,
        @RequestHeader(name = "X-Qonto-Signature", required = false) signature: String?,
    ): ResponseEntity<Void> {
        val outcome = try {
            webhookService.receive(body ?: ByteArray(0), signature)
        } catch (ex: Exception) {
            log.error("Qonto webhook processing failed: {}", ex.javaClass.simpleName)
            technicalAlerts.ifAvailable?.reportFailure(
                TechnicalAlertKind.WEBHOOK_PROCESSING_FAILURE, "POST", "/api/public/webhooks/qonto/events", ex,
            )
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build()
        }
        if (outcome == QontoWebhookOutcome.REJECTED) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.ok().build()
    }
}
