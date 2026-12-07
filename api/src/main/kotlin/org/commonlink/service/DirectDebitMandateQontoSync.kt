package org.commonlink.service

import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.QontoMandateResponseKind
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * The mandate calls to Qonto, each answer kept as is before it is used (decision 7 of the SEPA mandate sprint), then
 * applied by [DirectDebitMandateStateApplier]: creation, re-read, cancellation, and the client's mandates read before a
 * creation. Not transactional: no HTTP call runs inside a transaction; each stored answer commits on its own
 * ([QontoMandateResponseStore], `REQUIRES_NEW`), before any lock on the mandate.
 *
 * An error answer is kept too when Qonto sent a body (with its HTTP status), then the [QontoException] is rethrown.
 * A re-read with a status Qonto does not document raises a technical alert, and so does a signed mandate read with a
 * status it cannot move to (it stays signed). A 404 on a re-read or a cancellation is
 * no step of a mandate's life (decided 04/12): see [vanished].
 */
@Service
class DirectDebitMandateQontoSync(
    private val gateway: QontoGateway,
    private val responseStore: QontoMandateResponseStore,
    private val applier: DirectDebitMandateStateApplier,
    private val technicalAlerts: ObjectProvider<TechnicalAlertService>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Pages of a client's mandates read at most (100 per page). */
        const val MAX_LIST_PAGES = 10

        /** Qonto's error code when a mandate cannot be canceled (decision 28). */
        const val NOT_CANCELABLE = "mandate_not_cancelable"

        /** HTTP status of a mandate Qonto does not know. */
        private const val NOT_FOUND = 404
    }

    /**
     * Creates the mandate of [mandateId] at Qonto for client [clientId], keeps the answer (`CREATE`) and applies it.
     *
     * @return the mandate as Qonto created it (with its `sign_url`).
     * @throws QontoException when Qonto refuses or does not answer.
     */
    fun create(mandateId: UUID, clientId: String, accessToken: String): QontoMandate {
        val result = recorded(mandateId, QontoMandateResponseKind.CREATE, { gateway.createMandate(accessToken, clientId) }) { it.response }
        applyAndWatch(mandateId, result.mandate)
        return result.mandate
    }

    /**
     * Re-reads mandate [mandateId] (Qonto id [qontoMandateId]), keeps the answer (`READ`) and applies it.
     *
     * @return what Qonto says, and the resulting transition.
     * @throws DirectDebitMandateVanishedException when Qonto answers 404 (its body kept as `READ`), see [vanished].
     * @throws QontoException when Qonto refuses otherwise or does not answer.
     */
    fun reRead(mandateId: UUID, qontoMandateId: String, accessToken: String): Pair<QontoMandate, DirectDebitMandateTransition> {
        val result = try {
            recorded(mandateId, QontoMandateResponseKind.READ, { gateway.getMandate(accessToken, qontoMandateId) }) { it.response }
        } catch (ex: QontoRequestRefusedException) {
            if (ex.status != NOT_FOUND) throw ex
            throw vanished(mandateId, "re-read")
        }
        return result.mandate to applyAndWatch(mandateId, result.mandate)
    }

    /**
     * Cancels mandate [mandateId] at Qonto, keeps the answer (`CANCEL`), then re-reads it for its status (the answer of
     * the cancellation is undocumented).
     *
     * @return the transition of the re-read.
     * @throws DirectDebitMandateNotCancelableException when Qonto answers `mandate_not_cancelable` (422).
     * @throws DirectDebitMandateVanishedException when Qonto answers 404 (its body kept as `CANCEL`), see [vanished].
     * @throws QontoException when Qonto refuses otherwise or does not answer.
     */
    fun cancel(mandateId: UUID, qontoMandateId: String, accessToken: String): DirectDebitMandateTransition {
        try {
            recorded(mandateId, QontoMandateResponseKind.CANCEL, { gateway.cancelMandate(accessToken, qontoMandateId) }) { it }
        } catch (ex: QontoRequestRefusedException) {
            if (ex.status == NOT_FOUND) throw vanished(mandateId, "cancellation")
            if (ex.errorCode != NOT_CANCELABLE) throw ex
            log.info("Qonto refused to cancel direct debit mandate {}: {}", mandateId, NOT_CANCELABLE)
            throw DirectDebitMandateNotCancelableException("Qonto cannot cancel this direct debit mandate now")
        }
        return reRead(mandateId, qontoMandateId, accessToken).second
    }

    /**
     * Every mandate of client [clientId] at Qonto, page after page (at most [MAX_LIST_PAGES]), each page kept as a
     * `READ` answer of mandate [mandateId] (the request being made).
     *
     * @throws QontoException when Qonto refuses or does not answer.
     */
    fun listForClient(mandateId: UUID, clientId: String, accessToken: String): List<QontoMandate> {
        val mandates = mutableListOf<QontoMandate>()
        var page: Int? = 1
        var read = 0
        while (page != null && read < MAX_LIST_PAGES) {
            val current = page
            val result = recorded(mandateId, QontoMandateResponseKind.READ, { gateway.listMandates(accessToken, clientId, current) }) { it.response }
            mandates += result.mandates
            page = result.nextPage
            read++
        }
        if (page != null) log.warn("Qonto client of mandate {} has more than {} pages of mandates", mandateId, MAX_LIST_PAGES)
        return mandates
    }

    /**
     * Applies [qonto] to mandate [mandateId] (a mandate found at Qonto without a row of ours, taken over by the request
     * being made). Its answer was kept by [listForClient].
     */
    fun adopt(mandateId: UUID, qonto: QontoMandate): DirectDebitMandateTransition = applyAndWatch(mandateId, qonto)

    /**
     * Applies [qonto]; alerts ([TechnicalAlertKind.QONTO_MANDATE_STATUS_UNRECOGNISED]) when it closed the mandate on a
     * status Qonto does not document, and when a signed (`APPROVED`) mandate is read with a status it cannot move to
     * (`pending_signature`, `declined`, an undocumented one: audit B1): the mandate stays `APPROVED`, a human reads the
     * stored response. Throttled per mandate by [TechnicalAlertService.reportForSubject] (cooldown only, nothing stored).
     */
    private fun applyAndWatch(mandateId: UUID, qonto: QontoMandate): DirectDebitMandateTransition {
        val transition = applier.apply(mandateId, qonto)
        if (transition.changed && transition.to == DirectDebitMandateStatus.UNRECOGNISED) {
            log.warn("Direct debit mandate {} closed: Qonto status not documented", mandateId)
            reportStatus(mandateId, "Qonto status: ${qonto.status}")
        }
        val target = DirectDebitMandateStateApplier.statusOf(qonto.status)
        if (!transition.changed && transition.from == DirectDebitMandateStatus.APPROVED && target != DirectDebitMandateStatus.APPROVED) {
            log.warn("Signed direct debit mandate {} kept APPROVED: Qonto status read as {} ignored", mandateId, target)
            reportStatus(mandateId, "Qonto status: ${qonto.status}; signed mandate kept APPROVED")
        }
        return transition
    }

    /** Raises [TechnicalAlertKind.QONTO_MANDATE_STATUS_UNRECOGNISED] for mandate [mandateId] with [detail]. */
    private fun reportStatus(mandateId: UUID, detail: String) {
        technicalAlerts.ifAvailable?.reportForSubject(
            TechnicalAlertKind.QONTO_MANDATE_STATUS_UNRECOGNISED,
            "direct debit mandate $mandateId",
            detail,
        )
    }

    /**
     * Qonto answered 404 on the [operation] of mandate [mandateId] (decided 04/12): a mandate awaiting its signature is
     * closed ([DirectDebitMandateStateApplier.markVanished]), a signed one keeps its status; a technical alert is raised
     * either way.
     *
     * @return the exception to throw, telling whether the mandate was closed.
     */
    private fun vanished(mandateId: UUID, operation: String): DirectDebitMandateVanishedException {
        val transition = applier.markVanished(mandateId)
        log.warn("Qonto answered 404 on the {} of direct debit mandate {} ({} -> {})", operation, mandateId, transition.from, transition.to)
        technicalAlerts.ifAvailable?.reportForSubject(
            TechnicalAlertKind.QONTO_MANDATE_FAILURE,
            "direct debit mandate $mandateId",
            "Qonto answered 404 on the $operation; status ${transition.from} -> ${transition.to}",
        )
        return DirectDebitMandateVanishedException(transition.changed, "Qonto does not know direct debit mandate $mandateId")
    }

    /**
     * Runs [call], keeps its answer ([raw] of the result) as a [kind] response of mandate [mandateId], and returns the
     * result. When the call fails with a body, keeps that body with its HTTP status, then rethrows.
     */
    private fun <T> recorded(
        mandateId: UUID,
        kind: QontoMandateResponseKind,
        call: () -> T,
        raw: (T) -> QontoRawResponse,
    ): T {
        val result = try {
            call()
        } catch (ex: QontoException) {
            ex.responseBody?.let { body -> responseStore.record(mandateId, kind, statusOf(ex), body) }
            throw ex
        }
        val response = raw(result)
        responseStore.record(mandateId, kind, response.httpStatus, response.body)
        return result
    }

    /** HTTP status carried by [ex], when Qonto answered. */
    private fun statusOf(ex: QontoException): Int? = when (ex) {
        is QontoRequestRefusedException -> ex.status
        is QontoUnavailableException -> ex.status
        else -> null
    }
}
