package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * One presentation of a monthly invoice as a SEPA direct debit at Qonto (billing sprint F5, table `billing_debits`,
 * V119, C72). Written `REQUESTED` before the creation call (Qonto ignores idempotency keys: this row, its
 * `UNIQUE (invoice_id, collection_date)` and a search after an uncertain outcome are the only protection against two
 * debits, C78), then followed by re-reading **our** subscription's collection at Qonto (C80). Every change goes through
 * [org.commonlink.service.BillingDebitStore]. Never deleted.
 *
 * [qontoStatus], [statusReasonGroup] and [statusReasonCode] are Qonto's values kept as plain text, without CHECK (C84).
 * Never a `data class`: [toString] prints neither the amount nor the reference.
 */
@Entity
@Table(
    name = "billing_debits",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_billing_debits_invoice_date", columnNames = ["invoice_id", "collection_date"]),
        UniqueConstraint(name = "uq_billing_debits_qonto_subscription", columnNames = ["qonto_subscription_id"]),
        UniqueConstraint(name = "uq_billing_debits_qonto_collection", columnNames = ["qonto_collection_id"]),
    ],
)
class BillingDebit(

    /** Generated in Kotlin before the insert. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID,

    /** The debited invoice ([BillingInvoice]). */
    @Column(name = "invoice_id", nullable = false, updatable = false)
    val invoiceId: UUID,

    /** The mandate debited ([DirectDebitMandate]), checked just before the creation (C76). */
    @Column(name = "mandate_id", nullable = false, updatable = false)
    val mandateId: UUID,

    /** The debit date sent to Qonto: the invoice's announced date, as is (C75). */
    @Column(name = "collection_date", nullable = false, updatable = false)
    val collectionDate: LocalDate,

    /** Amount debited: the invoice's amount including VAT, scale 2 (C79). */
    @Column(name = "amount", nullable = false, updatable = false, precision = 12, scale = 2)
    val amount: BigDecimal,

    /** Remittance information sent to the debtor's bank: the invoice number. */
    @Column(name = "reference", nullable = false, updatable = false, length = 40)
    val reference: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    var status: BillingDebitStatus = BillingDebitStatus.REQUESTED,

    /** Qonto id of the one-off subscription; null while `REQUESTED` or when `REFUSED`. */
    @Column(name = "qonto_subscription_id", length = 64)
    var qontoSubscriptionId: String? = null,

    /** Qonto id of its collection, kept at the first re-read. */
    @Column(name = "qonto_collection_id", length = 64)
    var qontoCollectionId: String? = null,

    /** Qonto's status of the collection at the last re-read (`pending`, `on_hold`, `completed`, `rejected`…). */
    @Column(name = "qonto_status", length = 64)
    var qontoStatus: String? = null,

    /** Qonto's `status_reason_group` of a failed collection (`insufficient_funds`, `no_mandate`…). */
    @Column(name = "status_reason_group", length = 64)
    var statusReasonGroup: String? = null,

    /** Qonto's `status_reason_code` (ISO 20022 code) of a failed collection. */
    @Column(name = "status_reason_code", length = 64)
    var statusReasonCode: String? = null,

    /** When the row was written, before the first creation call. */
    @Column(name = "requested_at", nullable = false, updatable = false)
    val requestedAt: Instant,

    /** Lease of the instance calling Qonto for it (10 minutes); null when none holds it. */
    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,

    /** Last re-read of its collection at Qonto. */
    @Column(name = "followed_at")
    var followedAt: Instant? = null,

    /** When it was seen `completed`. */
    @Column(name = "settled_at")
    var settledAt: Instant? = null,

    /** When it was seen failed or reversed. */
    @Column(name = "failed_at")
    var failedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
) {
    /** Neither the amount nor the reference. */
    override fun toString(): String = "BillingDebit(id=$id, invoiceId=$invoiceId, status=$status)"
}
