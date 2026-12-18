package org.commonlink.service

import org.commonlink.dto.SIREN_REGEX
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateErrorCode
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.QontoApiErrors
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.repository.QontoConnectionRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * The link the association's browser opens to sign its SEPA direct debit mandate on Qonto's page. Never logged.
 *
 * @param signUrl Qonto's `sign_url`.
 */
class DirectDebitMandateSignatureLink(val signUrl: String) {
    /** Never prints the link. */
    override fun toString(): String = "DirectDebitMandateSignatureLink(***)"
}

/**
 * "Signer le mandat de prélèvement" (SEPA mandate sprint S3): checks the request, writes its trace, makes sure the
 * association is a Qonto client, creates the mandate at Qonto and returns its signing link. Signature happens on
 * Qonto's page only (decision 3).
 *
 * Not transactional on purpose: the access token is renewed under a row lock that must not join a caller's
 * transaction, and no HTTP call runs inside a transaction. Each write goes through its own bean (trace, client id,
 * stored answers, state changes).
 *
 * A mandate still awaiting its signature is re-read at Qonto first (decision 27, arbitrage 1 of 03/12): its link is
 * reused when the same person asks again under the same name, role and place, so that the trace stays true; for
 * anyone else, or another place, it is canceled at Qonto and a new mandate is created with the new trace. Any other status leads to a new mandate.
 *
 * "Reprendre la signature" ([resumeSignature], S6.2) only reopens the link of the mandate awaiting its signature, never
 * creates one: a new mandate needs a new declaration, with the box ticked again.
 */
@Service
class DirectDebitMandateSignatureService(
    private val traceService: DirectDebitMandateTraceService,
    private val onboardingGate: OnboardingGateService,
    private val associationProfileRepository: AssociationProfileRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val connectionRepository: QontoConnectionRepository,
    private val tokenManager: QontoTokenManager,
    private val gateway: QontoGateway,
    private val sync: DirectDebitMandateQontoSync,
    private val applier: DirectDebitMandateStateApplier,
    private val technicalAlerts: ObjectProvider<TechnicalAlertService>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the stale-request check; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /**
         * A [DirectDebitMandateStatus.REQUESTED] mandate older than this stopped between its trace and Qonto (process
         * stopped): it is closed so that it does not block the association. Longer than the Qonto calls of one request
         * (token, client, list, creation: 4 × 15 s read timeout).
         */
        val STALE_REQUEST_AFTER: Duration = Duration.ofMinutes(5)

        /** A SIREN: 9 digits. Never the RNA identifier, which is not one. */
        private val SIREN = Regex(SIREN_REGEX)

        /** HTTP status of a client Qonto does not know. */
        private const val NOT_FOUND = 404

        private val IN_FLIGHT = listOf(DirectDebitMandateStatus.REQUESTED, DirectDebitMandateStatus.PENDING_SIGNATURE)
    }

    /**
     * Returns the link to sign the SEPA direct debit mandate of the association of [userId], in this order:
     * 1. signer rules (422 with their code, before any call);
     * 2. "Encaissement des dons" done (409, the backend mirror of the front's unlocked tab, rule 8);
     * 3. Qonto connected (503 `QONTO_NOT_CONFIGURED`);
     * 4. no signed mandate yet (409 `MANDATE_ALREADY_ACTIVE`); for a [replacement], a signed mandate (409
     *    `NO_ACTIVE_MANDATE`), which stays in force until the new one is signed (decision 26);
     * 5. a mandate in flight: a stale request is closed, a recent one answers 409 `SIGNATURE_ALREADY_IN_PROGRESS`, a
     *    pending one is re-read (see the class description);
     * 6. the trace (status `REQUESTED`), then the Qonto client (created once), then the client's mandates at Qonto: a
     *    `pending_signature` mandate unknown to us (an answer lost after a timeout) is taken over, otherwise a mandate
     *    is created. A client deleted at Qonto is created again, once ([createMandate]).
     *
     * @param userId The association user (`principal.username`).
     * @param signerName Full name of the signer, as typed.
     * @param signerRole Role of the signer in the association, as typed.
     * @param signaturePlace Place of signature, as typed (Qonto's signing page does not ask for it, decision 19).
     * @param authorised Whether the "Je suis habilité(e)…" box is ticked.
     * @param ip Client IP of the request, as resolved by `ClientIpResolver`.
     * @param replacement True to replace the signed mandate (account change, lapsed mandate, SEPA mandate sprint
     *   S6.1): when the new mandate is signed, the previous one becomes `REPLACED` and is canceled at Qonto.
     * @throws org.commonlink.exception.DirectDebitMandateInvalidException on a signer rule (422).
     * @throws org.commonlink.exception.ConflictException when donation collection is not set up (409).
     * @throws UserNotFoundException when [userId] has no association profile (404).
     * @throws QontoNotConfiguredException when Qonto is not connected (503).
     * @throws DirectDebitMandateConflictException `MANDATE_ALREADY_ACTIVE`, `NO_ACTIVE_MANDATE` or
     *   `SIGNATURE_ALREADY_IN_PROGRESS` (409).
     * @throws DirectDebitMandateUpstreamException when Qonto refuses or does not answer (502); a new request can be made.
     */
    fun requestSignature(
        userId: UUID,
        signerName: String?,
        signerRole: String?,
        signaturePlace: String?,
        authorised: Boolean,
        ip: String,
        replacement: Boolean = false,
    ): DirectDebitMandateSignatureLink {
        val signer = traceService.normaliseSigner(signerName, signerRole, signaturePlace, authorised)
        onboardingGate.requireBankReady(userId)
        val profile = associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
        val associationId = profile.id!!
        val knownClientId = profile.qontoClientId
        val contactEmail = profile.contactEmail?.takeIf { it.isNotBlank() }
        val draftName = profile.name
        val siren = profile.siren?.trim()?.takeIf { SIREN.matches(it) }
        requireQontoConnected()
        if (replacement) requireActiveMandate(associationId) else requireNoActiveMandate(associationId)

        mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, IN_FLIGHT)?.let { inFlight ->
            reuseOrClose(inFlight, associationId, userId, signer)?.let { return it }
        }

        val mandate = traceService.recordSignatureRequest(userId, signer.name, signer.role, signer.place, true, ip)
        val mandateId = mandate.id!!
        try {
            val accessToken = accessToken()
            val draft = QontoClientDraft(draftName, contactEmail ?: mandate.requestedByEmail, siren)
            val clientId = knownClientId ?: createClient(associationId, draft, accessToken)
            val orphan = sync.listForClient(mandateId, clientId, accessToken)
                .firstOrNull {
                    it.status == "pending_signature" && it.signUrl != null &&
                        !mandateRepository.existsByQontoMandateId(it.id)
                }
            val qonto = if (orphan != null) {
                log.info("Direct debit mandate {} takes over a pending Qonto mandate left without a row", mandateId)
                sync.adopt(mandateId, orphan)
                orphan
            } else {
                createMandate(mandateId, associationId, clientId, draft, accessToken)
            }
            val signUrl = qonto.signUrl
            if (DirectDebitMandateStateApplier.statusOf(qonto.status) != DirectDebitMandateStatus.PENDING_SIGNATURE ||
                signUrl == null
            ) {
                throw DirectDebitMandateUpstreamException("Qonto did not return a mandate awaiting its signature")
            }
            log.info("Direct debit mandate {} awaits its signature at Qonto", mandateId)
            return DirectDebitMandateSignatureLink(signUrl)
        } catch (ex: QontoException) {
            applier.markCreationFailed(mandateId)
            throw upstream(associationId, ex)
        } catch (ex: DirectDebitMandateUpstreamException) {
            applier.markCreationFailed(mandateId)
            alert(associationId, ex.message)
            throw ex
        } catch (ex: QontoNotConfiguredException) {
            applier.markCreationFailed(mandateId)
            throw ex
        }
    }

    /**
     * "Reprendre la signature": the signing link of the association's mandate awaiting its signature, re-read at Qonto
     * (decision 27). Never a new mandate: when Qonto no longer offers the link, the association declares again, box
     * ticked, through [requestSignature] (S6.2 arbitrage 1, so that the trace stays true). The link carries the
     * declaration already recorded: any user of the association may reopen it. In this order:
     * 1. Qonto connected (503 `QONTO_NOT_CONFIGURED`);
     * 2. a mandate in flight, else 409 `SIGNATURE_LINK_EXPIRED`; a request not yet created at Qonto answers 409
     *    `SIGNATURE_ALREADY_IN_PROGRESS`, or is closed when stale (then 409 `SIGNATURE_LINK_EXPIRED`);
     * 3. re-read at Qonto: still awaiting its signature with a link → that link; signed meanwhile → 409
     *    `MANDATE_ALREADY_ACTIVE`; anything else (expired, declined, canceled, unknown to Qonto) → 409
     *    `SIGNATURE_LINK_EXPIRED`.
     *
     * @param userId The association user (`principal.username`).
     * @throws UserNotFoundException when [userId] has no association profile (404).
     * @throws QontoNotConfiguredException when Qonto is not connected (503).
     * @throws DirectDebitMandateConflictException `SIGNATURE_LINK_EXPIRED`, `SIGNATURE_ALREADY_IN_PROGRESS` or
     *   `MANDATE_ALREADY_ACTIVE` (409).
     * @throws DirectDebitMandateUpstreamException when Qonto refuses or does not answer (502).
     */
    fun resumeSignature(userId: UUID): DirectDebitMandateSignatureLink {
        val associationId = associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }.id!!
        requireQontoConnected()
        val inFlight = mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, IN_FLIGHT)
            ?: throw linkExpired()
        val mandateId = inFlight.id!!
        if (inFlight.status == DirectDebitMandateStatus.REQUESTED) {
            if (applier.closeIfStale(mandateId, clock.instant().minus(STALE_REQUEST_AFTER)).changed) {
                log.warn("Direct debit mandate {} closed: request stopped before reaching Qonto", mandateId)
                throw linkExpired()
            }
            throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS,
                "A direct debit mandate signature is already in progress",
            )
        }
        val qontoMandateId = checkNotNull(inFlight.qontoMandateId) { "Pending mandate $mandateId has no Qonto id" }
        val (qonto, transition) = try {
            sync.reRead(mandateId, qontoMandateId, accessToken())
        } catch (ex: QontoException) {
            throw upstream(associationId, ex)
        } catch (ex: DirectDebitMandateVanishedException) {
            if (ex.closed) throw linkExpired()
            throw ex
        } catch (ex: DirectDebitMandateUpstreamException) {
            alert(associationId, ex.message)
            throw ex
        }
        val signUrl = qonto.signUrl
        if (transition.to == DirectDebitMandateStatus.APPROVED) {
            throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.MANDATE_ALREADY_ACTIVE,
                "The direct debit mandate was signed meanwhile",
            )
        }
        if (transition.to != DirectDebitMandateStatus.PENDING_SIGNATURE || signUrl == null) throw linkExpired()
        log.info("Direct debit mandate {}: pending signing link reopened", mandateId)
        return DirectDebitMandateSignatureLink(signUrl)
    }

    /** 409 `SIGNATURE_LINK_EXPIRED`: no signing link to reopen, the association declares again. */
    private fun linkExpired() = DirectDebitMandateConflictException(
        DirectDebitMandateErrorCode.SIGNATURE_LINK_EXPIRED,
        "No direct debit mandate signing link to reopen",
    )

    /**
     * Decides on the association's mandate in flight before a new request: returns the link to reuse, or null when a
     * new mandate is to be created (the one in flight is then closed). A pending mandate Qonto no longer knows (404) was
     * closed by the re-read, which raised the alert: a new mandate is created.
     */
    private fun reuseOrClose(
        inFlight: DirectDebitMandate,
        associationId: UUID,
        userId: UUID,
        signer: SignerDeclaration,
    ): DirectDebitMandateSignatureLink? {
        val mandateId = inFlight.id!!
        if (inFlight.status == DirectDebitMandateStatus.REQUESTED) {
            val cutoff = clock.instant().minus(STALE_REQUEST_AFTER)
            if (applier.closeIfStale(mandateId, cutoff).changed) {
                log.warn("Direct debit mandate {} closed: request stopped before reaching Qonto", mandateId)
                return null
            }
            throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS,
                "A direct debit mandate signature is already in progress",
            )
        }
        val qontoMandateId = checkNotNull(inFlight.qontoMandateId) { "Pending mandate $mandateId has no Qonto id" }
        val sameSigner = inFlight.requestedBy == userId &&
            inFlight.signerName == signer.name && inFlight.signerRole == signer.role &&
            inFlight.signaturePlace == signer.place
        try {
            val accessToken = accessToken()
            val (qonto, transition) = sync.reRead(mandateId, qontoMandateId, accessToken)
            when (transition.to) {
                DirectDebitMandateStatus.APPROVED -> throw DirectDebitMandateConflictException(
                    DirectDebitMandateErrorCode.MANDATE_ALREADY_ACTIVE,
                    "The association already has a signed direct debit mandate",
                )
                DirectDebitMandateStatus.PENDING_SIGNATURE -> {
                    val signUrl = qonto.signUrl
                    if (sameSigner && signUrl != null) {
                        log.info("Direct debit mandate {}: pending signing link reused", mandateId)
                        return DirectDebitMandateSignatureLink(signUrl)
                    }
                    log.info("Direct debit mandate {}: canceled at Qonto for a new request", mandateId)
                    if (sync.cancel(mandateId, qontoMandateId, accessToken).to == DirectDebitMandateStatus.PENDING_SIGNATURE) {
                        throw DirectDebitMandateUpstreamException("Qonto still shows the previous mandate awaiting its signature")
                    }
                    return null
                }
                else -> return null
            }
        } catch (ex: QontoException) {
            throw upstream(associationId, ex)
        } catch (ex: DirectDebitMandateVanishedException) {
            if (ex.closed) return null
            throw ex
        } catch (ex: DirectDebitMandateNotCancelableException) {
            alert(associationId, "previous mandate not cancelable")
            throw DirectDebitMandateUpstreamException("Qonto cannot cancel the previous mandate awaiting its signature")
        } catch (ex: DirectDebitMandateUpstreamException) {
            alert(associationId, ex.message)
            throw ex
        }
    }

    /**
     * Creates the mandate [mandateId] at Qonto for client [clientId]. When Qonto answers `not_found` and a re-read
     * confirms that the client was deleted there (outside CommonLink), the client is created again from [draft], its new
     * id replaces the stored one, and the mandate is asked for a second and last time. Any other refusal is rethrown.
     *
     * @throws QontoException when Qonto refuses or does not answer.
     * @throws DirectDebitMandateUpstreamException when the deleted client could not be created again.
     */
    private fun createMandate(
        mandateId: UUID,
        associationId: UUID,
        clientId: String,
        draft: QontoClientDraft,
        accessToken: String,
    ): QontoMandate {
        try {
            return sync.create(mandateId, clientId, accessToken)
        } catch (ex: QontoRequestRefusedException) {
            if (ex.errorCode != QontoApiErrors.NOT_FOUND || !isClientDeleted(clientId, accessToken)) throw ex
        }
        log.warn("Qonto client {} of association {} was deleted outside CommonLink: creating it again", clientId, associationId)
        val newClientId = try {
            createClient(associationId, draft, accessToken, deletedClientId = clientId)
        } catch (ex: QontoException) {
            throw DirectDebitMandateUpstreamException(
                "The association's Qonto client was deleted at Qonto and could not be created again: ${describe(ex)}",
            )
        }
        technicalAlerts.ifAvailable?.reportForSubject(
            TechnicalAlertKind.QONTO_CLIENT_RECREATED,
            "association $associationId",
            "client $clientId supprimé chez Qonto, remplacé par $newClientId",
        )
        return sync.create(mandateId, newClientId, accessToken)
    }

    /** True only when Qonto answers 404 for [clientId]; a failed re-read proves nothing and counts as false. */
    private fun isClientDeleted(clientId: String, accessToken: String): Boolean =
        try {
            gateway.getClient(accessToken, clientId)
            log.warn("Qonto refused a mandate with not_found but still knows client {}: not created again", clientId)
            false
        } catch (ex: QontoException) {
            ex is QontoRequestRefusedException && ex.status == NOT_FOUND
        }

    /**
     * Creates the association as a Qonto client and stores its id (once: a concurrent store keeps the first one).
     *
     * @param deletedClientId The stored client id to replace, deleted at Qonto; null when the association has none.
     * @return the client id to use.
     */
    private fun createClient(
        associationId: UUID,
        draft: QontoClientDraft,
        accessToken: String,
        deletedClientId: String? = null,
    ): String {
        val created = gateway.createClient(accessToken, draft)
        val stored = if (deletedClientId == null) {
            associationProfileRepository.setQontoClientIdIfAbsent(associationId, created.id)
        } else {
            associationProfileRepository.replaceQontoClientId(associationId, deletedClientId, created.id)
        }
        if (stored == 1) {
            log.info("Association {} is now a Qonto client", associationId)
            return created.id
        }
        log.warn("Association {} already had a Qonto client id: the one just created is unused", associationId)
        return associationProfileRepository.findById(associationId).orElseThrow().qontoClientId ?: created.id
    }

    /** 503 `QONTO_NOT_CONFIGURED` unless CommonLink's Qonto connection exists and works. */
    private fun requireQontoConnected() {
        val connection = connectionRepository.findSingle()
        if (connection == null || connection.state != QontoConnectionState.ACTIVE) throw QontoNotConfiguredException()
    }

    /** 409 `MANDATE_ALREADY_ACTIVE` when the association already has a signed mandate. */
    private fun requireNoActiveMandate(associationId: UUID) {
        if (mandateRepository.existsByAssociationIdAndStatus(associationId, DirectDebitMandateStatus.APPROVED)) {
            throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.MANDATE_ALREADY_ACTIVE,
                "The association already has a signed direct debit mandate",
            )
        }
    }

    /** 409 `NO_ACTIVE_MANDATE` when the association has no signed mandate to replace. */
    private fun requireActiveMandate(associationId: UUID) {
        if (!mandateRepository.existsByAssociationIdAndStatus(associationId, DirectDebitMandateStatus.APPROVED)) {
            throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.NO_ACTIVE_MANDATE,
                "The association has no signed direct debit mandate to replace",
            )
        }
    }

    /**
     * A valid access token; called outside any transaction ([QontoTokenManager] locks and commits on its own). The
     * connection lost meanwhile (none, or BROKEN) → 503 `QONTO_NOT_CONFIGURED`.
     */
    private fun accessToken(): String =
        try {
            tokenManager.getValidAccessToken()
        } catch (ex: IllegalStateException) {
            log.warn("Qonto connection unusable: {}", ex.javaClass.simpleName)
            throw QontoNotConfiguredException()
        }

    /** The 502 of a failed Qonto call, after the technical alert. */
    private fun upstream(associationId: UUID, ex: QontoException): DirectDebitMandateUpstreamException {
        log.warn("Direct debit mandate call to Qonto failed for association {}: {}", associationId, ex.javaClass.simpleName)
        alert(associationId, describe(ex))
        return DirectDebitMandateUpstreamException("Qonto refused or did not answer the direct debit mandate call")
    }

    /** [ex] for the technical alert: operation, HTTP status and error code (its message), plus Qonto's `trace_id`. */
    private fun describe(ex: QontoException): String {
        val traceId = (ex as? QontoRequestRefusedException)?.traceId
        return ex.message.orEmpty() + traceId?.let { ", trace_id $it" }.orEmpty()
    }

    /** Raises [TechnicalAlertKind.QONTO_MANDATE_FAILURE] for the association; [detail] never holds personal data. */
    private fun alert(associationId: UUID, detail: String?) {
        technicalAlerts.ifAvailable?.reportForSubject(
            TechnicalAlertKind.QONTO_MANDATE_FAILURE,
            "association $associationId",
            detail,
        )
    }
}
