package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * CommonLink's monthly invoice of one association (billing sprint F3, table `billing_invoices`, V114): 8 % excl. VAT of
 * the donations collected ("dons encaissés") that it took, VAT 20 %. One per association and per month, guaranteed by
 * the database (`uq_billing_invoices_association_period`). Written by [org.commonlink.service.MonthlyInvoiceWriter]
 * through a native `INSERT … ON CONFLICT DO NOTHING`; the donations it took are in [BillingInvoiceDonation].
 *
 * Since F3 bis (V116), the invoice has one [BillingInvoiceLine] per source month of its donations, each rounded on its
 * own; the amount columns here are the sums of its lines, both written from the same
 * [org.commonlink.service.BillingCalculator.computeInvoice] result (guaranteed by the code, no trigger). An invoice
 * calculated before V116 has no line. `uq_billing_invoices_id_period` is the target of the lines' composite keys.
 *
 * Rates are frozen on the row: a later rate change never rewrites a past invoice. The Qonto columns, the dates and
 * [paidAt] stay empty in F3: issue at Qonto (F4), debits (F5) and settlement (F6) fill them.
 *
 * Since F4 (V117, V118), [org.commonlink.service.MonthlyInvoiceIssueService] issues it at Qonto and
 * [org.commonlink.service.MonthlyInvoiceDeliverer] sends it ([BillingInvoiceStatus]: `CALCULATED → ISSUING → ISSUED →
 * SENT`, or `BLOCKED`). Every state change goes through [org.commonlink.service.MonthlyInvoiceIssueStore], one short
 * transaction each, never a `save` of the issue pass: the three claims are conditional native updates (status, and
 * lease, in the `WHERE`), of which one instance only gets the row; the other transitions read the row under
 * `SELECT … FOR UPDATE`, act only when its status is the expected one, and are written by dirty checking. Two instances
 * never both act on one invoice. [claimedAt] is the lease of the instance working on it (10 minutes), [issueProblem] the
 * reason it waits or is blocked. Its PDF is in [BillingInvoiceDocument].
 *
 * Since F5 (V119), an invoice announced as a direct debit is debited at its [announcedSettlementDate]
 * ([org.commonlink.service.BillingDebitService]): `SENT → DEBITING → PAID`, or `SETTLEMENT_FAILED` (reason in
 * [settlementProblem], handled by hand). Its debits are in [BillingDebit]; the changes go through
 * [org.commonlink.service.BillingDebitStore].
 *
 * Since F6 (V120), a rejected or refunded debit is presented again: `DEBITING` (or `PAID`) → `NOTICE_DUE` → (notice
 * e-mail, [BillingInvoiceNotice]) → `SENT` with the next [presentation] and date, at most 3 presentations, then
 * `TRANSFER_DUE` (reason in [transferReason]). A transfer seen at Qonto settles the invoice from any unpaid status
 * ([qontoCheckedAt]); a curator holds it while its amount is contested ([contestedAt]).
 */
@Entity
@Table(
    name = "billing_invoices",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_billing_invoices_association_period", columnNames = ["association_id", "period_month"]),
        UniqueConstraint(name = "uq_billing_invoices_qonto_invoice_id", columnNames = ["qonto_invoice_id"]),
        UniqueConstraint(name = "uq_billing_invoices_id_period", columnNames = ["id", "period_month"]),
    ],
)
class BillingInvoice(

    /** Generated in Kotlin before the native insert. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID,

    @Column(name = "association_id", nullable = false, updatable = false)
    val associationId: UUID,

    /** Billed month, Europe/Paris; stored as its first day. */
    @Convert(converter = YearMonthDateConverter::class)
    @Column(name = "period_month", nullable = false, updatable = false)
    val periodMonth: YearMonth,

    /** Sum of the amounts of the linked donations (= sum of the lines' bases), scale 2. */
    @Column(name = "base_amount", nullable = false, updatable = false, precision = 12, scale = 2)
    val baseAmount: BigDecimal,

    /** Fee rate applied, frozen on the row (0.0800), the same on every line. */
    @Column(name = "fee_rate", nullable = false, updatable = false, precision = 5, scale = 4)
    val feeRate: BigDecimal,

    /** Amount excluding VAT: sum of the lines' amounts, each `base × fee rate` rounded HALF_UP to the cent. */
    @Column(name = "net_amount", nullable = false, updatable = false, precision = 12, scale = 2)
    val netAmount: BigDecimal,

    /** VAT rate applied, frozen on the row (0.2000), the same on every line. */
    @Column(name = "vat_rate", nullable = false, updatable = false, precision = 5, scale = 4)
    val vatRate: BigDecimal,

    /** VAT: sum of the lines' VAT, each `net × VAT rate` rounded HALF_UP to the cent (Qonto's method). */
    @Column(name = "vat_amount", nullable = false, updatable = false, precision = 12, scale = 2)
    val vatAmount: BigDecimal,

    /** Amount including VAT: `net + VAT` (CHECK in V114). */
    @Column(name = "total_amount", nullable = false, updatable = false, precision = 12, scale = 2)
    val totalAmount: BigDecimal,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    var status: BillingInvoiceStatus = BillingInvoiceStatus.CALCULATED,

    /** Qonto id of the issued invoice (F4); unique. */
    @Column(name = "qonto_invoice_id", length = 64)
    var qontoInvoiceId: String? = null,

    /** Number Qonto gave the invoice (`F-AAAA-NNN`, F4). */
    @Column(name = "qonto_invoice_number", length = 40)
    var qontoInvoiceNumber: String? = null,

    /** Issue date sent to Qonto (F4): the 1st, or the day of a catch-up. */
    @Column(name = "issue_date")
    var issueDate: LocalDate? = null,

    /**
     * Due date printed on the Qonto invoice, the 15th (F4, [org.commonlink.service.BillingPeriod.dueDateOf]); never
     * changed once issued. The debit happens at [announcedSettlementDate], which is this date unless our e-mail left too
     * late.
     */
    @Column(name = "due_date")
    var dueDate: LocalDate? = null,

    /**
     * When the invoice became paid (F5): the re-read that saw its debit `completed`, or Qonto's payment date when Qonto
     * already showed it paid; cleared again if the debit is returned or refunded.
     */
    @Column(name = "paid_at")
    var paidAt: Instant? = null,

    /** First creation attempt at Qonto (F4, written with `ISSUING`); lower bound of the search after an uncertain outcome. */
    @Column(name = "issue_requested_at")
    var issueRequestedAt: Instant? = null,

    /** Lease of the instance working on the invoice (F4, 10 minutes); null when none holds it. */
    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,

    /** Why the invoice waits (`CALCULATED`, `ISSUED`) or is `BLOCKED` (F4); null otherwise. */
    @Enumerated(EnumType.STRING)
    @Column(name = "issue_problem", length = 40)
    var issueProblem: BillingInvoiceIssueProblem? = null,

    /** When our invoice e-mail left (F4): the date of the prior notification of the debit, read by F5. */
    @Column(name = "sent_at")
    var sentAt: Instant? = null,

    /** How the invoice was sent (F4). */
    @Enumerated(EnumType.STRING)
    @Column(name = "sent_channel", length = 16)
    var sentChannel: BillingInvoiceSendChannel? = null,

    /** What our e-mail announced (F4): a direct debit on [announcedSettlementDate], or a transfer by that date. */
    @Enumerated(EnumType.STRING)
    @Column(name = "announced_settlement", length = 16)
    var announcedSettlement: BillingInvoiceSettlement? = null,

    /**
     * The date our e-mail announced (V118, Klem's decision of 09/12): the debit date, or the transfer deadline. [dueDate]
     * when the e-mail left at least [org.commonlink.service.BillingPeriod.MIN_NOTICE_DAYS] days before it, otherwise the
     * next 15th that leaves them ([org.commonlink.service.BillingPeriod.announcedSettlementDateOf]); never before
     * [dueDate] (CHECK), required once `SENT`. F5 debits at this date.
     */
    @Column(name = "announced_settlement_date")
    var announcedSettlementDate: LocalDate? = null,

    /**
     * When the invoice became `ISSUED` (V118): start of the wait for its PDF and for Qonto, alerted after 24 hours
     * ([BillingInvoiceIssueProblem.QONTO_DELAYED]). Required for `ISSUED` and `SENT`.
     */
    @Column(name = "issued_at")
    var issuedAt: Instant? = null,

    /** Why the invoice is `SETTLEMENT_FAILED` (F5, V119); null otherwise. */
    @Enumerated(EnumType.STRING)
    @Column(name = "settlement_problem", length = 32)
    var settlementProblem: BillingInvoiceSettlementProblem? = null,

    /**
     * When the invoice was marked paid at Qonto after its debit was settled (F5, V119); null while still to do (retried
     * at each pass) or when Qonto already showed it paid.
     */
    @Column(name = "qonto_marked_paid_at")
    var qontoMarkedPaidAt: Instant? = null,

    /**
     * Which presentation [announcedSettlementDate] is for (F6, V120): 1 = announced by the invoice e-mail, 2 = new
     * presentation after a rejection or a refund, 3 = postponement to a 15th. Never above 3 (CHECK).
     */
    @Column(name = "presentation", nullable = false)
    var presentation: Short = 1,

    /**
     * When the notice announcing the current presentation left (F6, V120): presentations 2 and 3; null for the 1st,
     * announced by the invoice e-mail ([sentAt]). See [announcedAt].
     */
    @Column(name = "notice_sent_at")
    var noticeSentAt: Instant? = null,

    /** Why the invoice is `TRANSFER_DUE` (F6, V120); null otherwise. */
    @Enumerated(EnumType.STRING)
    @Column(name = "transfer_reason", length = 32)
    var transferReason: BillingInvoiceTransferReason? = null,

    /**
     * When the invoice last entered `TRANSFER_DUE` or `SETTLEMENT_FAILED` (billing sprint part 2, point 4, V124, B4a):
     * read only while it is « à régler par virement »
     * ([org.commonlink.service.BillingInvoiceDisplay.toPayByTransferSince]); null on the invoices that entered those
     * statuses before V124 (no backfill).
     */
    @Column(name = "to_pay_by_transfer_since")
    var toPayByTransferSince: Instant? = null,

    /**
     * When a curator recorded that the association contests the amount (F6, V120, decision 9): no notice, reminder nor
     * debit until [org.commonlink.service.BillingContestService.lift]. Set with [contestedBy], or neither (CHECK). The
     * contestation in force only: every contestation, lifted ones included, is in [BillingInvoiceContest] (V125).
     */
    @Column(name = "contested_at")
    var contestedAt: Instant? = null,

    /** The curator ([User] id) who recorded the contestation; null when not contested. */
    @Column(name = "contested_by")
    var contestedBy: UUID? = null,

    /** Last re-read of the Qonto invoice looking for a transfer (F6, V120, C6); null before the first. */
    @Column(name = "qonto_checked_at")
    var qontoCheckedAt: Instant? = null,

    /**
     * The direct debit mandate announced by the e-mail sent at its signature (F6 bis, V121, C6): the debit is then
     * created on this mandate only; null otherwise (the rule of F5 on the signature date applies).
     */
    @Column(name = "announced_mandate_id")
    var announcedMandateId: UUID? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
) {
    /**
     * When the e-mail announcing the current presentation left: the notice of a presentation 2 or 3 ([noticeSentAt]),
     * else the invoice e-mail ([sentAt]); null before the invoice e-mail. A mandate signed on that Paris day or later
     * does not serve that announcement ([org.commonlink.service.BillingDebitService.announcedByEmail]).
     */
    fun announcedAt(): Instant? = noticeSentAt ?: sentAt
}
