package org.commonlink.service

import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.BillingInvoiceNoticeRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * The database side of a revocation's billing effects (billing sprint F6 bis, plan D), each step in its own transaction
 * under the mandate's row lock, so that two instances never apply the same revocation twice. Called by
 * [BillingRevocationService] only.
 */
@Service
class BillingRevocationStore(
    private val mandateRepository: DirectDebitMandateRepository,
    private val invoiceRepository: BillingInvoiceRepository,
    private val invoiceNoticeRepository: BillingInvoiceNoticeRepository,
    private val campaignRepository: CampaignRepository,
    private val mandateNoticeRepository: DirectDebitMandateNoticeRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Invoice statuses moved to « à régler par virement » at once: announced as a debit, no debit created. */
        private val NOT_DEBITED = setOf(BillingInvoiceStatus.SENT, BillingInvoiceStatus.NOTICE_DUE)
    }

    /**
     * First step of the revocation of mandate [mandateId]: every invoice of its association announced as a debit and
     * not debited yet (`SENT` as a direct debit, `NOTICE_DUE`), not contested, → `TRANSFER_DUE` (`MANDATE_REVOKED`), its
     * notices still to send canceled (e-mail 7 replaces them). An invoice paid by transfer already (`SENT` as a transfer)
     * is left as is.
     *
     * Nothing moves when a newer mandate is already signed (`APPROVED`): the invoices due are taken up on it (plan H).
     *
     * @return the `DEBITING` invoices left to resolve at Qonto (not contested: the contestation step cancels those);
     *   null when the revocation is already applied (another instance) or the mandate is no longer `CANCELED`.
     */
    @Transactional
    fun moveDue(mandateId: UUID, now: Instant): List<UUID>? {
        val mandate = lockApplicable(mandateId) ?: return null
        if (newerInForce(mandate)) return emptyList()
        // Ids first, then each row locked and read fresh: an entity loaded before its lock could be stale.
        val debiting = mutableListOf<UUID>()
        var moved = 0
        invoiceRepository.findUncontestedIds(mandate.associationId, NOT_DEBITED + BillingInvoiceStatus.DEBITING).forEach { id ->
            val invoice = invoiceRepository.findForUpdate(id)?.takeIf { it.contestedAt == null } ?: return@forEach
            when {
                invoice.status == BillingInvoiceStatus.DEBITING -> debiting += id
                invoice.status == BillingInvoiceStatus.NOTICE_DUE ||
                    (invoice.status == BillingInvoiceStatus.SENT && invoice.announcedSettlement == BillingInvoiceSettlement.DIRECT_DEBIT) -> {
                    invoice.status = BillingInvoiceStatus.TRANSFER_DUE
                    invoice.transferReason = BillingInvoiceTransferReason.MANDATE_REVOKED
                    invoice.settlementProblem = null
                    invoice.toPayByTransferSince = now
                    invoice.updatedAt = now
                    invoiceNoticeRepository.cancelPending(id, now)
                    moved++
                }
            }
        }
        if (moved > 0) log.info("Revocation of mandate {}: {} invoices to be paid by transfer", mandateId, moved)
        return debiting
    }

    /**
     * Last step of the revocation of mandate [mandateId], once no debit is left to resolve: queues e-mail 7
     * ([DirectDebitMandateNoticeKind.REVOKED], citing [rejectedInvoiceId] when a rejection revealed the revocation) when
     * a campaign of the association is published or paused ([DirectDebitMandateRevocationGuard.PUBLISHED]) or one of its
     * invoices is not paid, then records the revocation as applied. No e-mail when a newer mandate is already signed.
     *
     * @return false when the revocation was already applied (another instance) or the mandate is no longer `CANCELED`.
     */
    @Transactional
    fun finish(mandateId: UUID, rejectedInvoiceId: UUID?, now: Instant): Boolean {
        val mandate = lockApplicable(mandateId) ?: return false
        val associationId = mandate.associationId
        val notify = !newerInForce(mandate) && (
            campaignRepository.existsByAssociationIdAndStatusIn(associationId, DirectDebitMandateRevocationGuard.PUBLISHED) ||
                invoiceRepository.existsByAssociationIdAndStatusNot(associationId, BillingInvoiceStatus.PAID)
            )
        if (notify && mandateNoticeRepository.findByMandateIdAndKind(mandateId, DirectDebitMandateNoticeKind.REVOKED) == null) {
            mandateNoticeRepository.save(
                DirectDebitMandateNotice(
                    id = UUID.randomUUID(), mandateId = mandateId, kind = DirectDebitMandateNoticeKind.REVOKED,
                    invoiceId = rejectedInvoiceId, createdAt = now, updatedAt = now,
                ),
            )
        }
        mandate.revocationAppliedAt = now
        mandate.updatedAt = now
        log.info("Revocation of mandate {} applied (e-mail 7 queued: {})", mandateId, notify)
        return true
    }

    /** Mandate [mandateId] locked, when `CANCELED` for a revocation and not applied yet. Joins the caller's transaction. */
    private fun lockApplicable(mandateId: UUID): DirectDebitMandate? =
        mandateRepository.lockById(mandateId)?.takeIf {
            it.status == DirectDebitMandateStatus.CANCELED && it.endReason?.isRevocation == true && it.revocationAppliedAt == null
        }

    /** Whether the association of [mandate] already signed a newer mandate, now in force. */
    private fun newerInForce(mandate: DirectDebitMandate): Boolean =
        mandateRepository.findFirstByAssociationIdAndStatusIn(mandate.associationId, listOf(DirectDebitMandateStatus.APPROVED)) != null
}
