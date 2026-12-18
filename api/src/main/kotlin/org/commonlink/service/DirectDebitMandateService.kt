package org.commonlink.service

import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.event.DirectDebitMandateReplacedEvent
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateErrorCode
import org.commonlink.dto.DirectDebitMandateRevocationBlocker
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import java.util.UUID

/**
 * Operations on an existing SEPA direct debit mandate: the re-read at Qonto that follows a webhook or the reconciler,
 * the cancellation (SEPA mandate sprint S3), the revocation by the association and the end of a replacement (S6.1).
 *
 * Not transactional on purpose, like [DirectDebitMandateSignatureService]: the access token is renewed under a row lock
 * that must not join a caller's transaction, no HTTP call runs inside a transaction, and each write goes through its own
 * bean ([DirectDebitMandateQontoSync]).
 */
@Service
class DirectDebitMandateService(
    private val mandateRepository: DirectDebitMandateRepository,
    private val profileRepository: AssociationProfileRepository,
    private val tokenManager: QontoTokenManager,
    private val sync: DirectDebitMandateQontoSync,
    private val technicalAlerts: ObjectProvider<TechnicalAlertService>,
    private val applier: DirectDebitMandateStateApplier,
    private val revocationGuard: DirectDebitMandateRevocationGuard,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        private val IN_FLIGHT = listOf(DirectDebitMandateStatus.REQUESTED, DirectDebitMandateStatus.PENDING_SIGNATURE)

        /** Statuses in which a mandate is still in force at Qonto after a cancellation that did not take. */
        private val STILL_IN_FORCE = setOf(DirectDebitMandateStatus.PENDING_SIGNATURE, DirectDebitMandateStatus.APPROVED)
    }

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
     * ownership: the caller ([revoke], a replacement) does.
     *
     * [reason] is written on the mandate before the call ([DirectDebitMandateStateApplier.requestEnd]) and becomes its
     * end reason when it moves to `CANCELED`, whichever path applies the move (F6 bis). It is withdrawn when Qonto refuses
     * (`mandate_not_cancelable`, another refusal, a 404) or still shows the mandate in force; it stays when Qonto does
     * not answer, since the cancellation may have been taken (a later cancellation outside the platform would then
     * inherit it: accepted, the caller retries).
     *
     * @return the transition of the re-read (`CANCELED` when Qonto took the cancellation).
     * @throws NotFoundException when the mandate does not exist.
     * @throws DirectDebitMandateNotCancelableException when the mandate never reached Qonto, or Qonto answers
     *   `mandate_not_cancelable` (422 `MANDATE_NOT_CANCELABLE`).
     * @throws QontoNotConfiguredException when Qonto is not connected (503).
     * @throws DirectDebitMandateVanishedException when Qonto answers 404 (502, alert raised).
     * @throws DirectDebitMandateUpstreamException when Qonto refuses otherwise or does not answer (502, alert raised).
     */
    fun cancel(mandateId: UUID, reason: DirectDebitMandateEndReason): DirectDebitMandateTransition {
        val mandate = mandateRepository.findById(mandateId)
            .orElseThrow { NotFoundException("Direct debit mandate not found: $mandateId") }
        val qontoMandateId = mandate.qontoMandateId
            ?: throw DirectDebitMandateNotCancelableException("This direct debit mandate was never created at Qonto")
        val accessToken = accessToken()
        applier.requestEnd(mandateId, reason)
        try {
            val transition = sync.cancel(mandateId, qontoMandateId, accessToken)
            log.info("Direct debit mandate {} cancellation: {} -> {}", mandateId, transition.from, transition.to)
            if (transition.to in STILL_IN_FORCE) applier.withdrawEndRequest(mandateId, reason)
            return transition
        } catch (ex: DirectDebitMandateNotCancelableException) {
            applier.withdrawEndRequest(mandateId, reason)
            throw ex
        } catch (ex: DirectDebitMandateVanishedException) {
            applier.withdrawEndRequest(mandateId, reason)
            throw ex
        } catch (ex: QontoException) {
            if (ex !is QontoUnavailableException) applier.withdrawEndRequest(mandateId, reason)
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
     * Revokes the SEPA direct debit mandate of the association of user [userId] (decisions 17 and 28): cancels at Qonto
     * what is not final, the mandate awaiting its signature first (a first signature or a replacement), then the signed
     * one, whose re-read moves it to `CANCELED` (`revoked_at` set) and suspends the collection.
     *
     * Not atomic across both: when Qonto cancels the pending mandate and then refuses the signed one, the signed mandate
     * stays in force, the error is returned, and a new revocation resumes from there.
     *
     * With a signed mandate, refused before any call to Qonto while it must stay in force ([DirectDebitMandateRevocationGuard],
     * F6 bis): a campaign published or paused, an invoice not paid, a donation still to bill. A mandate awaiting its
     * first signature alone can always be canceled.
     *
     * @throws UserNotFoundException when [userId] has no association profile (404).
     * @throws DirectDebitMandateConflictException `NO_ACTIVE_MANDATE` when there is nothing to revoke, or
     *   `SIGNATURE_ALREADY_IN_PROGRESS` while a request is being created at Qonto, `REVOCATION_BLOCKED_BY_CAMPAIGN` or
     *   `REVOCATION_BLOCKED_BY_INVOICE` while the signed mandate must stay in force (409).
     * @throws DirectDebitMandateNotCancelableException when Qonto refuses (422 `MANDATE_NOT_CANCELABLE`, decision 28).
     * @throws QontoNotConfiguredException when Qonto is not connected (503).
     * @throws DirectDebitMandateVanishedException when Qonto does not know the signed mandate (502).
     * @throws DirectDebitMandateUpstreamException when Qonto refuses otherwise, does not answer, or still shows the
     *   mandate in force (502).
     */
    fun revoke(userId: UUID) {
        val profile = profileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
        val associationId = profile.id!!
        val inFlight = mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, IN_FLIGHT)
        val active = mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED))
        if (inFlight == null && active == null) {
            throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.NO_ACTIVE_MANDATE,
                "The association has no direct debit mandate to revoke",
            )
        }
        if (inFlight?.status == DirectDebitMandateStatus.REQUESTED) {
            throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS,
                "A direct debit mandate signature request is being created",
            )
        }
        if (active != null) {
            when (revocationGuard.blockerOf(associationId)) {
                DirectDebitMandateRevocationBlocker.CAMPAIGN -> throw DirectDebitMandateConflictException(
                    DirectDebitMandateErrorCode.REVOCATION_BLOCKED_BY_CAMPAIGN,
                    "A campaign is published or paused: the direct debit mandate stays in force",
                )
                DirectDebitMandateRevocationBlocker.INVOICE -> throw DirectDebitMandateConflictException(
                    DirectDebitMandateErrorCode.REVOCATION_BLOCKED_BY_INVOICE,
                    "Something remains to be paid: the direct debit mandate stays in force",
                )
                null -> Unit
            }
        }
        inFlight?.let { pending ->
            try {
                requireCanceled(cancel(pending.id!!, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION))
            } catch (ex: DirectDebitMandateVanishedException) {
                // Unknown at Qonto: closed by the re-read (UNRECOGNISED), nothing left to cancel.
                if (!ex.closed) throw ex
            }
        }
        active?.let { requireCanceled(cancel(it.id!!, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION)) }
        log.info("Direct debit mandate of association {} revoked", associationId)
    }

    /**
     * « Annuler cette demande » (Q6, Julian 15/12): cancels at Qonto the mandate of the association of user [userId]
     * awaiting its signature (a first signature, a new one after a revocation, or a replacement). The signed mandate,
     * if any, is not touched: it stays in force. Never refused by the revocation guard: nothing signed ends.
     *
     * A mandate never signed gets no end reason ([DirectDebitMandateStateApplier] writes one only on leaving `APPROVED`
     * or `REPLACED`; the reason passed is only requested): it never counts as a revocation, so no billing effect (no
     * e-mail 7, no invoice moved to transfer) and no suspension of the collection.
     *
     * @throws UserNotFoundException when [userId] has no association profile (404).
     * @throws DirectDebitMandateConflictException `NO_PENDING_REQUEST` when no mandate awaits its signature, or
     *   `SIGNATURE_ALREADY_IN_PROGRESS` while the request is still being created at Qonto (409).
     * @throws DirectDebitMandateNotCancelableException when Qonto refuses (422 `MANDATE_NOT_CANCELABLE`).
     * @throws QontoNotConfiguredException when Qonto is not connected (503).
     * @throws DirectDebitMandateUpstreamException when Qonto refuses otherwise, does not answer, or still shows the
     *   mandate awaiting its signature (502).
     */
    fun cancelRequest(userId: UUID) {
        val profile = profileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
        val associationId = profile.id!!
        val inFlight = mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, IN_FLIGHT)
            ?: throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.NO_PENDING_REQUEST,
                "No direct debit mandate awaits its signature",
            )
        if (inFlight.status == DirectDebitMandateStatus.REQUESTED) {
            throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS,
                "A direct debit mandate signature request is being created",
            )
        }
        try {
            requireCanceled(cancel(inFlight.id!!, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION))
        } catch (ex: DirectDebitMandateVanishedException) {
            // Unknown at Qonto: closed by the re-read (UNRECOGNISED), nothing left to cancel.
            if (!ex.closed) throw ex
        }
        log.info("Direct debit mandate signature request of association {} canceled", associationId)
    }

    /**
     * Ends the replacement of mandate [mandateId] (`REPLACED`): re-reads it at Qonto, and cancels it there when Qonto
     * still shows it signed. Its re-read moves it out of `REPLACED` (`CANCELED`, or `EXPIRED`, `DECLINED`,
     * `UNRECOGNISED` when Qonto closed it otherwise). Run after the commit of the replacement ([onReplaced]) and by the
     * mandate reconciler while it stays `REPLACED`.
     *
     * @return the last transition.
     * @throws DirectDebitMandateNotCancelableException when Qonto refuses to cancel it (a debit being processed).
     * @throws QontoNotConfiguredException when Qonto is not connected.
     * @throws DirectDebitMandateVanishedException when Qonto does not know it (alert raised).
     * @throws QontoException when the re-read fails.
     * @throws DirectDebitMandateUpstreamException when the cancellation fails otherwise (alert raised).
     */
    fun finishReplacement(mandateId: UUID): DirectDebitMandateTransition {
        val reRead = reRead(mandateId)
        if (reRead.to != DirectDebitMandateStatus.REPLACED) return reRead
        return cancel(mandateId, DirectDebitMandateEndReason.REPLACED)
    }

    /**
     * After the commit of a replacement, cancels the replaced mandate at Qonto ([finishReplacement]), asynchronously.
     * Never throws: a failure is logged (class only) and, when Qonto refuses the cancellation, raised as a technical
     * alert (other failures raise theirs on the way); the mandate reconciler tries again every hour.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onReplaced(event: DirectDebitMandateReplacedEvent) {
        runCatching { finishReplacement(event.mandateId) }.onFailure {
            log.warn("Replaced direct debit mandate {} not canceled at Qonto: {}", event.mandateId, it.javaClass.simpleName)
            if (it is DirectDebitMandateNotCancelableException) {
                technicalAlerts.ifAvailable?.reportForSubject(
                    TechnicalAlertKind.QONTO_MANDATE_FAILURE,
                    "direct debit mandate ${event.mandateId}",
                    "replaced mandate not cancelable at Qonto yet",
                )
            }
        }
    }

    /** 502 when a cancellation left the mandate in force: Qonto answered without canceling it. */
    private fun requireCanceled(transition: DirectDebitMandateTransition) {
        if (transition.to in STILL_IN_FORCE) {
            throw DirectDebitMandateUpstreamException("Qonto still shows the direct debit mandate in force")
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
