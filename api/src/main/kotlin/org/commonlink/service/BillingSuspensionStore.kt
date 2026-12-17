package org.commonlink.service

import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.BillingSuspensionLiftCause
import org.commonlink.entity.BillingSuspensionNotice
import org.commonlink.entity.BillingSuspensionNoticeKind
import org.commonlink.entity.ComplianceAuditSubjectType
import org.commonlink.exception.BillingSuspensionConflictException
import org.commonlink.exception.BillingSuspensionErrorCode
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingSuspensionNoticeRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The state changes of a suspension for non-payment (billing sprint part 2, point 4, F9), on the model of
 * [BillingContestStore]: one short transaction per method, never an HTTP call here. Each change, its compliance journal
 * entry ([ComplianceAuditLogService.BILLING_SUSPENSION_DECIDED], [ComplianceAuditLogService.BILLING_SUSPENSION_LIFTED])
 * and the e-mail it queues for the association ([BillingSuspensionNotice], Julian's answers of 17/12/2026: SUSPENDED
 * with the suspension, LIFTED with its lifting; sent later by [BillingSuspensionNoticeService], which decides then
 * whether it still leaves) commit together. A lifting reads the suspension in force under a row lock as the first load
 * of the request (the controller passes ids only, so `open-in-view` serves no stale copy): a manual lifting and the
 * automatic one never both lift it.
 */
@Service
class BillingSuspensionStore(
    private val suspensionRepository: BillingSuspensionRepository,
    private val noticeRepository: BillingSuspensionNoticeRepository,
    private val profileRepository: AssociationProfileRepository,
    private val transferDueReader: BillingTransferDueReader,
    private val auditLog: ComplianceAuditLogService,
) {

    /**
     * Suspends the collection of association [associationId] for non-payment, decided by curator [curatorId] for
     * [reason] (already trimmed and checked by [BillingSuspensionService]) at [now], after the formal notice sent on
     * [formalNoticeSentOn] (already checked by [BillingSuspensionService]: at least 15 days before, never in the future).
     * Journaled with the formal notice date and the invoices « à régler par virement » at that instant; the suspension
     * e-mail is queued ([BillingSuspensionNoticeKind.SUSPENDED]).
     *
     * @throws NotFoundException when the association does not exist.
     * @throws BillingSuspensionConflictException `BILLING_ALREADY_SUSPENDED` (also when a concurrent suspension wins the
     *   unique index `uq_billing_suspensions_active`), `BILLING_NOTHING_TO_PAY_BY_TRANSFER`
     *   ([BillingTransferDueReader.invoicesToPayByTransfer] empty: the condition to suspend is unchanged by rule C).
     */
    @Transactional
    fun suspend(associationId: UUID, curatorId: UUID, reason: String, formalNoticeSentOn: LocalDate, now: Instant): BillingSuspension {
        if (!profileRepository.existsById(associationId)) throw NotFoundException("Association not found")
        if (suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) != null) throw alreadySuspended(associationId)
        val invoices = transferDueReader.invoicesToPayByTransfer(associationId)
        if (invoices.isEmpty()) {
            throw BillingSuspensionConflictException(
                BillingSuspensionErrorCode.BILLING_NOTHING_TO_PAY_BY_TRANSFER,
                "Association $associationId has no invoice to pay by transfer",
            )
        }
        val suspension = try {
            suspensionRepository.saveAndFlush(
                BillingSuspension(
                    associationId = associationId, suspendedAt = now, suspendedBy = curatorId, reason = reason,
                    formalNoticeSentOn = formalNoticeSentOn,
                ),
            )
        } catch (ex: DataIntegrityViolationException) {
            throw alreadySuspended(associationId)
        }
        queue(suspension, BillingSuspensionNoticeKind.SUSPENDED, now)
        auditLog.append(
            eventType = ComplianceAuditLogService.BILLING_SUSPENSION_DECIDED,
            subjectType = ComplianceAuditSubjectType.ASSOCIATION,
            payload = mapOf(
                "suspensionId" to suspension.id.toString(),
                "reason" to reason,
                "formalNoticeSentOn" to formalNoticeSentOn.toString(),
                "invoices" to invoices.map {
                    mapOf(
                        "id" to it.id.toString(),
                        "number" to it.qontoInvoiceNumber,
                        "toPayByTransferSince" to BillingInvoiceDisplay.toPayByTransferSince(it)?.toString(),
                    )
                },
            ),
            subjectId = associationId,
            actorUserId = curatorId,
        )
        return suspension
    }

    /**
     * Lifts the suspension in force of association [associationId] by hand: curator [curatorId], for [reason] (already
     * trimmed and checked), at [now] (e.g. after a payment plan), whatever is still due. Queues the lifting e-mail.
     *
     * @throws NotFoundException when the association does not exist.
     * @throws BillingSuspensionConflictException `BILLING_NOT_SUSPENDED`.
     */
    @Transactional
    fun liftManually(associationId: UUID, curatorId: UUID, reason: String, now: Instant): BillingSuspension {
        if (!profileRepository.existsById(associationId)) throw NotFoundException("Association not found")
        val suspension = suspensionRepository.findInForceForUpdate(associationId)
            ?: throw BillingSuspensionConflictException(
                BillingSuspensionErrorCode.BILLING_NOT_SUSPENDED, "Association $associationId is not suspended for non-payment",
            )
        lift(suspension, BillingSuspensionLiftCause.MANUAL, curatorId, reason, now)
        return suspension
    }

    /**
     * Lifts the suspension in force of association [associationId] at [now] when nothing is due any more (rule C of
     * Julian's answers of 17/12/2026, [BillingTransferDueReader.hasInvoiceDue]: no invoice « à régler par virement », and
     * no invoice taken up on a new mandate still unpaid; a contested invoice does not count), read under the suspension's
     * row lock. Queues the lifting e-mail.
     *
     * @return the suspension lifted, or null when none is in force or an invoice is still due.
     */
    @Transactional
    fun liftAutomatically(associationId: UUID, now: Instant): BillingSuspension? {
        val suspension = suspensionRepository.findInForceForUpdate(associationId) ?: return null
        if (transferDueReader.hasInvoiceDue(associationId)) return null
        lift(suspension, BillingSuspensionLiftCause.AUTOMATIC, null, null, now)
        return suspension
    }

    /** Writes the lifting of [suspension], queues its e-mail ([BillingSuspensionNoticeKind.LIFTED]) and journals it. */
    private fun lift(suspension: BillingSuspension, cause: BillingSuspensionLiftCause, curatorId: UUID?, reason: String?, now: Instant) {
        suspension.liftedAt = now
        suspension.liftCause = cause
        suspension.liftedBy = curatorId
        suspension.liftReason = reason
        queue(suspension, BillingSuspensionNoticeKind.LIFTED, now)
        auditLog.append(
            eventType = ComplianceAuditLogService.BILLING_SUSPENSION_LIFTED,
            subjectType = ComplianceAuditSubjectType.ASSOCIATION,
            payload = mapOf("suspensionId" to suspension.id.toString(), "cause" to cause.name, "reason" to reason),
            subjectId = suspension.associationId,
            actorUserId = curatorId,
        )
    }

    /** Queues the e-mail [kind] of [suspension] (once: `uq_billing_suspension_notices_kind`, a suspension changes once each way). */
    private fun queue(suspension: BillingSuspension, kind: BillingSuspensionNoticeKind, now: Instant) {
        noticeRepository.save(BillingSuspensionNotice(suspensionId = suspension.id, kind = kind, createdAt = now, updatedAt = now))
    }

    /** The conflict of a suspension decided while one is in force. */
    private fun alreadySuspended(associationId: UUID) = BillingSuspensionConflictException(
        BillingSuspensionErrorCode.BILLING_ALREADY_SUSPENDED, "Association $associationId is already suspended for non-payment",
    )
}
