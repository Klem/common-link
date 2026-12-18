package org.commonlink.repository

import jakarta.persistence.LockModeType
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * A donation the monthly invoice may take: its id, its amount and its `confirmedAt` (whose Paris month is the source
 * month of its invoice line, F3 bis), nothing copied.
 */
interface BillableDonationRow {
    fun getId(): UUID
    fun getAmount(): BigDecimal
    fun getConfirmedAt(): Instant
}

/**
 * A [BillableDonationRow] with the name of its campaign: the donations listed on the association's Billing screen
 * (billing sprint F8), for the current-month estimate ([BillingInvoiceRepository.findBillableDonationDetails]) and for an
 * invoice ([BillingInvoiceDonationRepository.findInvoiceDonations]). No donor data.
 */
interface BillableDonationDetailRow : BillableDonationRow {
    fun getCampaignTitle(): String
}

/** Donations collected, not billed, older than the billing floor, of one association. */
interface UnbilledBelowFloorRow {
    fun getAssociationId(): UUID
    fun getDonationCount(): Long
}

/**
 * CommonLink's monthly invoices (billing sprint F3) and the donation reads of the pass of the 1st.
 *
 * Eligibility (plan F3.1): a donation collected (`confirmedAt` set), of a campaign of the association whatever the
 * campaign's or the association's status, with `confirmedAt` in `[from, to)` (Europe/Paris month bounds computed by
 * [org.commonlink.service.BillingPeriod]), and linked to no invoice yet. Portable JPQL with `Instant` bounds: the H2
 * repository test runs the same query shape. No new index on `donations`: these reads run only while a month is open
 * (once a month, plus the retries of a failed association); the billing reads cover a bounded window of two months and
 * `idx_donations_campaign_confirmed` (V27) serves the per-association read; [findUnbilledBelowFloor] scans the whole
 * collected history, accepted at that frequency.
 */
interface BillingInvoiceRepository : JpaRepository<BillingInvoice, UUID> {

    /**
     * Whether [associationId] has an invoice in another status than [status] (an invoice still due when [status] is
     * `PAID`: revocation guard of F6 bis). Served by `uq_billing_invoices_association_period` (leading column).
     */
    fun existsByAssociationIdAndStatusNot(associationId: UUID, status: BillingInvoiceStatus): Boolean

    /**
     * Ids of the invoices of [associationId] in one of [statuses] and not contested, in no particular order: ids only, so
     * that the caller locks each row and reads it fresh ([findForUpdate]). Served by
     * `uq_billing_invoices_association_period` (leading column). Revocation of a mandate, F6 bis.
     */
    @Query("""
        SELECT i.id FROM BillingInvoice i
        WHERE i.associationId = :associationId AND i.status IN :statuses AND i.contestedAt IS NULL
    """)
    fun findUncontestedIds(
        @Param("associationId") associationId: UUID,
        @Param("statuses") statuses: Collection<BillingInvoiceStatus>,
    ): List<UUID>

    /**
     * The invoices of [associationId] to pay by transfer, not contested, oldest month first: « à régler par virement »
     * (`TRANSFER_DUE`), or sent as a transfer invoice (`SENT`, issued without a mandate in force). The list of e-mail 7
     * (F6 bis plan F). Served by `uq_billing_invoices_association_period` (leading column).
     */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.associationId = :associationId
          AND i.contestedAt IS NULL
          AND i.qontoInvoiceNumber IS NOT NULL
          AND (i.status = org.commonlink.entity.BillingInvoiceStatus.TRANSFER_DUE
               OR (i.status = org.commonlink.entity.BillingInvoiceStatus.SENT
                   AND i.announcedSettlement = org.commonlink.entity.BillingInvoiceSettlement.TRANSFER))
        ORDER BY i.periodMonth ASC
    """)
    fun findPayableByTransfer(@Param("associationId") associationId: UUID): List<BillingInvoice>

    /**
     * Invoices of [associationId] taken up on mandate [mandateId] after its signature (F6 bis plan H), oldest month first.
     * Served by `uq_billing_invoices_association_period` (leading column): no index on `announced_mandate_id`.
     */
    fun findByAssociationIdAndAnnouncedMandateIdOrderByPeriodMonthAsc(associationId: UUID, mandateId: UUID): List<BillingInvoice>

    /** Invoices of [associationId], newest month first (served by `uq_billing_invoices_association_period`). */
    fun findByAssociationIdOrderByPeriodMonthDesc(associationId: UUID): List<BillingInvoice>

    // ── Association's Billing screen (billing sprint F8) ──────────────────────────────────────────────────────────

    /**
     * One page of the invoices of [associationId] the association sees: in [statuses] and without [hiddenProblem] (see
     * [org.commonlink.service.BillingInvoiceDisplay]), sorted and paged in the query by [pageable] (billed month or
     * amount, then id; count query derived). Served by `uq_billing_invoices_association_period` (leading column): one
     * invoice per association and month, so a sort on the amount orders a dozen rows a year.
     */
    @Query(
        """
        SELECT i FROM BillingInvoice i
        WHERE i.associationId = :associationId AND i.status IN :statuses
          AND (i.settlementProblem IS NULL OR i.settlementProblem <> :hiddenProblem)
        """,
    )
    fun findVisible(
        @Param("associationId") associationId: UUID,
        @Param("statuses") statuses: Collection<BillingInvoiceStatus>,
        @Param("hiddenProblem") hiddenProblem: BillingInvoiceSettlementProblem,
        pageable: Pageable,
    ): Page<BillingInvoice>

    /**
     * Invoice [id] if it belongs to [associationId] and the association sees it (in [statuses], without
     * [hiddenProblem]): the ownership and visibility check of the detail and of the PDF in one read (primary key).
     */
    @Query(
        """
        SELECT i FROM BillingInvoice i
        WHERE i.id = :id AND i.associationId = :associationId AND i.status IN :statuses
          AND (i.settlementProblem IS NULL OR i.settlementProblem <> :hiddenProblem)
        """,
    )
    fun findVisibleById(
        @Param("id") id: UUID,
        @Param("associationId") associationId: UUID,
        @Param("statuses") statuses: Collection<BillingInvoiceStatus>,
        @Param("hiddenProblem") hiddenProblem: BillingInvoiceSettlementProblem,
    ): BillingInvoice?

    /**
     * The invoices of [associationId] in [statuses], not contested, oldest month first: the candidates of « À régler par
     * virement » of the summary ([org.commonlink.service.BillingInvoiceDisplay.isToPayByTransfer]) and of the invoices due
     * under a suspension for non-payment ([org.commonlink.service.BillingTransferDueReader.isDue]), decided in Kotlin.
     * Served by `uq_billing_invoices_association_period` (association, billed month): filter and order in one index.
     */
    fun findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(
        associationId: UUID,
        statuses: Collection<BillingInvoiceStatus>,
    ): List<BillingInvoice>

    /**
     * The invoice of [associationId] for [periodMonth], if any; also the invoice a late line cites (F3 bis). Served by
     * `uq_billing_invoices_association_period`.
     */
    fun findByAssociationIdAndPeriodMonth(associationId: UUID, periodMonth: YearMonth): BillingInvoice?

    /**
     * Associations with at least one eligible donation in `[from, to)` and no invoice for [periodMonth] yet: the
     * associations the pass of [periodMonth] still has to invoice.
     */
    @Query("""
        SELECT DISTINCT c.association.id
        FROM Donation d
        JOIN d.campaign c
        WHERE d.confirmedAt IS NOT NULL
          AND d.confirmedAt >= :from
          AND d.confirmedAt < :to
          AND NOT EXISTS (SELECT b.donationId FROM BillingInvoiceDonation b WHERE b.donationId = d.id)
          AND NOT EXISTS (
              SELECT i.id FROM BillingInvoice i
              WHERE i.associationId = c.association.id AND i.periodMonth = :periodMonth
          )
    """)
    fun findAssociationsToBill(
        @Param("periodMonth") periodMonth: YearMonth,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): List<UUID>

    /**
     * Whether [associationId] has a donation collected on or after [from] and linked to no invoice yet: a donation a
     * coming pass of the 1st will bill (revocation guard of F6 bis). Same eligibility as [findBillableDonations], served
     * by `idx_donations_campaign_confirmed`.
     */
    @Query("""
        SELECT CASE WHEN COUNT(d) > 0 THEN true ELSE false END
        FROM Donation d
        JOIN d.campaign c
        WHERE c.association.id = :associationId
          AND d.confirmedAt IS NOT NULL
          AND d.confirmedAt >= :from
          AND NOT EXISTS (SELECT b.donationId FROM BillingInvoiceDonation b WHERE b.donationId = d.id)
    """)
    fun existsBillableDonationSince(@Param("associationId") associationId: UUID, @Param("from") from: Instant): Boolean

    /** Eligible donations of [associationId] in `[from, to)`, oldest first: what its next invoice takes. */
    @Query("""
        SELECT d.id AS id, d.amount AS amount, d.confirmedAt AS confirmedAt
        FROM Donation d
        JOIN d.campaign c
        WHERE c.association.id = :associationId
          AND d.confirmedAt IS NOT NULL
          AND d.confirmedAt >= :from
          AND d.confirmedAt < :to
          AND NOT EXISTS (SELECT b.donationId FROM BillingInvoiceDonation b WHERE b.donationId = d.id)
        ORDER BY d.confirmedAt ASC, d.id ASC
    """)
    fun findBillableDonations(
        @Param("associationId") associationId: UUID,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): List<BillableDonationRow>

    /**
     * [findBillableDonations] with the name of each donation's campaign: the same WHERE and order, read by the
     * current-month estimate of the Billing screen (billing sprint F8,
     * [org.commonlink.service.MonthlyInvoiceService.estimateWithDonations]) so that its totals and its list come from
     * one row set. Both queries return the same ids on the same data (proven by `BillingInvoiceRepositoryTest`).
     */
    @Query("""
        SELECT d.id AS id, d.amount AS amount, d.confirmedAt AS confirmedAt, c.name AS campaignTitle
        FROM Donation d
        JOIN d.campaign c
        WHERE c.association.id = :associationId
          AND d.confirmedAt IS NOT NULL
          AND d.confirmedAt >= :from
          AND d.confirmedAt < :to
          AND NOT EXISTS (SELECT b.donationId FROM BillingInvoiceDonation b WHERE b.donationId = d.id)
        ORDER BY d.confirmedAt ASC, d.id ASC
    """)
    fun findBillableDonationDetails(
        @Param("associationId") associationId: UUID,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): List<BillableDonationDetailRow>

    /**
     * Donations collected, linked to no invoice, with `confirmedAt` before [floor], per association: never billed
     * automatically (decision Q2 of F3), reported by an alert at each monthly pass.
     */
    @Query("""
        SELECT c.association.id AS associationId, COUNT(d.id) AS donationCount
        FROM Donation d
        JOIN d.campaign c
        WHERE d.confirmedAt IS NOT NULL
          AND d.confirmedAt < :floor
          AND NOT EXISTS (SELECT b.donationId FROM BillingInvoiceDonation b WHERE b.donationId = d.id)
        GROUP BY c.association.id
    """)
    fun findUnbilledBelowFloor(@Param("floor") floor: Instant): List<UnbilledBelowFloorRow>

    /**
     * Inserts an invoice in status `CALCULATED` unless the association already has one for [periodMonth]. Native
     * `ON CONFLICT (association_id, period_month) DO NOTHING`: returns 0 when another instance made it (or is making
     * it: PostgreSQL waits for its commit), never a raw unique violation. Must run inside the caller's transaction.
     *
     * @param periodMonth First day of the billed month.
     */
    @Modifying
    @Query(
        value = """
            INSERT INTO billing_invoices (id, association_id, period_month, base_amount, fee_rate, net_amount, vat_rate,
                                          vat_amount, total_amount, status, created_at, updated_at)
            VALUES (:id, :associationId, :periodMonth, :base, :feeRate, :net, :vatRate, :vat, :total, 'CALCULATED',
                    :now, :now)
            ON CONFLICT (association_id, period_month) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("id") id: UUID,
        @Param("associationId") associationId: UUID,
        @Param("periodMonth") periodMonth: LocalDate,
        @Param("base") base: BigDecimal,
        @Param("feeRate") feeRate: BigDecimal,
        @Param("net") net: BigDecimal,
        @Param("vatRate") vatRate: BigDecimal,
        @Param("vat") vat: BigDecimal,
        @Param("total") total: BigDecimal,
        @Param("now") now: Instant,
    ): Int

    // ── Issue at Qonto and sending (billing sprint F4) ──────────────────────────────────────────────────────────────

    /**
     * Invoices step A of the issue pass works on (`CALCULATED`, `ISSUING`), oldest billed month first, then by creation:
     * an invoice cited by a late line is issued before the one citing it. The partial index
     * `idx_billing_invoices_in_progress` (V117) holds these rows and those of [findToSend] in this order:
     * `(period_month, created_at)` where the status is `CALCULATED`, `ISSUING` or `ISSUED`, so that it stays small
     * whatever the history. Whether the planner uses it is not proven by a test (a test table of a few rows is read
     * sequentially).
     */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.status IN (org.commonlink.entity.BillingInvoiceStatus.CALCULATED,
                           org.commonlink.entity.BillingInvoiceStatus.ISSUING)
        ORDER BY i.periodMonth ASC, i.createdAt ASC
    """)
    fun findToIssue(): List<BillingInvoice>

    /** Invoices step B of the issue pass sends (`ISSUED`), in the same order; covered by the same partial index. */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.status = org.commonlink.entity.BillingInvoiceStatus.ISSUED
        ORDER BY i.periodMonth ASC, i.createdAt ASC
    """)
    fun findToSend(): List<BillingInvoice>

    /**
     * Invoice [id] read under a row lock (`SELECT … FOR UPDATE`), for a state change of
     * [org.commonlink.service.MonthlyInvoiceIssueStore]. Must run inside a transaction.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM BillingInvoice i WHERE i.id = :id")
    fun findForUpdate(@Param("id") id: UUID): BillingInvoice?

    /**
     * Takes a `CALCULATED` invoice for its creation at Qonto (C3, C4): `ISSUING`, lease [now], first attempt kept (or
     * set to [now]), the dates sent to Qonto. Returns 0 when the invoice is no longer `CALCULATED` (another instance took
     * it). Committed by the caller's transaction **before** the call to Qonto.
     */
    @Modifying
    @Query(
        value = """
            UPDATE billing_invoices
            SET status = 'ISSUING', claimed_at = :now, issue_requested_at = COALESCE(issue_requested_at, :now),
                issue_date = :issueDate, due_date = :dueDate, updated_at = :now
            WHERE id = :id AND status = 'CALCULATED'
        """,
        nativeQuery = true,
    )
    fun claimForIssue(
        @Param("id") id: UUID,
        @Param("now") now: Instant,
        @Param("issueDate") issueDate: LocalDate,
        @Param("dueDate") dueDate: LocalDate,
    ): Int

    /**
     * Takes back an `ISSUING` invoice whose lease ended before [cutoff] (`now − lease`), to search for it at Qonto: the
     * lease becomes [now]. Returns 0 while another instance holds a lease (never doubled in the middle of its call).
     */
    @Modifying
    @Query(
        value = """
            UPDATE billing_invoices
            SET claimed_at = :now, updated_at = :now
            WHERE id = :id AND status = 'ISSUING' AND (claimed_at IS NULL OR claimed_at < :cutoff)
        """,
        nativeQuery = true,
    )
    fun claimIssuing(@Param("id") id: UUID, @Param("now") now: Instant, @Param("cutoff") cutoff: Instant): Int

    /**
     * Takes an `ISSUED` invoice for its sending: lease [now], unless another instance holds a lease that ends after
     * [cutoff] (`now − lease`). Returns the number of rows taken (0 or 1).
     */
    @Modifying
    @Query(
        value = """
            UPDATE billing_invoices
            SET claimed_at = :now, updated_at = :now
            WHERE id = :id AND status = 'ISSUED' AND (claimed_at IS NULL OR claimed_at < :cutoff)
        """,
        nativeQuery = true,
    )
    fun claimForSending(@Param("id") id: UUID, @Param("now") now: Instant, @Param("cutoff") cutoff: Instant): Int

    // ── Debits (billing sprint F5) ───────────────────────────────────────────────────────────────────────────────────

    /**
     * `SENT` invoices announced as a direct debit whose announced date is on or before [until], earliest date first: the
     * candidates of the debit creation. The caller passes a bound wide enough to hold the creation window (C74) and
     * keeps those whose first creation day has come. Covered by the partial index `idx_billing_invoices_to_debit` (V119).
     * A contested invoice is never debited (F6, decision 9).
     */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.status = org.commonlink.entity.BillingInvoiceStatus.SENT
          AND i.announcedSettlement = org.commonlink.entity.BillingInvoiceSettlement.DIRECT_DEBIT
          AND i.announcedSettlementDate <= :until
          AND i.contestedAt IS NULL
        ORDER BY i.announcedSettlementDate ASC, i.createdAt ASC
    """)
    fun findToDebit(@Param("until") until: LocalDate): List<BillingInvoice>

    /**
     * Invoices announced as a direct debit, `SENT` or `DEBITING`, whose announced date is between [from] and [to]
     * (inclusive), not contested (F6): the invoices of the reminders 5 days before (C86). Same partial index.
     */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.status IN (org.commonlink.entity.BillingInvoiceStatus.SENT,
                           org.commonlink.entity.BillingInvoiceStatus.DEBITING)
          AND i.announcedSettlement = org.commonlink.entity.BillingInvoiceSettlement.DIRECT_DEBIT
          AND i.announcedSettlementDate BETWEEN :from AND :to
          AND i.contestedAt IS NULL
        ORDER BY i.associationId ASC, i.announcedSettlementDate ASC, i.periodMonth ASC
    """)
    fun findToRemind(@Param("from") from: LocalDate, @Param("to") to: LocalDate): List<BillingInvoice>

    /** `PAID` invoices not marked paid at Qonto yet (C82); partial index `idx_billing_invoices_to_mark_paid` (V119). */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.status = org.commonlink.entity.BillingInvoiceStatus.PAID AND i.qontoMarkedPaidAt IS NULL
    """)
    fun findToMarkPaid(): List<BillingInvoice>

    // ── Rejections, transfers, contestations (billing sprint F6) ─────────────────────────────────────────────────────

    /**
     * Unpaid invoices (`SENT`, `DEBITING`, `NOTICE_DUE`, `TRANSFER_DUE`, `SETTLEMENT_FAILED`) whose Qonto invoice was not
     * re-read since [cutoff], looking for a transfer (C6). Never those still marked paid at Qonto by CommonLink
     * ([BillingInvoice.qontoMarkedPaidAt]): Qonto would show our own marking. Partial index `idx_billing_invoices_to_check`.
     */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.status IN (org.commonlink.entity.BillingInvoiceStatus.SENT,
                           org.commonlink.entity.BillingInvoiceStatus.DEBITING,
                           org.commonlink.entity.BillingInvoiceStatus.NOTICE_DUE,
                           org.commonlink.entity.BillingInvoiceStatus.TRANSFER_DUE,
                           org.commonlink.entity.BillingInvoiceStatus.SETTLEMENT_FAILED)
          AND i.qontoMarkedPaidAt IS NULL
          AND (i.qontoCheckedAt IS NULL OR i.qontoCheckedAt < :cutoff)
        ORDER BY i.createdAt ASC
    """)
    fun findToCheckAtQonto(@Param("cutoff") cutoff: Instant): List<BillingInvoice>

    /**
     * Invoices no longer paid (a reversed debit) still marked paid at Qonto: to mark unpaid there (F6, plan E). Partial
     * index `idx_billing_invoices_to_unmark_paid`.
     */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.status <> org.commonlink.entity.BillingInvoiceStatus.PAID AND i.qontoMarkedPaidAt IS NOT NULL
    """)
    fun findToUnmarkPaid(): List<BillingInvoice>

    /** `DEBITING` invoices a curator contests: their scheduled debit is to cancel (F6). Index `idx_billing_invoices_contested`. */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.status = org.commonlink.entity.BillingInvoiceStatus.DEBITING AND i.contestedAt IS NOT NULL
    """)
    fun findContestedDebiting(): List<BillingInvoice>

    /**
     * Other invoices of association [associationId] announced as a direct debit on [date], `SENT` or `DEBITING`, besides
     * [excludedId]: e-mail 5 names the one debited that day with the postponed invoice (C12).
     */
    @Query("""
        SELECT i FROM BillingInvoice i
        WHERE i.associationId = :associationId
          AND i.id <> :excludedId
          AND i.status IN (org.commonlink.entity.BillingInvoiceStatus.SENT,
                           org.commonlink.entity.BillingInvoiceStatus.DEBITING)
          AND i.announcedSettlement = org.commonlink.entity.BillingInvoiceSettlement.DIRECT_DEBIT
          AND i.announcedSettlementDate = :date
        ORDER BY i.periodMonth DESC
    """)
    fun findAnnouncedOn(
        @Param("associationId") associationId: UUID,
        @Param("date") date: LocalDate,
        @Param("excludedId") excludedId: UUID,
    ): List<BillingInvoice>
}
