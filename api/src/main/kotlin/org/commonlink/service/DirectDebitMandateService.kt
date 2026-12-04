package org.commonlink.service

import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.repository.DirectDebitMandateRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Operations on an existing SEPA direct debit mandate, by its id (SEPA mandate sprint S3): the re-read at Qonto that
 * follows a webhook or the reconciler, and the cancellation (its endpoint comes with S6.1, which checks who may cancel).
 *
 * Not transactional on purpose, like [DirectDebitMandateSignatureService]: the access token is renewed under a row lock
 * that must not join a caller's transaction, no HTTP call runs inside a transaction, and each write goes through its own
 * bean ([DirectDebitMandateQontoSync]).
 */
@Service
class DirectDebitMandateService(
    private val mandateRepository: DirectDebitMandateRepository,
    private val tokenManager: QontoTokenManager,
    private val sync: DirectDebitMandateQontoSync,
    private val technicalAlerts: ObjectProvider<TechnicalAlertService>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Re-reads mandate [mandateId] at Qonto and applies what Qonto says (the only way a mandate changes state after its
     * creation). A mandate not created at Qonto yet (no Qonto id) is left as is.
     *
     * @return the transition; unchanged when nothing moved.
     * @throws NotFoundException when the mandate does not exist.
     * @throws QontoNotConfiguredException when Qonto is not connected (none, or BROKEN).
     * @throws DirectDebitMandateVanishedException when Qonto answers 404 (alert raised, pending mandate closed).
     * @throws QontoException when Qonto refuses otherwise or does not answer.
     */
    fun reRead(mandateId: UUID): DirectDebitMandateTransition {
        val mandate = mandateRepository.findById(mandateId)
            .orElseThrow { NotFoundException("Direct debit mandate not found: $mandateId") }
        val qontoMandateId = mandate.qontoMandateId
            ?: return DirectDebitMandateTransition(mandateId, mandate.status, mandate.status)
        return sync.reRead(mandateId, qontoMandateId, accessToken()).second
    }

    /**
     * Cancels mandate [mandateId] at Qonto (answer kept), then re-reads it for its status (decision 28). Checks no
     * ownership: the caller (S6.1 endpoint) does.
     *
     * @return the transition of the re-read (`CANCELED` when Qonto took the cancellation).
     * @throws NotFoundException when the mandate does not exist.
     * @throws DirectDebitMandateNotCancelableException when the mandate never reached Qonto, or Qonto answers
     *   `mandate_not_cancelable` (422 `MANDATE_NOT_CANCELABLE`).
     * @throws QontoNotConfiguredException when Qonto is not connected (503).
     * @throws DirectDebitMandateVanishedException when Qonto answers 404 (502, alert raised).
     * @throws DirectDebitMandateUpstreamException when Qonto refuses otherwise or does not answer (502, alert raised).
     */
    fun cancel(mandateId: UUID): DirectDebitMandateTransition {
        val mandate = mandateRepository.findById(mandateId)
            .orElseThrow { NotFoundException("Direct debit mandate not found: $mandateId") }
        val qontoMandateId = mandate.qontoMandateId
            ?: throw DirectDebitMandateNotCancelableException("This direct debit mandate was never created at Qonto")
        try {
            val transition = sync.cancel(mandateId, qontoMandateId, accessToken())
            log.info("Direct debit mandate {} cancellation: {} -> {}", mandateId, transition.from, transition.to)
            return transition
        } catch (ex: QontoException) {
            log.warn("Cancellation of direct debit mandate {} failed at Qonto: {}", mandateId, ex.javaClass.simpleName)
            technicalAlerts.ifAvailable?.reportForSubject(
                TechnicalAlertKind.QONTO_MANDATE_FAILURE,
                "direct debit mandate $mandateId",
                ex.message,
            )
            throw DirectDebitMandateUpstreamException("Qonto refused or did not answer the cancellation of the mandate")
        }
    }

    /**
     * A valid access token; called outside any transaction ([QontoTokenManager] locks and commits on its own). Qonto
     * not connected (none, or BROKEN) → [QontoNotConfiguredException].
     */
    private fun accessToken(): String =
        try {
            tokenManager.getValidAccessToken()
        } catch (ex: IllegalStateException) {
            log.warn("Qonto connection unusable: {}", ex.javaClass.simpleName)
            throw QontoNotConfiguredException()
        }
}
