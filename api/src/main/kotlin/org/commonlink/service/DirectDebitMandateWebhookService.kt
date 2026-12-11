package org.commonlink.service

import com.fasterxml.jackson.databind.ObjectMapper
import org.commonlink.entity.QontoMandateResponseKind
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.repository.QontoConnectionRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import java.util.UUID

/** What a received Qonto webhook turned into. */
enum class QontoWebhookOutcome {
    /** Signature missing or wrong (or no secret stored): nothing read, nothing kept (HTTP 401). */
    REJECTED,

    /** Unreadable body, another `type`, or a mandate id unknown to us: logged, nothing kept (HTTP 200). */
    IGNORED,

    /** A mandate of ours: the body was kept (`WEBHOOK`) and its re-read scheduled (HTTP 200). */
    MANDATE,
}

/**
 * Receives Qonto's `v1/sepa-direct-debit-mandates` webhooks (SEPA mandate sprint S3, decision 29). The only event is
 * `accepted` (mandate signed); the body is never believed: it is kept as is, then the mandate is re-read at Qonto and only
 * that re-read changes its state (sprint invariant). An unsigned or badly signed webhook is rejected and nothing is read.
 *
 * Qonto waits 1 second for a 2xx, then retries with an exponential backoff for several days: what runs here is the
 * signature check, one lookup and one insert; the re-read runs afterwards ([DirectDebitMandateWebhookProcessor]). Not
 * transactional on purpose: the body is stored in its own committed transaction ([QontoMandateResponseStore],
 * `REQUIRES_NEW`), so the asynchronous re-read always starts after that commit. Idempotent: a webhook received twice is
 * kept twice and re-read twice; the state moves once ([DirectDebitMandateStateApplier]).
 *
 * Never logs the body (it may hold a RUM), nor any value taken from it, nor the signature.
 */
@Service
class DirectDebitMandateWebhookService(
    private val connectionRepository: QontoConnectionRepository,
    private val signatureVerifier: QontoWebhookSignatureVerifier,
    private val mandateRepository: DirectDebitMandateRepository,
    private val responseStore: QontoMandateResponseStore,
    private val objectMapper: ObjectMapper,
    private val processor: DirectDebitMandateWebhookProcessor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** The webhook type of mandates, the only one CommonLink subscribes to in run 1. */
        const val MANDATE_TYPE = "v1/sepa-direct-debit-mandates"
    }

    /**
     * Checks the `X-Qonto-Signature` of [rawBody] against the secret of CommonLink's Qonto connection, then [accept]s it.
     *
     * @param rawBody The exact bytes Qonto sent.
     * @param signatureHeader Value of `X-Qonto-Signature`, or null when absent.
     */
    fun receive(rawBody: ByteArray, signatureHeader: String?): QontoWebhookOutcome {
        val secret = connectionRepository.findSingle()?.webhookSecret
        if (!signatureVerifier.isValid(rawBody, signatureHeader, secret)) return QontoWebhookOutcome.REJECTED
        return accept(rawBody)
    }

    /**
     * Handles a webhook body whose authenticity is established: by [receive] after the signature check, or by the demo
     * signing endpoint (`app.qonto.mock=true`, never under `prod`), so that both go through the same path. Never call it
     * with a body received from outside without [receive]'s check.
     *
     * A `v1/sepa-direct-debit-mandates` body whose `data.id` is one of our mandates is kept (`WEBHOOK`) and its re-read
     * scheduled; anything else is ignored without being kept.
     */
    fun accept(rawBody: ByteArray): QontoWebhookOutcome {
        val root = try {
            objectMapper.readTree(rawBody)
        } catch (ex: Exception) {
            log.warn("Unreadable Qonto webhook: ignored")
            return QontoWebhookOutcome.IGNORED
        }
        val type = root?.path("type")?.asText("").orEmpty()
        if (type != MANDATE_TYPE) {
            log.info("Qonto webhook of another type than {}: ignored", MANDATE_TYPE)
            return QontoWebhookOutcome.IGNORED
        }
        val qontoMandateId = root.path("data").path("id").asText("")
        val mandate = qontoMandateId.takeIf { it.isNotBlank() }?.let { mandateRepository.findByQontoMandateId(it) } ?: run {
            log.info("Qonto mandate webhook for a mandate unknown to CommonLink: ignored")
            return QontoWebhookOutcome.IGNORED
        }
        val mandateId = mandate.id!!
        responseStore.record(mandateId, QontoMandateResponseKind.WEBHOOK, null, String(rawBody, Charsets.UTF_8))
        processor.reRead(mandateId)
        log.info("Qonto mandate webhook for direct debit mandate {}: re-read scheduled", mandateId)
        return QontoWebhookOutcome.MANDATE
    }
}

/**
 * Asynchronous re-read of a mandate after its webhook was answered. A failure is reported, never thrown back; the
 * mandate reconciler ([DirectDebitMandateReconciler]) re-reads a mandate still awaiting its signature anyway.
 */
@Component
class DirectDebitMandateWebhookProcessor(
    private val mandateService: DirectDebitMandateService,
    private val technicalAlerts: ObjectProvider<TechnicalAlertService>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Re-reads mandate [mandateId] at Qonto and applies its state (idempotent). */
    @Async
    fun reRead(mandateId: UUID) {
        try {
            mandateService.reRead(mandateId)
        } catch (ex: DirectDebitMandateVanishedException) {
            log.warn("Direct debit mandate {} unknown at Qonto after its webhook", mandateId)
        } catch (ex: Exception) {
            log.warn("Re-read of direct debit mandate {} after its webhook failed: {}", mandateId, ex.javaClass.simpleName)
            technicalAlerts.ifAvailable?.reportFailure(
                TechnicalAlertKind.WEBHOOK_PROCESSING_FAILURE, "POST", "/api/public/webhooks/qonto/events", ex,
            )
        }
    }
}
