package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * One e-mail to an association after a failed debit of its monthly invoice (billing sprint F6, table
 * `billing_invoice_notices`, V120, C1): the notice of the next presentation (e-mails 3, 4, 5 of Julian's texts of
 * 10/12/2026, and since V123 the [BillingInvoiceNoticeKind.RETRY] of a debit not presented through no fault of the
 * association) or the request of a transfer (e-mail 6). Inserted by [org.commonlink.service.BillingDebitStore] (or
 * [org.commonlink.service.BillingContestStore] for a contestation lifted too late) in the same transaction as the
 * invoice's transition (transactional outbox), at most one per failed debit (`UNIQUE (debit_id)`, [debitId] null for a
 * retry without a debit of its own), then sent by [org.commonlink.service.BillingNoticeService] under a lease
 * ([claimedAt]). Never deleted: the history of the prior notifications of each presentation.
 *
 * [collectionDate] is written before the e-mail leaves (C5), so that an e-mail sent again after an instance stopped
 * between the SMTP sending and [sentAt] announces the same date; null for a [BillingInvoiceNoticeKind.TRANSFER].
 */
@Entity
@Table(
    name = "billing_invoice_notices",
    uniqueConstraints = [UniqueConstraint(name = "uq_billing_invoice_notices_debit", columnNames = ["debit_id"])],
)
class BillingInvoiceNotice(

    /** Generated in Kotlin before the insert. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID,

    @Column(name = "invoice_id", nullable = false, updatable = false)
    val invoiceId: UUID,

    /**
     * The failed debit this notice follows (`UNIQUE`: one notice per failed debit). Null only for a
     * [BillingInvoiceNoticeKind.RETRY] with no debit row of its own: not created at Qonto in time (no row was written),
     * or a contestation lifted too late (the last debit may already carry a notice). Nullable since V123.
     */
    @Column(name = "debit_id", updatable = false)
    val debitId: UUID?,

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false, length = 16)
    val kind: BillingInvoiceNoticeKind,

    /**
     * The invoice's presentation after the transition: the one announced (2 or 3), the last one for a transfer, or the
     * unchanged current one (1 to 3) for a [BillingInvoiceNoticeKind.RETRY].
     */
    @Column(name = "presentation", nullable = false, updatable = false)
    val presentation: Short,

    /** The announced debit date, fixed before the sending (C5); null for a transfer and before the first attempt. */
    @Column(name = "collection_date")
    var collectionDate: LocalDate? = null,

    /** Lease of the instance sending the e-mail (10 minutes). */
    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,

    /** When the e-mail left. */
    @Column(name = "sent_at")
    var sentAt: Instant? = null,

    /** When the notice became useless before leaving (invoice paid, no mandate in force, not payable at Qonto). */
    @Column(name = "canceled_at")
    var canceledAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
) {
    /** Neither the invoice amount nor any address: ids, kind and state only. */
    override fun toString(): String =
        "BillingInvoiceNotice(id=$id, invoiceId=$invoiceId, kind=$kind, presentation=$presentation, sent=${sentAt != null})"
}
