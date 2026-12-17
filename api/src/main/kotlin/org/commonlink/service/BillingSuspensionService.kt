package org.commonlink.service

import org.commonlink.dto.AdminBillingSuspensionDto
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.exception.BillingSuspensionErrorCode
import org.commonlink.exception.BillingSuspensionUnprocessableException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UnprocessableEntityException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.commonlink.repository.UserRepository
import org.commonlink.service.accounting.AccountingOperationService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Suspension of an association's donation collection for non-payment (billing sprint part 2, point 4, F9; Julian's rule
 * of 15/12/2026 and answers of 17/12/2026). The formal notice is sent by hand when an invoice goes « À régler par
 * virement » after the failed postponement; the association has [FORMAL_NOTICE_MIN_DAYS] days to pay (article 31): the
 * curator enters the day it was sent, checked here ([suspend]). The curator decides the suspension, never the
 * application; it has the effect of a revocation of the direct debit mandate while in force
 * ([DirectDebitMandateStandingService]: donations refused, publication blocked, campaigns keep their status). It is
 * lifted by the curator ([lift], e.g. after a payment plan) or by the debit pass once nothing is due any more
 * ([liftIfNothingDue], rule C: [BillingTransferDueReader.hasInvoiceDue]; alerted to finances@). Each step queues an
 * e-mail to the association, sent by the billing sweep ([BillingSuspensionNoticeService]); its Billing screen and
 * « Mandat de prélèvement » tab show a banner while in force. A mandate signed while it is in force is alerted to
 * finances@ ([alertMandateSignedWhileSuspended]). Every change goes through [BillingSuspensionStore] and the compliance
 * journal, and is logged at `info` (ids only, never the reason).
 */
@Service
class BillingSuspensionService(
    private val store: BillingSuspensionStore,
    private val suspensionRepository: BillingSuspensionRepository,
    private val profileRepository: AssociationProfileRepository,
    private val userRepository: UserRepository,
    private val invoiceRepository: BillingInvoiceRepository,
    private val transferDueReader: BillingTransferDueReader,
    private val noticeService: BillingSuspensionNoticeService,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the changes and of today's Paris day; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Maximum reason length, after trim. Mirrored by [org.commonlink.dto.BillingSuspendRequest] and the curator card. */
        const val REASON_MAX_LENGTH = 500

        /**
         * Days the association has to pay after the formal notice (article 31): a suspension is allowed once
         * `formalNoticeSentOn + FORMAL_NOTICE_MIN_DAYS <= today` (Paris; a notice of 01/03 allows one from 16/03).
         * Mirrored by the curator card (`BILLING_FORMAL_NOTICE_MIN_DAYS`).
         */
        const val FORMAL_NOTICE_MIN_DAYS = 15L
    }

    /**
     * The suspension state of association [associationId] for the curator card: in force or not (since when, by whom,
     * why, after which formal notice), and whether an invoice is « à régler par virement ». Reads the database only.
     *
     * @throws NotFoundException when the association does not exist.
     */
    @Transactional(readOnly = true)
    fun state(associationId: UUID): AdminBillingSuspensionDto {
        if (!profileRepository.existsById(associationId)) throw NotFoundException("Association not found")
        return toDto(associationId, suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId))
    }

    /**
     * Suspends the collection of association [associationId] for non-payment, by curator [curatorId], after the formal
     * notice sent on [formalNoticeSentOn] ([BillingSuspensionStore.suspend], which queues the suspension e-mail).
     *
     * @param reason mandatory, non-blank after trim, at most [REASON_MAX_LENGTH] characters.
     * @param formalNoticeSentOn not after today and at least [FORMAL_NOTICE_MIN_DAYS] days before it (Europe/Paris).
     * @return the state after the suspension.
     * @throws UnprocessableEntityException when the reason is blank or too long (HTTP 422, like the request's bean validation).
     * @throws BillingSuspensionUnprocessableException `BILLING_FORMAL_NOTICE_IN_FUTURE`, `BILLING_FORMAL_NOTICE_TOO_RECENT` (422).
     */
    fun suspend(associationId: UUID, reason: String, formalNoticeSentOn: LocalDate, curatorId: UUID): AdminBillingSuspensionDto {
        val checked = checkedReason(reason)
        checkFormalNotice(associationId, formalNoticeSentOn)
        val suspension = store.suspend(associationId, curatorId, checked, formalNoticeSentOn, now())
        log.info("Collection of association {} suspended for non-payment by curator {} (suspension {})", associationId, curatorId, suspension.id)
        return toDto(associationId, suspension)
    }

    /**
     * Lifts the suspension in force of association [associationId] by hand, by curator [curatorId]
     * ([BillingSuspensionStore.liftManually], which queues the lifting e-mail).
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
     * Debit pass step: lifts the suspension of association [associationId] when nothing is due any more
     * ([BillingSuspensionStore.liftAutomatically], rule C), then alerts finances@
     * ([TechnicalAlertKind.BILLING_SUSPENSION_LIFTED]: association, what happened, whether the collection is restored and
     * the lifting e-mail queued, next step).
     *
     * @return true when this call lifted it.
     */
    fun liftIfNothingDue(associationId: UUID): Boolean {
        val suspension = store.liftAutomatically(associationId, now()) ?: return false
        log.info("Suspension {} of association {} lifted automatically: nothing due any more", suspension.id, associationId)
        val name = profileRepository.findById(associationId).map { it.name }.orElse("?")
        val since = MonthlyInvoiceTexts.date(BillingPeriod.dayOf(suspension.suspendedAt))
        val stopped = noticeService.stillStopped(associationId)
        val outcome = when {
            stopped != null ->
                "la collecte des dons reste arrêtée (${stopped.label}) : l'e-mail « La collecte de vos campagnes reprend » ne " +
                    "partira pas ; prochaine étape : rien à faire pour l'impayé"
            !noticeService.suspensionEmailSent(suspension) ->
                "la collecte des dons et la publication des campagnes sont rétablies ; l'e-mail de suspension n'était pas encore " +
                    "parti : il est annulé, et l'association ne reçoit pas non plus l'e-mail de reprise ; prochaine étape : rien à " +
                    "faire dans l'application"
            else ->
                "la collecte des dons et la publication des campagnes sont rétablies ; l'e-mail « La collecte de vos campagnes " +
                    "reprend » part à l'association au prochain balayage de facturation ; prochaine étape : rien à faire dans " +
                    "l'application"
        }
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_SUSPENSION_LIFTED,
            "association $name ($associationId), suspension pour impayé du $since levée",
            "plus aucune facture due (ni « à régler par virement », ni reprise sur un nouveau mandat de prélèvement et non " +
                "réglée ; réglées ou contestées) : suspension levée automatiquement par la passe de prélèvement ; $outcome",
        )
        return true
    }

    /**
     * Debit pass step, right after [BillingNewMandateStore.takeUp] took up the newly signed [mandate] (once per mandate:
     * `due_announced_at`): when the collection of its association is suspended for non-payment, alerts finances@
     * ([TechnicalAlertKind.BILLING_MANDATE_SIGNED_WHILE_SUSPENDED]): association, invoices taken up (number, amount),
     * what happened, next step. Nothing else changes: the suspension stays in force until the invoices taken up are paid
     * (rule C), unless the curator lifts it. Alerted even when nothing was taken up (the invoices due then stay to pay by
     * transfer), since the curator may still want to lift it.
     *
     * @return true when an alert was raised.
     */
    fun alertMandateSignedWhileSuspended(mandate: DirectDebitMandate): Boolean {
        val associationId = mandate.associationId
        val suspension = suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) ?: return false
        val name = profileRepository.findById(associationId).map { it.name }.orElse("?")
        val since = MonthlyInvoiceTexts.date(BillingPeriod.dayOf(suspension.suspendedAt))
        // Never null: takeUp takes signed mandates only.
        val signedOn = DirectDebitMandateStandingService.signedOn(mandate.signedAt)?.let { MonthlyInvoiceTexts.date(it) } ?: "?"
        val takenUp = invoiceRepository.findByAssociationIdAndAnnouncedMandateIdOrderByPeriodMonthAsc(associationId, mandate.id!!)
        val detail = if (takenUp.isEmpty()) {
            "aucune facture reprise sur ce mandat de prélèvement ; prochaine étape : la suspension reste en vigueur jusqu'au règlement " +
                "des factures dues ; le curateur décide de la lever ou non"
        } else {
            "factures reprises : " + takenUp.joinToString(", ") { "n° ${it.qontoInvoiceNumber} (montant TTC ${it.totalAmount} EUR)" } +
                " ; elles seront prélevées sur le nouveau mandat de prélèvement, après l'e-mail qui en annonce la date ; prochaine " +
                "étape : la suspension reste en vigueur jusqu'au règlement des factures reprises ; le curateur décide de la lever ou non"
        }
        log.info("Mandate {} signed while association {} is suspended for non-payment (suspension {})", mandate.id, associationId, suspension.id)
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_MANDATE_SIGNED_WHILE_SUSPENDED,
            "association $name ($associationId), mandat de prélèvement ${mandate.id} signé le $signedOn pendant la suspension du $since",
            detail,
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

    /** 422 with a code when [formalNoticeSentOn] is after today or less than [FORMAL_NOTICE_MIN_DAYS] days ago (Paris). */
    private fun checkFormalNotice(associationId: UUID, formalNoticeSentOn: LocalDate) {
        val today = LocalDate.ofInstant(clock.instant(), AccountingOperationService.ZONE)
        if (formalNoticeSentOn.isAfter(today)) {
            throw BillingSuspensionUnprocessableException(
                BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_IN_FUTURE, "Formal notice dated in the future for association $associationId",
            )
        }
        if (formalNoticeSentOn.plusDays(FORMAL_NOTICE_MIN_DAYS).isAfter(today)) {
            throw BillingSuspensionUnprocessableException(
                BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_TOO_RECENT,
                "Formal notice sent less than $FORMAL_NOTICE_MIN_DAYS days ago for association $associationId",
            )
        }
    }

    /** The curator view of association [associationId] with its suspension in force [suspension] (null: none). */
    private fun toDto(associationId: UUID, suspension: BillingSuspension?) = AdminBillingSuspensionDto(
        suspended = suspension != null,
        suspendedAt = suspension?.suspendedAt,
        suspendedByEmail = suspension?.let { s -> userRepository.findById(s.suspendedBy).map { it.email }.orElse(null) },
        reason = suspension?.reason,
        hasInvoiceToPayByTransfer = transferDueReader.hasInvoiceToPayByTransfer(associationId),
        formalNoticeSentOn = suspension?.formalNoticeSentOn,
    )

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
