package org.commonlink.service

import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.BillingInvoiceNoticeRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * Takes up the invoices still due on a newly signed SEPA direct debit mandate (billing sprint F6 bis, plan H; decision
 * 12 of the part 2 plan: « après un nouveau mandat, les factures encore dues sont prélevées le 15, au plus tôt 10 jours
 * après la signature ; l'association en est informée à la signature »). Called by the debit pass
 * ([BillingDebitService.runPending]) once per signed mandate (`due_announced_at`), under the mandate's row lock, after
 * the revocations are applied and before the e-mails about the mandates are sent.
 *
 * Each invoice taken up becomes `NOTICE_DUE` on that mandate (`announced_mandate_id`), at presentation 1 (a new account
 * has the whole cycle: presentation, new presentation, postponement — K2), its notices still to send canceled, and one
 * e-mail announces them all ([DirectDebitMandateNoticeKind.SIGNED_WITH_DUE], sent by [DirectDebitMandateNoticeService]):
 * their date is fixed only when that e-mail leaves, so a debit never comes before its notice.
 */
@Service
class BillingNewMandateStore(
    private val mandateRepository: DirectDebitMandateRepository,
    private val invoiceRepository: BillingInvoiceRepository,
    private val invoiceNoticeRepository: BillingInvoiceNoticeRepository,
    private val mandateNoticeRepository: DirectDebitMandateNoticeRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Statuses an invoice taken up may be in; [takenUp] decides for each one. */
        private val CANDIDATES = setOf(
            BillingInvoiceStatus.TRANSFER_DUE,
            BillingInvoiceStatus.SETTLEMENT_FAILED,
            BillingInvoiceStatus.SENT,
            BillingInvoiceStatus.NOTICE_DUE,
        )

        /** Settlement failures a new mandate solves; the other ones stay handled by hand. */
        private val SOLVED_BY_A_MANDATE = setOf(
            BillingInvoiceSettlementProblem.MANDATE_REPLACED,
            BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE,
        )

        /**
         * Whether [invoice] (not contested, not paid) is taken up on [mandate] (K2 of the F6 bis plan):
         * - « à régler par virement », whatever the reason (revocation, no mandate, postponement failed, refund once the
         *   mandate ended);
         * - « règlement en échec » for a mandate missing or replaced, never for another failure (by hand);
         * - sent to be paid by transfer, for lack of a mandate when its e-mail left;
         * - sent as a direct debit, but announced on another mandate: taken up on an earlier mandate, or announced by an
         *   e-mail that left before this mandate was signed ([BillingDebitService.announcedByEmail]) — the account change
         *   asked by e-mail 3 included;
         * - waiting for its notice on an earlier mandate (taken up there, not announced yet). One waiting for a notice
         *   after a failed debit (F6, `announced_mandate_id` null) is left to it: that e-mail leaves after the signature,
         *   with this mandate ([BillingNoticeService]).
         */
        fun takenUp(invoice: BillingInvoice, mandate: DirectDebitMandate): Boolean = when (invoice.status) {
            BillingInvoiceStatus.TRANSFER_DUE -> true
            BillingInvoiceStatus.SETTLEMENT_FAILED -> invoice.settlementProblem in SOLVED_BY_A_MANDATE
            BillingInvoiceStatus.SENT -> invoice.announcedSettlement == BillingInvoiceSettlement.TRANSFER ||
                !BillingDebitService.announcedFor(mandate, invoice)
            BillingInvoiceStatus.NOTICE_DUE -> invoice.announcedMandateId != null && invoice.announcedMandateId != mandate.id
            else -> false
        }
    }

    /**
     * Takes up on mandate [mandateId], still `APPROVED` and not taken up yet, every invoice of its association due on it
     * ([takenUp]): `NOTICE_DUE` as a direct debit, presentation 1, `announced_mandate_id` = the mandate, transfer reason
     * and settlement problem cleared, its notices still to send canceled; then queues the e-mail announcing them (once
     * per mandate) and records the mandate as taken up, even with nothing to take.
     *
     * @return how many invoices were taken up; null when the mandate is no longer `APPROVED` or was taken up already.
     */
    @Transactional
    fun takeUp(mandateId: UUID, now: Instant): Int? {
        val mandate = mandateRepository.lockById(mandateId)
            ?.takeIf { it.status == DirectDebitMandateStatus.APPROVED && it.dueAnnouncedAt == null && it.signedAt != null }
            ?: return null
        // Ids first, then each row locked and read fresh: an entity loaded before its lock could be stale.
        var taken = 0
        invoiceRepository.findUncontestedIds(mandate.associationId, CANDIDATES).forEach { id ->
            val invoice = invoiceRepository.findForUpdate(id)
                ?.takeIf { it.contestedAt == null && takenUp(it, mandate) } ?: return@forEach
            invoice.status = BillingInvoiceStatus.NOTICE_DUE
            invoice.announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT
            invoice.presentation = 1
            invoice.transferReason = null
            invoice.settlementProblem = null
            invoice.announcedMandateId = mandateId
            invoice.updatedAt = now
            invoiceNoticeRepository.cancelPending(id, now)
            taken++
        }
        if (taken > 0 && mandateNoticeRepository.findByMandateIdAndKind(mandateId, DirectDebitMandateNoticeKind.SIGNED_WITH_DUE) == null) {
            mandateNoticeRepository.save(
                DirectDebitMandateNotice(
                    id = UUID.randomUUID(), mandateId = mandateId, kind = DirectDebitMandateNoticeKind.SIGNED_WITH_DUE,
                    createdAt = now, updatedAt = now,
                ),
            )
        }
        mandate.dueAnnouncedAt = now
        mandate.updatedAt = now
        log.info("New mandate {}: {} invoices due taken up", mandateId, taken)
        return taken
    }
}
