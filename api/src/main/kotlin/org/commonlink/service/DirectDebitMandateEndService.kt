package org.commonlink.service

import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * The automatic end of a SEPA direct debit mandate (billing sprint F6 bis, plan G; decision 12: « fin automatique du
 * mandat une fois tout réglé, après la clôture de la dernière campagne »), a step of the debit pass
 * ([BillingDebitService.runPending]) after the invoices are marked paid at Qonto.
 *
 * A signed (`APPROVED`) mandate ends when its association:
 * - has closed at least one campaign ([CLOSED]): an association that signed and never published keeps its mandate;
 * - has nothing left that keeps the mandate in force ([DirectDebitMandateRevocationGuard.blockerOf]): no campaign
 *   published, paused or waiting for a revert to draft, no invoice not paid, no donation the next monthly pass would
 *   bill (those below the F3 floor, never billed automatically, do not count);
 * - has no request awaiting its signature (C choice of plan G: an account change in progress is left to finish; the
 *   signed mandate ends at a later pass once nothing else keeps it).
 *
 * It is then canceled at Qonto as [DirectDebitMandateEndReason.AUTOMATIC_END] ([DirectDebitMandateService.cancel]: the
 * reason is written before the call). No e-mail (Julian wrote none; K4 of the plan): the "Mandat de prélèvement" tab
 * shows the signature form again, without the revocation box, and the collection is not suspended. Qonto refusing or
 * not answering → alerted (throttled), retried at the next pass.
 *
 * Reads in memory, one association at a time: a handful of signed mandates, four indexed existence reads each, every
 * pass (15 minutes).
 */
@Service
class DirectDebitMandateEndService(
    private val mandateRepository: DirectDebitMandateRepository,
    private val campaignRepository: CampaignRepository,
    private val profileRepository: AssociationProfileRepository,
    private val guard: DirectDebitMandateRevocationGuard,
    private val mandateService: DirectDebitMandateService,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Campaign statuses of a closed campaign. */
        val CLOSED = setOf(CampaignStatus.COMPLETED, CampaignStatus.ENDED, CampaignStatus.CANCELLED)

        /** Statuses of a request awaiting its signature. */
        private val IN_FLIGHT = listOf(DirectDebitMandateStatus.REQUESTED, DirectDebitMandateStatus.PENDING_SIGNATURE)
    }

    /** The signed mandates to end now (see the class description). Database reads only. */
    fun findToEnd(): List<DirectDebitMandate> =
        mandateRepository.findApproved().filter { endable(it.associationId) }

    /**
     * Ends [mandate] at Qonto as [DirectDebitMandateEndReason.AUTOMATIC_END]. Refused, not answered or left in force →
     * alerted, retried at the next pass.
     *
     * @return true when Qonto took the cancellation (the mandate is `CANCELED`).
     */
    fun end(mandate: DirectDebitMandate): Boolean {
        val mandateId = mandate.id!!
        val failure = try {
            val transition = mandateService.cancel(mandateId, DirectDebitMandateEndReason.AUTOMATIC_END)
            if (transition.to == DirectDebitMandateStatus.CANCELED) {
                log.info("Mandate {} of association {} ended automatically", mandateId, mandate.associationId)
                return true
            }
            "Qonto montre encore le mandat de prélèvement « ${transition.to} »"
        } catch (ex: DirectDebitMandateNotCancelableException) {
            "Qonto refuse l'annulation du mandat de prélèvement (${ex.javaClass.simpleName})"
        } catch (ex: DirectDebitMandateVanishedException) {
            "Qonto ne trouve plus le mandat de prélèvement (${ex.javaClass.simpleName})"
        } catch (ex: DirectDebitMandateUpstreamException) {
            "Qonto a refusé ou n'a pas répondu (${ex.javaClass.simpleName})"
        }
        log.warn("Mandate {} not ended automatically: {}", mandateId, failure)
        val name = profileRepository.findById(mandate.associationId).map { it.name }.orElse("?")
        alerts.reportForSubject(
            TechnicalAlertKind.QONTO_MANDATE_FAILURE,
            "association $name (${mandate.associationId}), fin automatique du mandat de prélèvement non faite",
            "campagnes clôturées et tout réglé, mais $failure ; nouvel essai à chaque passage ; si cela dure, annuler le " +
                "mandat de prélèvement dans Qonto à la main",
        )
        return false
    }

    /** Whether the signed mandate of [associationId] may end now (see the class description). */
    private fun endable(associationId: UUID): Boolean =
        campaignRepository.existsByAssociationIdAndStatusIn(associationId, CLOSED) &&
            mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, IN_FLIGHT) == null &&
            guard.blockerOf(associationId) == null
}
