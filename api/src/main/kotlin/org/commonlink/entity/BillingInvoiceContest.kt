package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * One contestation of an invoice by its association (article 36 of the terms, Julian's request of 17/12/2026; table
 * `billing_invoice_contests`, V125): when the association sent its message, who recorded it, then who lifted it with which
 * answer. An invoice can be contested several times, one at a time (`uq_billing_invoice_contests_active`); the rows are
 * kept for good. The contestation in force is also [BillingInvoice.contestedAt] / [BillingInvoice.contestedBy], which
 * every billing rule reads; both are written together by [org.commonlink.service.BillingContestStore] only.
 */
@Entity
@Table(name = "billing_invoice_contests")
class BillingInvoiceContest(

    /** Generated in Kotlin. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID = UUID.randomUUID(),

    @Column(name = "invoice_id", nullable = false, updatable = false)
    val invoiceId: UUID,

    /**
     * The day the association sent its message (Paris day, entered by the curator, never in the future): the deadlines of
     * article 36 run from it ([org.commonlink.service.BillingContestDeadlines]).
     */
    @Column(name = "message_sent_on", nullable = false, updatable = false)
    val messageSentOn: LocalDate,

    /** When the curator recorded it; same instant as [BillingInvoice.contestedAt] while in force. */
    @Column(name = "contested_at", nullable = false, updatable = false)
    val contestedAt: Instant,

    /** The curator ([User] id) who recorded it. */
    @Column(name = "contested_by", nullable = false, updatable = false)
    val contestedBy: UUID,

    /** When it was lifted; null while in force. Set with [liftedBy] and [answer], or none of them (CHECK). */
    @Column(name = "lifted_at")
    var liftedAt: Instant? = null,

    /** The curator ([User] id) who lifted it. */
    @Column(name = "lifted_by")
    var liftedBy: UUID? = null,

    /** Answer given to the association, trimmed, at most [org.commonlink.service.BillingContestService.ANSWER_MAX_LENGTH] characters. */
    @Column(name = "answer", length = 500)
    var answer: String? = null,
)
