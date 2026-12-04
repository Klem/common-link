package org.commonlink.controller

import com.fasterxml.jackson.databind.ObjectMapper
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.commonlink.service.DirectDebitMandateWebhookService
import org.commonlink.service.FakeQontoGateway
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Drives [FakeQontoGateway] in demo mode (`app.qonto.mock=true`), never under `prod`: the bean does not exist otherwise,
 * so these routes answer 404. Stands in for Qonto's signing page: a demo mandate's `sign_url` points here.
 *
 * The signature is a GET although it writes (demo mandate signed, webhook kept, re-read): it is the link the browser
 * opens, like Qonto's page, and exists in demo mode only.
 */
@RestController
@RequestMapping("/api/public/dev/qonto")
@Profile("!prod")
@ConditionalOnProperty(prefix = "app.qonto", name = ["mock"], havingValue = "true")
@Tag(
    name = "Dev · Qonto mock",
    description = "Local / E2E only (app.qonto.mock=true, never under prod): simulates Qonto-side events against the " +
        "fake Qonto gateway. Absent (404) otherwise.",
)
class QontoMockController(
    private val fake: FakeQontoGateway,
    private val webhookService: DirectDebitMandateWebhookService,
    private val objectMapper: ObjectMapper,
) {

    /**
     * Signs demo mandate [id] (Qonto's id), as the association would on Qonto's page, then delivers the `accepted`
     * webhook Qonto would send through [DirectDebitMandateWebhookService.accept], the path of the real receiver after
     * its signature check. Ends like Qonto's page: a text asking to close the tab (no return to CommonLink).
     */
    @GetMapping("/mandates/{id}/sign", produces = [MediaType.TEXT_PLAIN_VALUE])
    @Operation(
        summary = "Mock: sign a demo SEPA direct debit mandate",
        description = "The sign_url of a demo mandate. Moves it to approved, then delivers the accepted webhook, " +
            "which schedules the re-read that applies the signature.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Signed; the tab can be closed", content = [Content()]),
        ApiResponse(responseCode = "404", description = "Unknown mandate, not awaiting its signature, or mock mode disabled", content = [Content()]),
    )
    fun sign(@PathVariable id: String): ResponseEntity<String> {
        if (!fake.sign(id)) return ResponseEntity.notFound().build()
        webhookService.accept(objectMapper.writeValueAsBytes(acceptedWebhook(id)))
        return ResponseEntity.ok("Demo mandate signed. You can close this tab.")
    }

    /**
     * The `accepted` webhook of mandate [mandateId], shaped like Qonto's documented example (whose `status` is
     * `signed`: the body is never believed, the re-read gives `approved`).
     */
    private fun acceptedWebhook(mandateId: String): Map<String, Any?> {
        val now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()
        return linkedMapOf(
            "id" to UUID.randomUUID().toString(),
            "type" to DirectDebitMandateWebhookService.MANDATE_TYPE,
            "created_at" to now,
            "data" to linkedMapOf(
                "event" to "accepted",
                "id" to mandateId,
                "status" to "signed",
                "mandate_signature_date" to now,
            ),
        )
    }
}
