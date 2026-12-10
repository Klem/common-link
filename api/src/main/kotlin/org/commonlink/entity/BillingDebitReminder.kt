package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Table
import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The reminder e-mail of the debits of one association on one date, sent 5 days before (billing sprint F5, table
 * `billing_debit_reminders`, V119, C86): one per association and date, guaranteed by the primary key. Written and
 * changed by native statements only ([org.commonlink.repository.BillingDebitReminderRepository]); mapped so that the
 * schema is validated and readable in tests. Never deleted.
 */
@Entity
@Table(name = "billing_debit_reminders")
@IdClass(BillingDebitReminder.Key::class)
class BillingDebitReminder(

    @Id
    @Column(name = "association_id", nullable = false, updatable = false)
    val associationId: UUID,

    /** The debit date the reminder announces. */
    @Id
    @Column(name = "collection_date", nullable = false, updatable = false)
    val collectionDate: LocalDate,

    /** Lease of the instance sending it (10 minutes); null when none holds it. */
    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,

    /** When the e-mail left; null until then. */
    @Column(name = "sent_at")
    var sentAt: Instant? = null,

    /** How many invoices the e-mail listed. */
    @Column(name = "invoice_count")
    var invoiceCount: Int? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) {
    /** Composite key (association, date). */
    data class Key(val associationId: UUID? = null, val collectionDate: LocalDate? = null) : Serializable

    override fun toString(): String = "BillingDebitReminder(associationId=$associationId, collectionDate=$collectionDate)"
}
