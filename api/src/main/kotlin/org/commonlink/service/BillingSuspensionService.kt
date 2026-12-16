package org.commonlink.service

import org.commonlink.dto.AdminBillingSuspensionDto
import org.commonlink.entity.BillingSuspension
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UnprocessableEntityException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.commonlink.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Suspension of an association's donation collection for non-payment (billing sprint part 2, point 4, F9; Julian's rule
 * of 15/12/2026). The notice is sent by hand when an invoice goes « À régler par virement » after the failed
 * postponement; the association has 15 days to pay (article 31), which the application does not check (B4a). The curator
 * decides the suspension ([suspend]), never the application; it has the effect of a revocation of the direct debit
 * mandate while in force ([DirectDebitMandateStandingService]: donations refused, publication blocked, campaigns keep
 * their status). It is lifted by the curator ([lift], e.g. after a payment plan) or by the debit pass once no invoice is
 * « à régler par virement » any more ([liftIfNothingDue], alerted to finances@). No e-mail to the association at either
 * step (B4b); its Billing screen and « Mandat de prélèvement » tab show a banner while in force (B4c). Every change goes
 * through [BillingSuspensionStore] and the compliance journal, and is logged at `info` (ids only, never the reason).
 */
@Service
class BillingSuspensionService(
    private val store: BillingSuspensionStore,
    private val suspensionRepository: BillingSuspensionRepository,
    private val profileRepository: AssociationProfileRepository,
    private val userRepository: UserRepository,
    private val transferDueReader: BillingTransferDueReader,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the changes; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Maximum reason length, after trim. Mirrored by [org.commonlink.dto.BillingSuspensionRequest] and the curator card. */
        const val REASON_MAX_LENGTH = 500
    }

    /**
     * The suspension state of association [associationId] for the curator card: in force or not (since when, by whom,
     * why), and whether an invoice is « à régler par virement ». Reads the database only.
     *
     * @throws NotFoundException when the association does not exist.
     */
    @Transactional(readOnly = true)
    fun state(associationId: UUID): AdminBillingSuspensionDto {
        if (!profileRepository.existsById(associationId)) throw NotFoundException("Association not found")
        return toDto(associationId, suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId))
    }

    /**
     * Suspends the collection of association [associationId] for non-payment, by curator [curatorId]
     * ([BillingSuspensionStore.suspend]).
     *
     * @param reason mandatory, non-blank after trim, at most [REASON_MAX_LENGTH] characters.
     * @return the state after the suspension.
     * @throws UnprocessableEntityException when the reason is blank or too long (HTTP 422, like the request's bean validation).
     */
    fun suspend(associationId: UUID, reason: String, curatorId: UUID): AdminBillingSuspensionDto {
        val suspension = store.suspend(associationId, curatorId, checkedReason(reason), now())
        log.info("Collection of association {} suspended for non-payment by curator {} (suspension {})", associationId, curatorId, suspension.id)
        return toDto(associationId, suspension)
    }

    /**
     * Lifts the suspension in force of association [associationId] by hand, by curator [curatorId]
     * ([BillingSuspensionStore.liftManually]).
     *
     * @param reason mandatory, non-blank after trim, at most [REASON_MAX_LENGTH] characters.
     * @return the state after the lifting (not suspended).
     * @throws UnprocessableEntityException when the reason is blank or too long.
     */
    fun lift(associationId: UUID, reason: String, curatorId: UUID): AdminBillingSuspensionDto {
        val suspension = store.liftManually(associationId, curatorId, checkedReason(reason), now())
        log.info("Suspension {} of association {} lifted by curator {}", suspension.id, associationId, curatorId)
        return toDto(associationId, null)
    }

    /** Associations whose collection is suspended for non-payment, for the debit pass. */
    fun suspendedAssociationIds(): List<UUID> = suspensionRepository.findAssociationIdsInForce()

    /**
     * Debit pass step: lifts the suspension of association [associationId] when no invoice is « à régler par virement »
     * any more ([BillingSuspensionStore.liftAutomatically]), then alerts finances@
     * ([TechnicalAlertKind.BILLING_SUSPENSION_LIFTED]: association, what happened, next step).
     *
     * @return true when this call lifted it.
     */
    fun liftIfNothingDue(associationId: UUID): Boolean {
        val suspension = store.liftAutomatically(associationId, now()) ?: return false
        log.info("Suspension {} of association {} lifted automatically: nothing to pay by transfer any more", suspension.id, associationId)
        val name = profileRepository.findById(associationId).map { it.name }.orElse("?")
        val since = MonthlyInvoiceTexts.date(BillingPeriod.dayOf(suspension.suspendedAt))
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_SUSPENSION_LIFTED,
            "association $name ($associationId), suspension pour impayé du $since levée",
            "plus aucune facture « à régler par virement » (réglées ou contestées) : suspension levée automatiquement par la passe " +
                "de prélèvement ; prochaine étape : rien à faire dans l'application, la collecte des dons et la publication des " +
                "campagnes sont rétablies ; aucun e-mail n'est envoyé à l'association, la prévenir à la main si besoin",
        )
        return true
    }

    /** [reason] trimmed, or 422 when blank or longer than [REASON_MAX_LENGTH]. */
    private fun checkedReason(reason: String): String {
        val trimmed = reason.trim()
        if (trimmed.isEmpty()) throw UnprocessableEntityException("A reason is required")
        if (trimmed.length > REASON_MAX_LENGTH) throw UnprocessableEntityException("Reason exceeds $REASON_MAX_LENGTH characters")
        return trimmed
    }

    /** The curator view of association [associationId] with its suspension in force [suspension] (null: none). */
    private fun toDto(associationId: UUID, suspension: BillingSuspension?) = AdminBillingSuspensionDto(
        suspended = suspension != null,
        suspendedAt = suspension?.suspendedAt,
        suspendedByEmail = suspension?.let { s -> userRepository.findById(s.suspendedBy).map { it.email }.orElse(null) },
        reason = suspension?.reason,
        hasInvoiceToPayByTransfer = transferDueReader.hasInvoiceToPayByTransfer(associationId),
    )

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
