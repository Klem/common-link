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
 * One e-mail to an association about its SEPA direct debit mandate (billing sprint F6 bis, table
 * `direct_debit_mandate_notices`, V121, C2): e-mail 7 after a revocation ([DirectDebitMandateNoticeKind.REVOKED]), or
 * the prior notification of the invoices still due debited on a new signed mandate
 * ([DirectDebitMandateNoticeKind.SIGNED_WITH_DUE]). One per mandate and kind (`UNIQUE (mandate_id, kind)`), inserted
 * by the billing pass in the same transaction as what it announces (transactional outbox), then sent under a lease
 * ([claimedAt]). Never deleted.
 *
 * [collectionDate] (SIGNED_WITH_DUE only) is written before the e-mail leaves, so that an e-mail sent again after an
 * instance stopped between the SMTP sending and [sentAt] announces the same date.
 */
@Entity
@Table(
    name = "direct_debit_mandate_notices",
    uniqueConstraints = [UniqueConstraint(name = "uq_direct_debit_mandate_notices_kind", columnNames = ["mandate_id", "kind"])],
)
class DirectDebitMandateNotice(

    /** Generated in Kotlin before the insert. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID,

    /** The mandate revoked, or the new signed mandate the invoices due are debited on. */
    @Column(name = "mandate_id", nullable = false, updatable = false)
    val mandateId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false, length = 16)
    val kind: DirectDebitMandateNoticeKind,

    /** The rejected invoice that revealed a revocation by the bank (variant of e-mail 7); null otherwise. */
    @Column(name = "invoice_id", updatable = false)
    val invoiceId: UUID? = null,

    /** The announced debit date (SIGNED_WITH_DUE), fixed before the sending; null for REVOKED and before the first attempt. */
    @Column(name = "collection_date")
    var collectionDate: LocalDate? = null,

    /** Lease of the instance sending the e-mail. */
    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,

    /** When the e-mail left. */
    @Column(name = "sent_at")
    var sentAt: Instant? = null,

    /** When the notice became useless before leaving (nothing left to announce). */
    @Column(name = "canceled_at")
    var canceledAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
) {
    /** No address nor amount: ids, kind and state only. */
    override fun toString(): String =
        "DirectDebitMandateNotice(id=$id, mandateId=$mandateId, kind=$kind, sent=${sentAt != null}, canceled=${canceledAt != null})"
}
