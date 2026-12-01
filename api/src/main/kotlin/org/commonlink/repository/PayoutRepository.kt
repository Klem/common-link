package org.commonlink.repository

import jakarta.persistence.LockModeType
import org.commonlink.entity.BridgePaymentStatus
import org.commonlink.entity.Payout
import org.commonlink.entity.PayoutStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

interface PayoutRepository : JpaRepository<Payout, UUID> {

    fun findByCampaignIdOrderByCreatedAtDesc(campaignId: UUID, pageable: Pageable): Page<Payout>

    fun findByCampaignIdAndIdAndCampaignAssociationId(
        campaignId: UUID,
        id: UUID,
        associationId: UUID,
    ): Payout?

    /** Total count of payouts for a campaign (all statuses). */
    fun countByCampaignId(campaignId: UUID): Long

    /** Count of payouts with a given status. */
    fun countByCampaignIdAndStatus(campaignId: UUID, status: PayoutStatus): Long

    /**
     * Sum of [Payout.amount] for payouts with [status] on [campaignId].
     * Returns null when no rows match; treat as zero.
     */
    @Query("""
        SELECT COALESCE(SUM(p.amount), 0)
        FROM Payout p
        WHERE p.campaign.id = :campaignId
          AND p.status      = :status
    """)
    fun sumAmountByCampaignIdAndStatus(
        @Param("campaignId") campaignId: UUID,
        @Param("status") status: PayoutStatus,
    ): BigDecimal?

    /**
     * Returns confirmed payout amounts grouped by [Payout.typeCode] for budget variance reporting.
     * Each element is [typeCode, sum].
     */
    @Query("""
        SELECT p.typeCode, COALESCE(SUM(p.amount), 0)
        FROM Payout p
        WHERE p.campaign.id = :campaignId
          AND p.status = org.commonlink.entity.PayoutStatus.CONFIRMED
        GROUP BY p.typeCode
    """)
    fun sumConfirmedAmountsByCampaignIdGroupedByTypeCode(
        @Param("campaignId") campaignId: UUID,
    ): List<Array<Any>>

    /** All payouts for a given payee, scoped to the owning association, newest first. */
    fun findByPayeeIdAndPayeeAssociationIdOrderByCreatedAtDesc(
        payeeId: UUID,
        associationId: UUID,
    ): List<Payout>

    /** True if the payee has at least one payout (any status) in the given association. */
    fun existsByPayeeIdAndPayeeAssociationId(payeeId: UUID, associationId: UUID): Boolean

    /** Distinct payee IDs that have at least one payout in the given association — for bulk listing. */
    @Query("SELECT DISTINCT p.payee.id FROM Payout p WHERE p.payee.association.id = :associationId")
    fun findDistinctPayeeIdsByAssociationId(@Param("associationId") associationId: UUID): Set<UUID>

    /**
     * Sum of amounts for payouts still PENDING but whose Bridge transfer is already engaged (a
     * non-null [Payout.bridgeStatus], set inside the locked confirm transaction before Bridge is
     * called).
     *
     * These amounts must be treated as spent: the association may already have authorised the
     * transfer at its bank even though this row has not yet been promoted to CONFIRMED. Without
     * this, two concurrent confirmations could each pass the balance check and both be authorised.
     *
     * Returns null when no rows match; treat as zero.
     */
    @Query("""
        SELECT COALESCE(SUM(p.amount), 0)
        FROM Payout p
        WHERE p.campaign.id     = :campaignId
          AND p.status          = org.commonlink.entity.PayoutStatus.PENDING
          AND p.bridgeStatus IS NOT NULL
    """)
    fun sumInFlightAmountByCampaignId(@Param("campaignId") campaignId: UUID): BigDecimal?

    /**
     * Number of confirmed payouts published by an association, all campaigns combined.
     *
     * Shown on the donor's "My associations" card as the association's transparency record.
     * Only CONFIRMED payouts count: a pending one has not been executed and would overstate it.
     */
    @Query("""
        SELECT COUNT(p)
        FROM Payout p
        WHERE p.campaign.association.id = :associationId
          AND p.status = org.commonlink.entity.PayoutStatus.CONFIRMED
    """)
    fun countConfirmedByAssociationId(@Param("associationId") associationId: UUID): Long

    /**
     * Confirmed payouts of a campaign, oldest first — FIFO consumption order for
     * [org.commonlink.service.DonationAllocationService]. Ties on `confirmedAt` are broken by id
     * so the allocation is identical on every read.
     */
    fun findByCampaignIdAndStatusOrderByConfirmedAtAscIdAsc(campaignId: UUID, status: PayoutStatus): List<Payout>

    /**
     * Payouts confirmed since [since] on associations [donorId] has funded -- feeds the donor
     * engagement feed's "payout confirmé" event ([org.commonlink.service.DonorEngagementService]).
     * Wording at render time must use the D2-validated sentence, never claim on-chain registration
     * of the expense (see `docs/legal/registre-onchain-des-depenses.md`).
     *
     * [since] is never null at the call site -- pass `Instant.EPOCH` for "everything available".
     * A nullable parameter compared with a bare `:since IS NULL OR ...` leaves PostgreSQL unable to
     * infer that parameter's type ("could not determine data type of parameter"), since the `IS
     * NULL` branch gives it no type context; `Instant.EPOCH` sidesteps this entirely.
     *
     * Filtered by **association**, not by the exact campaign the donor funded: a payout on another
     * campaign of the same association is still relevant transparency for a donor who supports it.
     */
    @Query("""
        SELECT p FROM Payout p
        WHERE p.campaign.association.id IN (
            SELECT DISTINCT d.campaign.association.id FROM Donation d
            WHERE d.donor.id = :donorId AND d.confirmedAt IS NOT NULL
        )
        AND p.status = org.commonlink.entity.PayoutStatus.CONFIRMED
        AND p.confirmedAt > :since
        ORDER BY p.confirmedAt DESC
    """)
    fun findConfirmedSinceForDonor(
        @Param("donorId") donorId: UUID,
        @Param("since") since: Instant,
    ): List<Payout>

    /**
     * Everything webhook routing needs of a payout, and deliberately nothing more.
     *
     * Returning the entity here loaded it into the request-scoped persistence context
     * (`open-in-view: true`) *before* any transaction. The transactional step that follows then
     * joined that context, and JPA answered its locked read from the identity map instead of the
     * database — so the row lock was taken while the state examined was the one read before the
     * concurrent thread committed. On 2026-09-22 at 13:50:27Z that made two notifications both
     * settle the same payout, the second one's "already CONFIRMED" guard reading a stale PENDING.
     * A projection cannot become managed, so the locked read inside the transaction is the first
     * load of that row and is necessarily fresh.
     */
    interface PayoutRouting {
        val id: UUID
        val bridgePaymentLinkId: String?

        /**
         * Only ever read to skip work already done — never to decide an outcome, which stays the
         * business of the locked read inside [org.commonlink.service.PayoutConfirmer].
         */
        val status: PayoutStatus

        /**
         * Null once the amount has gone back to the campaign's confirmable balance — releasing a
         * payout is exactly what clears it. Read to tell a settlement that lands on a still-reserved
         * amount from one that lands on an amount already given back.
         */
        val bridgeStatus: BridgePaymentStatus?

        /** When Bridge last told us anything about this payout — what marks a row as stale. */
        val bridgeSyncedAt: Instant?
    }

    /** Routes a notification carrying a Bridge payment-link id. */
    @Query(
        """
        SELECT p.id AS id, p.bridgePaymentLinkId AS bridgePaymentLinkId, p.status AS status,
               p.bridgeStatus AS bridgeStatus, p.bridgeSyncedAt AS bridgeSyncedAt
        FROM Payout p WHERE p.bridgePaymentLinkId = :bridgePaymentLinkId
        """,
    )
    fun findRoutingByBridgePaymentLinkId(@Param("bridgePaymentLinkId") bridgePaymentLinkId: String): PayoutRouting?

    /** Routes a notification that carried only `client_reference`, i.e. the payout id. */
    @Query(
        """
        SELECT p.id AS id, p.bridgePaymentLinkId AS bridgePaymentLinkId, p.status AS status,
               p.bridgeStatus AS bridgeStatus, p.bridgeSyncedAt AS bridgeSyncedAt
        FROM Payout p WHERE p.id = :id
        """,
    )
    fun findRoutingById(@Param("id") id: UUID): PayoutRouting?

    /**
     * Payouts whose Bridge state has not moved for a while and is not terminal.
     *
     * The webhook is the only driver of settlement, so a notification lost on a `200` strands a
     * payout for good — which is exactly what happened three times on 23 September 2026. This is
     * the list [org.commonlink.service.BridgePayoutReconciler] re-reads from Bridge.
     *
     * Ordered oldest first so a sweep that is cut short makes progress on the worst cases.
     */
    @Query(
        """
        SELECT p.id AS id, p.bridgePaymentLinkId AS bridgePaymentLinkId, p.status AS status,
               p.bridgeStatus AS bridgeStatus, p.bridgeSyncedAt AS bridgeSyncedAt
        FROM Payout p
        WHERE p.status = org.commonlink.entity.PayoutStatus.PENDING
          AND p.bridgeStatus IS NOT NULL
          AND p.bridgePaymentLinkId IS NOT NULL
          AND p.bridgeSyncedAt < :notSyncedSince
        ORDER BY p.bridgeSyncedAt ASC
        """,
    )
    fun findStaleInFlight(@Param("notSyncedSince") notSyncedSince: Instant): List<PayoutRouting>

    /**
     * Loads a payout holding a pessimistic write lock on its row.
     *
     * Only ever call this on a payout that is **not** already in the persistence context, or the
     * lock is taken while the state examined comes from the identity map: see [PayoutRouting].
     *
     * Bridge delivers its notifications concurrently — `payment.transaction.updated` and
     * `payment.link.updated` for one settlement arrived 7 ms apart on 2026-09-22 — so two threads
     * reached [org.commonlink.service.PayoutConfirmer.finaliseSettled] before either had committed,
     * both read a payout that was not yet CONFIRMED, and both enqueued the on-chain job. The second
     * insert hit the `onchain_jobs_correlation_key_key` unique constraint and the webhook answered
     * 502 with a technical alert, on a settlement that had in fact succeeded.
     *
     * Every webhook-driven transition takes this lock, not settlement alone: each one guards itself
     * by reading [Payout.status] first, and an unlocked read makes every one of those guards a
     * race. The costly variant is not the duplicate job but a stale reader stamping `FAILED` or
     * `PDNG` over a payout already CONFIRMED, whose on-chain attestation is public and final.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payout p WHERE p.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): Payout?

    // ── Accounting page (accounting-export sprint, EXP-3) ──────────────────

    /**
     * CONFIRMED payouts of [associationId]'s campaigns, as scalar rows, in one query: campaign and payee names, the
     * proof's metadata (left join on `payout_proofs`, never its file) and whether a baseline export already contained
     * the payout (`EXISTS` on `accounting_export_items`). Unordered:
     * [org.commonlink.service.accounting.AccountingOperationService] sorts the whole set.
     *
     * @param campaignId Restricts to one campaign; null for every campaign of the association.
     * @param fromInclusive Lower bound on `confirmedAt` (inclusive); null for no bound.
     * @param toExclusive Upper bound on `confirmedAt` (exclusive); null for no bound.
     *
     * Optional filters use `COALESCE(:param, column)`, see [DonationRepository.findAccountingRows].
     */
    @Query("""
        SELECT new org.commonlink.repository.PayoutOperationRow(
                   p.id, p.confirmedAt, p.amount, p.typeCode, p.publicRef, p.label, py.name, c.id, c.name,
                   pp.id, pp.proofDate, pp.reference, pp.fileName,
                   CASE WHEN EXISTS (
                            SELECT 1 FROM AccountingExportItem i, AccountingExport e
                            WHERE e.id = i.id.exportId
                              AND e.associationId = :associationId
                              AND e.baseline = true
                              AND i.id.operationKind = org.commonlink.entity.AccountingOperationKind.PAYOUT
                              AND i.id.operationId = p.id
                        ) THEN true ELSE false END)
        FROM Payout p
        JOIN p.campaign c
        JOIN p.payee py
        LEFT JOIN PayoutProof pp ON pp.payoutId = p.id
        WHERE c.association.id = :associationId
          AND p.status = org.commonlink.entity.PayoutStatus.CONFIRMED
          AND p.confirmedAt IS NOT NULL
          AND c.id = COALESCE(:campaignId, c.id)
          AND p.confirmedAt >= COALESCE(:fromInclusive, p.confirmedAt)
          AND p.confirmedAt < COALESCE(:toExclusive, p.confirmedAt + 1 second)
    """)
    fun findAccountingRows(
        @Param("associationId") associationId: UUID,
        @Param("campaignId") campaignId: UUID?,
        @Param("fromInclusive") fromInclusive: Instant?,
        @Param("toExclusive") toExclusive: Instant?,
    ): List<PayoutOperationRow>

    /**
     * Counters of [associationId]'s CONFIRMED payouts (every campaign, every date): how many, how many no baseline
     * export contained yet, and the oldest confirmation instant. One aggregate query.
     */
    @Query("""
        SELECT new org.commonlink.repository.AccountingOperationStats(
                   COUNT(p),
                   SUM(CASE WHEN EXISTS (
                            SELECT 1 FROM AccountingExportItem i, AccountingExport e
                            WHERE e.id = i.id.exportId
                              AND e.associationId = :associationId
                              AND e.baseline = true
                              AND i.id.operationKind = org.commonlink.entity.AccountingOperationKind.PAYOUT
                              AND i.id.operationId = p.id
                        ) THEN 0 ELSE 1 END),
                   MIN(p.confirmedAt))
        FROM Payout p
        JOIN p.campaign c
        WHERE c.association.id = :associationId
          AND p.status = org.commonlink.entity.PayoutStatus.CONFIRMED
          AND p.confirmedAt IS NOT NULL
    """)
    fun accountingStats(@Param("associationId") associationId: UUID): AccountingOperationStats

    /**
     * Oldest confirmation instant of [associationId]'s CONFIRMED payouts, per campaign (campaigns without any are
     * absent). Same rows as [accountingStats]; one grouped query.
     */
    @Query("""
        SELECT new org.commonlink.repository.CampaignFirstOperation(c.id, MIN(p.confirmedAt))
        FROM Payout p
        JOIN p.campaign c
        WHERE c.association.id = :associationId
          AND p.status = org.commonlink.entity.PayoutStatus.CONFIRMED
          AND p.confirmedAt IS NOT NULL
        GROUP BY c.id
    """)
    fun accountingFirstOperationPerCampaign(@Param("associationId") associationId: UUID): List<CampaignFirstOperation>
}
