package org.commonlink.repository

import org.commonlink.entity.CampaignCause
import org.commonlink.entity.Donation
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** Projection for monthly fundraising aggregates returned by the dashboard query. */
interface MonthlyAmountRow {
    fun getYear(): Number
    fun getMonth(): Number
    fun getAmount(): BigDecimal
}

/** Sum of a campaign's confirmed HelloAsso donations in one [org.commonlink.entity.FundsState]. */
data class FundsStateAmount(val state: org.commonlink.entity.FundsState, val amount: BigDecimal)

/**
 * Donations. The donor's sorted « Mes dons » history is the [DonorDonationHistoryQuery] fragment (`ORDER BY` built from
 * a whitelist).
 */
interface DonationRepository : JpaRepository<Donation, UUID>, DonorDonationHistoryQuery {

    fun findByProviderRef(providerRef: String): Donation?

    /**
     * Association owning the campaign of [providerRef]'s donation, or null when no donation carries it.
     *
     * A scalar read: safe outside any transaction (scheduler threads, no open-in-view session), where navigating
     * `donation.campaign.association` on a loaded entity would hit an uninitialised proxy. Backed by
     * `donations_provider_ref_unique`.
     */
    @Query("SELECT d.campaign.association.id FROM Donation d WHERE d.providerRef = :providerRef")
    fun findAssociationIdByProviderRef(@Param("providerRef") providerRef: String): UUID?

    /** Sum of the campaign's confirmed donations, every provider; null when none (callers treat null as zero). */
    @Query("""
        SELECT SUM(d.amount)
        FROM Donation d
        WHERE d.campaign.id = :campaignId
          AND d.confirmedAt IS NOT NULL
    """)
    fun sumConfirmedAmountByCampaignId(@Param("campaignId") campaignId: UUID): BigDecimal?

    /**
     * Sums of the campaign's confirmed HelloAsso donations per cash-out tracking state (one element per state
     * present). Donations without a tracking row (Mollie, or HelloAsso confirmed before the tracking) are absent.
     */
    @Query("""
        SELECT new org.commonlink.repository.FundsStateAmount(f.fundsState, SUM(d.amount))
        FROM HelloAssoDonationFunds f
        JOIN f.donation d
        WHERE d.campaign.id = :campaignId
          AND d.confirmedAt IS NOT NULL
        GROUP BY f.fundsState
    """)
    fun sumConfirmedAmountsByCampaignIdGroupedByFundsState(@Param("campaignId") campaignId: UUID): List<FundsStateAmount>

    /**
     * Same as [findByProviderRef] with a row lock (`SELECT … FOR UPDATE`) held until the transaction ends — serializes
     * concurrent confirmations of one payment (notification, return page, reconciler), see
     * [org.commonlink.service.HelloAssoCheckoutService.refreshPayment].
     *
     * Native, like the other `FOR UPDATE` lookups, to emit a plain row lock. When the donation is already managed in
     * the current persistence context (open-in-view), Hibernate returns that instance without re-reading its state:
     * callers needing the locked state must refresh it.
     */
    @Query(value = "SELECT * FROM donations WHERE provider_ref = :providerRef FOR UPDATE", nativeQuery = true)
    fun findByProviderRefForUpdate(@Param("providerRef") providerRef: String): Donation?

    /**
     * Returns confirmed donations that have no matching RECORD_DONATION outbox job.
     *
     * Used by the receipt reconciler to recover from failures in the async event listener.
     * Each row's correlationKey pattern is `DONATION:<donationId>`.
     */
    @Query("""
        SELECT d FROM Donation d
        WHERE d.confirmedAt IS NOT NULL
          AND NOT EXISTS (
            SELECT j FROM OnchainJob j
            WHERE j.correlationKey = concat('DONATION:', str(d.id))
          )
    """)
    fun findConfirmedWithoutOnchainJob(): List<Donation>

    /**
     * Sum of confirmed donation amounts across all LIVE campaigns for the given association.
     * Returns null when there are no matching rows; callers should treat null as zero.
     */
    @Query("""
        SELECT COALESCE(SUM(d.amount), 0)
        FROM Donation d
        JOIN d.campaign c
        WHERE c.association.id = :associationId
          AND c.status = org.commonlink.entity.CampaignStatus.LIVE
          AND d.confirmedAt IS NOT NULL
    """)
    fun sumConfirmedAmountByAssociationId(@Param("associationId") associationId: UUID): BigDecimal?

    /**
     * Count of distinct donors with confirmed donations on LIVE campaigns for the given association.
     */
    @Query("""
        SELECT COUNT(DISTINCT d.donor.id)
        FROM Donation d
        JOIN d.campaign c
        WHERE c.association.id = :associationId
          AND c.status = org.commonlink.entity.CampaignStatus.LIVE
          AND d.confirmedAt IS NOT NULL
    """)
    fun countDistinctDonorsByAssociationId(@Param("associationId") associationId: UUID): Long

    /**
     * Monthly confirmed donation totals for the association since [since], ordered by year/month ascending.
     * Months with no donations are absent from the result; the service fills them with zero.
     *
     * Uses HQL `extract()` instead of native SQL to remain compatible with both PostgreSQL and H2
     * (the test slice runs on H2 which doesn't support PostgreSQL-specific `date_trunc`/`to_char`).
     */
    @Query("""
        SELECT extract(year  from d.confirmedAt) AS year,
               extract(month from d.confirmedAt) AS month,
               SUM(d.amount)                     AS amount
        FROM   Donation d
        JOIN   d.campaign c
        WHERE  c.association.id = :associationId
          AND  d.confirmedAt IS NOT NULL
          AND  d.confirmedAt >= :since
        GROUP BY extract(year from d.confirmedAt), extract(month from d.confirmedAt)
        ORDER BY extract(year from d.confirmedAt) ASC, extract(month from d.confirmedAt) ASC
    """)
    fun findMonthlyAmountsByAssociationId(
        @Param("associationId") associationId: UUID,
        @Param("since") since: Instant,
    ): List<MonthlyAmountRow>

    /**
     * Most recent confirmed donations for the given association, newest first.
     * Donor is eagerly fetched to avoid N+1 when building the activity label.
     * Use [pageable] to cap the result set (e.g. `PageRequest.of(0, 10)`).
     */
    @Query("""
        SELECT d FROM Donation d
        JOIN FETCH d.donor
        JOIN d.campaign c
        WHERE c.association.id = :associationId
          AND d.confirmedAt IS NOT NULL
        ORDER BY d.confirmedAt DESC
    """)
    fun findRecentByAssociationId(
        @Param("associationId") associationId: UUID,
        pageable: Pageable,
    ): List<Donation>

    /**
     * Sum of the amounts of a campaign's donations whose funds have reached the association's bank
     * account ([org.commonlink.entity.Donation.fundsAvailableAt] set) — the single donation base of
     * every payout balance ([org.commonlink.service.PayoutService], [org.commonlink.service.PayoutConfirmer]).
     * Confirmed HelloAsso donations still held by HelloAsso are excluded, and so are HelloAsso donations withdrawn
     * (refunded or contested) after becoming available: their tracking row is
     * [org.commonlink.entity.FundsState.WITHDRAWN] while `fundsAvailableAt` stays set. The FIFO allocation
     * ([findByCampaignIdAndFundsAvailableAtIsNotNullOrderByFundsAvailableAtAscConfirmedAtAscIdAsc]) keeps them, on
     * purpose: payouts they already funded stay explained (known gap, no refund model in the domain).
     * Returns null when no donation is available; callers should treat null as zero.
     */
    @Query("""
        SELECT COALESCE(SUM(d.amount), 0)
        FROM Donation d
        WHERE d.campaign.id = :campaignId
          AND d.fundsAvailableAt IS NOT NULL
          AND NOT EXISTS (
              SELECT 1 FROM HelloAssoDonationFunds f
              WHERE f.donationId = d.id AND f.fundsState = org.commonlink.entity.FundsState.WITHDRAWN
          )
    """)
    fun sumAvailableAmountByCampaignId(@Param("campaignId") campaignId: UUID): BigDecimal?

    /**
     * Sum of amounts held by payment sessions still in flight on a campaign: donations created after
     * [since] whose payment has not been confirmed.
     *
     * Backs the collection-cap reservation (see
     * [org.commonlink.service.PublicWidgetService.createDonation]): without it, two donors checking
     * out at the same time would each see the full remaining capacity and collectively overshoot.
     * There is no reservation column — a pending row *is* the reservation, and [Donation.createdAt]
     * gives it its lifetime.
     *
     * Rows older than [since] are ignored: an abandoned checkout must not hold capacity for ever.
     * Returns null when no matching rows exist; callers should treat null as zero.
     */
    /**
     * Number of payment sessions still in flight on a campaign — the row count matching
     * [sumPendingAmountByCampaignIdSince].
     *
     * Backs the pending-session ceiling in [org.commonlink.service.DonationCapService]: the amount
     * alone cannot tell a busy campaign from a campaign whose capacity is being held hostage by an
     * unauthenticated caller (security audit 2026-08-20, M6).
     */
    @Query("""
        SELECT COUNT(d)
        FROM Donation d
        WHERE d.campaign.id = :campaignId
          AND d.confirmedAt IS NULL
          AND d.createdAt >= :since
    """)
    fun countPendingByCampaignIdSince(
        @Param("campaignId") campaignId: UUID,
        @Param("since") since: Instant,
    ): Long

    /**
     * Unconfirmed donations of an association created since [since] whose `providerRef` starts with [prefix] — the
     * payments still in flight at one provider, shown in the curator's provider-change preview.
     */
    @Query("""
        SELECT COUNT(d)
        FROM Donation d
        WHERE d.campaign.association.id = :associationId
          AND d.confirmedAt IS NULL
          AND d.createdAt >= :since
          AND d.providerRef LIKE CONCAT(:prefix, '%')
    """)
    fun countPendingByAssociationIdAndProviderRefPrefixSince(
        @Param("associationId") associationId: UUID,
        @Param("prefix") prefix: String,
        @Param("since") since: Instant,
    ): Long

    @Query("""
        SELECT COALESCE(SUM(d.amount), 0)
        FROM Donation d
        WHERE d.campaign.id = :campaignId
          AND d.confirmedAt IS NULL
          AND d.createdAt >= :since
    """)
    fun sumPendingAmountByCampaignIdSince(
        @Param("campaignId") campaignId: UUID,
        @Param("since") since: Instant,
    ): BigDecimal?

    /**
     * Returns confirmed donation amounts grouped by [Donation.typeCode] for budget variance reporting.
     * Each element is [typeCode, sum].
     */
    @Query("""
        SELECT d.typeCode, COALESCE(SUM(d.amount), 0)
        FROM Donation d
        WHERE d.campaign.id = :campaignId
          AND d.confirmedAt IS NOT NULL
        GROUP BY d.typeCode
    """)
    fun sumConfirmedAmountsByCampaignIdGroupedByTypeCode(
        @Param("campaignId") campaignId: UUID,
    ): List<Array<Any>>

    // ── Per-campaign donor aggregates (Step 6) ─────────────────────────────

    /**
     * Aggregate view returned by per-campaign donor queries.
     * [getDisplayName] may be null if the donor has not set a display name.
     * [getAnonymous] must be checked by the service before exposing [getDisplayName].
     */
    interface DonorAggregateRow {
        fun getDonorId(): UUID
        fun getDisplayName(): String?
        fun getAnonymous(): Boolean
        fun getTotalAmount(): BigDecimal
        fun getTxCount(): Long
        fun getLastDonationAt(): Instant?
    }

    /**
     * Donor aggregates (sum / count / last date) for all confirmed donations on [campaignId].
     * Grouped and sorted by DB — no in-memory sort.
     *
     * Sortable aliases: `totalAmount`, `txCount`, `lastDonationAt`, `sortName`.
     * `sortName` is the lower-cased name as the association sees it: anonymous donors sort as
     * "anonyme", never by their hidden display name (sorting on it would leak its position).
     */
    @Query(
        value = """
            SELECT d.donor.id         AS donorId,
                   d.donor.displayName AS displayName,
                   d.donor.anonymous   AS anonymous,
                   SUM(d.amount)       AS totalAmount,
                   COUNT(d)            AS txCount,
                   MAX(d.confirmedAt)  AS lastDonationAt,
                   CASE WHEN d.donor.anonymous = true OR d.donor.displayName IS NULL
                        THEN 'anonyme' ELSE LOWER(d.donor.displayName) END AS sortName
            FROM Donation d
            WHERE d.campaign.id = :campaignId
              AND d.confirmedAt IS NOT NULL
            GROUP BY d.donor.id, d.donor.displayName, d.donor.anonymous
        """,
        countQuery = """
            SELECT COUNT(DISTINCT d.donor.id)
            FROM Donation d
            WHERE d.campaign.id = :campaignId
              AND d.confirmedAt IS NOT NULL
        """,
    )
    fun findDonorAggregatesByCampaignId(
        @Param("campaignId") campaignId: UUID,
        pageable: Pageable,
    ): Page<DonorAggregateRow>

    /**
     * Like [findDonorAggregatesByCampaignId] but restricted to non-anonymous donors whose
     * display name contains [name] (case-insensitive).
     * Anonymous donors are excluded from search results regardless of their stored display name.
     */
    @Query(
        value = """
            SELECT d.donor.id         AS donorId,
                   d.donor.displayName AS displayName,
                   d.donor.anonymous   AS anonymous,
                   SUM(d.amount)       AS totalAmount,
                   COUNT(d)            AS txCount,
                   MAX(d.confirmedAt)  AS lastDonationAt,
                   CASE WHEN d.donor.anonymous = true OR d.donor.displayName IS NULL
                        THEN 'anonyme' ELSE LOWER(d.donor.displayName) END AS sortName
            FROM Donation d
            WHERE d.campaign.id = :campaignId
              AND d.confirmedAt IS NOT NULL
              AND d.donor.anonymous = false
              AND LOWER(d.donor.displayName) LIKE LOWER(CONCAT('%', :name, '%'))
            GROUP BY d.donor.id, d.donor.displayName, d.donor.anonymous
        """,
        countQuery = """
            SELECT COUNT(DISTINCT d.donor.id)
            FROM Donation d
            WHERE d.campaign.id = :campaignId
              AND d.confirmedAt IS NOT NULL
              AND d.donor.anonymous = false
              AND LOWER(d.donor.displayName) LIKE LOWER(CONCAT('%', :name, '%'))
        """,
    )
    fun findDonorAggregatesByCampaignIdAndSearch(
        @Param("campaignId") campaignId: UUID,
        @Param("name") name: String,
        pageable: Pageable,
    ): Page<DonorAggregateRow>

    /** Campaign-wide totals of the Donors tab: sum of the confirmed amounts and number of distinct donors. */
    interface CampaignDonorTotalsRow {
        /** Sum of the confirmed amounts, null when the campaign has no confirmed donation. */
        fun getTotalAmount(): BigDecimal?

        /** Number of distinct donors with at least one confirmed donation on the campaign (0 when none). */
        fun getDonorCount(): Long
    }

    /**
     * Sum of the confirmed donations of [campaignId] and number of distinct donors behind them, in one aggregate
     * (same rows as [findDonorAggregatesByCampaignId], whatever the page or the search). Anonymous donors are counted:
     * a total reveals no name.
     */
    @Query(
        """
        SELECT SUM(d.amount)              AS totalAmount,
               COUNT(DISTINCT d.donor.id) AS donorCount
        FROM Donation d
        WHERE d.campaign.id = :campaignId
          AND d.confirmedAt IS NOT NULL
        """,
    )
    fun findDonorTotalsByCampaignId(@Param("campaignId") campaignId: UUID): CampaignDonorTotalsRow

    /**
     * Confirmed donations for a specific donor on a campaign, newest first.
     * Use [pageable] to control page size and offset.
     */
    @Query("""
        SELECT d FROM Donation d
        WHERE d.donor.id = :donorId
          AND d.campaign.id = :campaignId
        ORDER BY d.confirmedAt DESC
    """)
    fun findByDonorIdAndCampaignId(
        @Param("donorId") donorId: UUID,
        @Param("campaignId") campaignId: UUID,
        pageable: Pageable,
    ): Page<Donation>

    // ── Donor dashboard (Sprint 1) ────────────────────────────────────────

    /** Projection for the association selector of the donation history filter. */
    interface AssociationOptionRow {
        fun getId(): UUID
        fun getName(): String
    }

    /** Per-association aggregates shown on the donor's "My associations" page. */
    interface DonorAssociationRow {
        fun getAssociationId(): UUID
        fun getName(): String
        fun getTotalAmount(): BigDecimal
        fun getCampaignCount(): Long
        fun getLastDonationAt(): Instant?
    }

    /** One confirmed donation reduced to the campaign category of the association it funded. */
    interface AssociationCategoryRow {
        fun getAssociationId(): UUID
        fun getCategory(): CampaignCause?
    }

    /** One campaign the donor has funded with at least one confirmed donation -- feeds the impact gallery. */
    interface DonorCampaignRow {
        fun getCampaignId(): UUID
        fun getCampaignName(): String
        fun getCampaignEmoji(): String
        fun getCategory(): CampaignCause?
        fun getImpactGoals(): String?
        fun getAssociationId(): UUID
        fun getAssociationName(): String
    }

    /** A receipted donation reduced to what the estimated tax reduction needs: who, how much, when. */
    interface ReceiptedDonationRow {
        fun getAssociationId(): UUID
        fun getAmount(): BigDecimal
        fun getConfirmedAt(): Instant
    }

    /**
     * A receipted donation of one calendar year, with the fields a fiscal recap PDF must show —
     * association name and the receipt number the donor can cross-check against the per-donation
     * PDF already downloadable via [org.commonlink.service.DonorDashboardService.getReceipt].
     */
    interface ReceiptedDonationDetailRow {
        fun getAssociationId(): UUID
        fun getAssociationName(): String
        fun getAmount(): BigDecimal
        fun getConfirmedAt(): Instant
        fun getReceiptNumber(): String
    }

    /**
     * Total amount confirmed by a donor, all campaigns and associations combined.
     * Returns null when the donor has no confirmed donation; callers treat null as zero.
     */
    @Query("""
        SELECT COALESCE(SUM(d.amount), 0)
        FROM Donation d
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
    """)
    fun sumConfirmedAmountByDonorId(@Param("donorId") donorId: UUID): BigDecimal?

    /** Number of confirmed donations made by a donor. */
    @Query("""
        SELECT COUNT(d)
        FROM Donation d
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
    """)
    fun countConfirmedByDonorId(@Param("donorId") donorId: UUID): Long

    /** Number of distinct associations a donor has funded with at least one confirmed donation. */
    @Query("""
        SELECT COUNT(DISTINCT c.association.id)
        FROM Donation d
        JOIN d.campaign c
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
    """)
    fun countDistinctAssociationsByDonorId(@Param("donorId") donorId: UUID): Long

    /**
     * Confirmation instants of the donor's confirmed donations, in no particular order. Feeds the year selector of
     * the history filter: [org.commonlink.service.DonorDashboardService.getFilters] turns them into Europe/Paris
     * years in memory.
     *
     * Deliberately not `SELECT DISTINCT extract(year from ...)`: that groups by the database session's timezone,
     * which disagrees with the Paris-zone year of the filter and of the receipts on donations made within an hour of
     * a new year (same reasoning as [findReceiptedDetailRowsByDonorId]). Bounded per-donor volume.
     */
    @Query("""
        SELECT d.confirmedAt
        FROM Donation d
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
    """)
    fun findConfirmedInstantsByDonorId(@Param("donorId") donorId: UUID): List<Instant>

    /** Associations the donor has funded, alphabetically — feeds the association selector. */
    @Query("""
        SELECT DISTINCT a.id AS id, a.name AS name
        FROM Donation d
        JOIN d.campaign c
        JOIN c.association a
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
        ORDER BY a.name ASC
    """)
    fun findDistinctAssociationsByDonorId(@Param("donorId") donorId: UUID): List<AssociationOptionRow>

    /**
     * One row per association funded by the donor: cumulated amount, number of distinct campaigns
     * supported, and date of the last confirmed donation.
     *
     * The category is **not** part of this projection: it is carried by [org.commonlink.entity.Campaign],
     * not by the association, so there is no such thing as a single association-level category.
     * See [findAssociationCategoriesByDonorId].
     */
    @Query("""
        SELECT a.id               AS associationId,
               a.name             AS name,
               SUM(d.amount)      AS totalAmount,
               COUNT(DISTINCT c.id) AS campaignCount,
               MAX(d.confirmedAt) AS lastDonationAt
        FROM Donation d
        JOIN d.campaign c
        JOIN c.association a
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
        GROUP BY a.id, a.name
        ORDER BY SUM(d.amount) DESC
    """)
    fun findAssociationAggregatesByDonorId(@Param("donorId") donorId: UUID): List<DonorAssociationRow>

    /**
     * Association id and campaign category for each confirmed donation of the donor, **oldest first**.
     *
     * The ordering is the contract: the caller keeps the last row seen per association, which is the
     * category of the most recently funded campaign. Showing the category of the campaign the donor
     * actually supported last is the only association-level category that means anything, since the
     * attribute belongs to the campaign.
     */
    @Query("""
        SELECT c.association.id AS associationId,
               c.category       AS category
        FROM Donation d
        JOIN d.campaign c
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
        ORDER BY d.confirmedAt ASC
    """)
    fun findAssociationCategoriesByDonorId(@Param("donorId") donorId: UUID): List<AssociationCategoryRow>

    /**
     * Confirmed donations of the donor that have a generated [org.commonlink.entity.DonationReceipt],
     * reduced to beneficiary, amount and date.
     *
     * Only these donations contribute to the estimated tax reduction: the Cerfa receipt *is* the
     * instrument of the reduction, and no receipt is issued without an active fiscal mandate.
     * Counting a receiptless donation would show a non-zero reduction next to a row the donor can
     * see carries no receipt.
     */
    @Query("""
        SELECT c.association.id AS associationId,
               d.amount         AS amount,
               d.confirmedAt    AS confirmedAt
        FROM Donation d
        JOIN d.campaign c
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
          AND EXISTS (SELECT r.id FROM DonationReceipt r WHERE r.donation = d)
    """)
    fun findReceiptedRowsByDonorId(@Param("donorId") donorId: UUID): List<ReceiptedDonationRow>

    /**
     * Receipted donations of a donor, with the fields the annual fiscal recap PDF needs. Same
     * "has a receipt" gate as [findReceiptedRowsByDonorId].
     *
     * Deliberately not filtered by year in SQL: `extract(year from ...)` would group by the
     * database session's timezone, while [org.commonlink.service.DonorReceiptsService] groups by
     * the Paris-zone year (same rule as [org.commonlink.service.DonorDashboardService]'s estimate)
     * — the two would silently disagree on donations made within an hour of a new year. The
     * caller filters to one Paris-zone year in memory instead, same bounded per-donor volume as
     * [findReceiptedRowsByDonorId].
     */
    @Query("""
        SELECT c.association.id   AS associationId,
               c.association.name AS associationName,
               d.amount           AS amount,
               d.confirmedAt      AS confirmedAt,
               r.receiptNumber    AS receiptNumber
        FROM Donation d
        JOIN d.campaign c
        JOIN DonationReceipt r ON r.donation = d
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
        ORDER BY d.confirmedAt ASC
    """)
    fun findReceiptedDetailRowsByDonorId(@Param("donorId") donorId: UUID): List<ReceiptedDonationDetailRow>

    /**
     * One row per campaign the donor has funded with at least one confirmed donation -- feeds the
     * "Impact de mes dons" gallery. Distinct from [findAssociationCategoriesByDonorId] (grouped by
     * association): the gallery is per-campaign, since impact goals and the story both belong to
     * the campaign, not the association.
     */
    @Query("""
        SELECT DISTINCT c.id AS campaignId, c.name AS campaignName, c.emoji AS campaignEmoji,
               c.category AS category, c.impactGoals AS impactGoals,
               a.id AS associationId, a.name AS associationName
        FROM Donation d
        JOIN d.campaign c
        JOIN c.association a
        WHERE d.donor.id = :donorId
          AND d.confirmedAt IS NOT NULL
        ORDER BY c.name ASC
    """)
    fun findDistinctCampaignsByDonorId(@Param("donorId") donorId: UUID): List<DonorCampaignRow>

    // ── Donor read scope (Sprint 1 — donor dashboard) ─────────────────────

    /**
     * True when [donorId] has at least one **confirmed** donation on [campaignId].
     *
     * Backs [org.commonlink.security.DonorReadScope.assertHasDonatedTo]: a donor may only read a
     * campaign they have actually funded. A pending payment grants nothing — the row exists but the
     * money never arrived.
     */
    @Query("""
        SELECT COUNT(d) > 0
        FROM Donation d
        WHERE d.donor.id    = :donorId
          AND d.campaign.id = :campaignId
          AND d.confirmedAt IS NOT NULL
    """)
    fun existsConfirmedByDonorIdAndCampaignId(
        @Param("donorId") donorId: UUID,
        @Param("campaignId") campaignId: UUID,
    ): Boolean

    /**
     * Looks up a donation by the opaque [Donation.publicRef] handed to the donor on the Mollie redirect
     * URL. Fetches campaign, its association and the donor in the same query: the confirmed status
     * response reads all three.
     */
    @EntityGraph(attributePaths = ["campaign", "campaign.association", "donor"])
    fun findByPublicRef(publicRef: UUID): Donation?

    /**
     * Donations still unconfirmed [threshold] after creation whose `providerRef` starts with [prefix] — candidates
     * for a provider's reconciler (e.g. [org.commonlink.service.MolliePaymentReconciler] with `mollie:`): either the
     * provider's notification was never delivered, or it was delivered and failed processing.
     *
     * Filters by **prefix only**, never by the association's current payment provider: a payment started before a
     * provider change must still be settled by the provider that took it. `providerRef` is always set by this point
     * ([org.commonlink.service.DonationService.initiatePendingDonation] only runs after the payment itself was
     * created), so no null-check is needed here.
     *
     * @param prefix provider reference prefix, colon included ([org.commonlink.payment.PaymentProviderId.refPrefix]).
     * @param threshold only donations created strictly before this instant.
     * @param createdAfter only donations created strictly after this instant — a reconciler that gives up on old
     *   checkouts (HelloAsso's abandon delay) excludes them here; [Instant.EPOCH] for no lower bound (Mollie).
     */
    @Query("""
        SELECT d FROM Donation d
        WHERE d.confirmedAt IS NULL
          AND d.createdAt < :threshold
          AND d.createdAt > :createdAfter
          AND d.providerRef LIKE CONCAT(:prefix, '%')
    """)
    fun findStalePendingByProviderRefPrefix(
        @Param("prefix") prefix: String,
        @Param("threshold") threshold: Instant,
        @Param("createdAfter") createdAfter: Instant,
    ): List<Donation>

    // ── Donor dashboard (Sprint 2 — allocation & campaign report) ─────────

    /**
     * All available donations of a campaign ([org.commonlink.entity.Donation.fundsAvailableAt] set),
     * earliest available first — FIFO input for [org.commonlink.service.DonationAllocationService], all
     * donors combined. Ties on `fundsAvailableAt` are broken by `confirmedAt`, then by id, so the
     * allocation is identical on every read.
     */
    fun findByCampaignIdAndFundsAvailableAtIsNotNullOrderByFundsAvailableAtAscConfirmedAtAscIdAsc(
        campaignId: UUID,
    ): List<Donation>

    /**
     * This donor's total confirmed amount on one campaign — for the campaign report's "votre
     * contribution". Returns null when the donor has no confirmed donation on that campaign;
     * callers treat null as zero.
     */
    @Query("""
        SELECT COALESCE(SUM(d.amount), 0)
        FROM Donation d
        WHERE d.donor.id    = :donorId
          AND d.campaign.id = :campaignId
          AND d.confirmedAt IS NOT NULL
    """)
    fun sumConfirmedAmountByDonorIdAndCampaignId(
        @Param("donorId") donorId: UUID,
        @Param("campaignId") campaignId: UUID,
    ): BigDecimal?

    // ── Accounting page (accounting-export sprint, EXP-3) ──────────────────

    /**
     * Accounting donations of [associationId]'s campaigns — confirmed **and arrived on the association's account**
     * (`fundsAvailableAt` set: at confirmation for a non-HelloAsso donation, once HelloAsso's payout is considered
     * arrived otherwise) — as scalar rows, in one query: campaign name, donor name and anonymity, receipt number (left
     * join on the receipt, never its PDF), payment instant and whether a baseline export already contained the donation
     * (`EXISTS` on `accounting_export_items`, backed by its `(operation_kind, operation_id)` index). A HelloAsso
     * donation not arrived yet is incomplete (no payment date) and is left out until it arrives. Unordered:
     * [org.commonlink.service.accounting.AccountingOperationService] sorts the whole set.
     *
     * Payment instant: HelloAsso's payout date, else the first observation of the payout (`cashedOutSeenAt`), else the
     * arrival instant (`fundsAvailableAt`: a curator release before any payout was seen, or a non-HelloAsso donation,
     * whose arrival is its confirmation). Left join on the tracking row, which only HelloAsso donations have.
     *
     * @param campaignId Restricts to one campaign; null for every campaign of the association.
     * @param fromInclusive Lower bound on `confirmedAt` (inclusive); null for no bound.
     * @param toExclusive Upper bound on `confirmedAt` (exclusive); null for no bound.
     *
     * Optional filters are written `column = COALESCE(:param, column)` rather than `:param IS NULL OR …`: PostgreSQL
     * cannot infer the type of a null parameter that only appears in `IS NULL` (« could not determine data type of
     * parameter »), whereas `COALESCE` takes it from the column.
     */
    @Query("""
        SELECT new org.commonlink.repository.DonationOperationRow(
                   d.id, d.confirmedAt, d.amount, d.typeCode, d.publicRef, c.id, c.name,
                   dp.displayName, dp.anonymous, r.receiptNumber,
                   COALESCE(f.cashOutDate, f.cashedOutSeenAt, d.fundsAvailableAt),
                   CASE WHEN EXISTS (
                            SELECT 1 FROM AccountingExportItem i, AccountingExport e
                            WHERE e.id = i.id.exportId
                              AND e.associationId = :associationId
                              AND e.baseline = true
                              AND i.id.operationKind = org.commonlink.entity.AccountingOperationKind.DONATION
                              AND i.id.operationId = d.id
                        ) THEN true ELSE false END)
        FROM Donation d
        JOIN d.campaign c
        JOIN d.donor dp
        LEFT JOIN DonationReceipt r ON r.donation = d
        LEFT JOIN HelloAssoDonationFunds f ON f.donation = d
        WHERE c.association.id = :associationId
          AND d.confirmedAt IS NOT NULL
          AND d.fundsAvailableAt IS NOT NULL
          AND c.id = COALESCE(:campaignId, c.id)
          AND d.confirmedAt >= COALESCE(:fromInclusive, d.confirmedAt)
          AND d.confirmedAt < COALESCE(:toExclusive, d.confirmedAt + 1 second)
    """)
    fun findAccountingRows(
        @Param("associationId") associationId: UUID,
        @Param("campaignId") campaignId: UUID?,
        @Param("fromInclusive") fromInclusive: Instant?,
        @Param("toExclusive") toExclusive: Instant?,
    ): List<DonationOperationRow>

    /**
     * Counters of [associationId]'s accounting donations (confirmed and arrived, same rows as [findAccountingRows];
     * every campaign, every date): how many, how many no baseline export contained yet, and the oldest confirmation
     * instant. One aggregate query.
     */
    @Query("""
        SELECT new org.commonlink.repository.AccountingOperationStats(
                   COUNT(d),
                   SUM(CASE WHEN EXISTS (
                            SELECT 1 FROM AccountingExportItem i, AccountingExport e
                            WHERE e.id = i.id.exportId
                              AND e.associationId = :associationId
                              AND e.baseline = true
                              AND i.id.operationKind = org.commonlink.entity.AccountingOperationKind.DONATION
                              AND i.id.operationId = d.id
                        ) THEN 0 ELSE 1 END),
                   MIN(d.confirmedAt))
        FROM Donation d
        JOIN d.campaign c
        WHERE c.association.id = :associationId
          AND d.confirmedAt IS NOT NULL
          AND d.fundsAvailableAt IS NOT NULL
    """)
    fun accountingStats(@Param("associationId") associationId: UUID): AccountingOperationStats

    /**
     * Oldest confirmation instant of [associationId]'s accounting donations (confirmed and arrived), per campaign
     * (campaigns without any are absent). Same rows as [accountingStats]; one grouped query.
     */
    @Query("""
        SELECT new org.commonlink.repository.CampaignFirstOperation(c.id, MIN(d.confirmedAt))
        FROM Donation d
        JOIN d.campaign c
        WHERE c.association.id = :associationId
          AND d.confirmedAt IS NOT NULL
          AND d.fundsAvailableAt IS NOT NULL
        GROUP BY c.id
    """)
    fun accountingFirstOperationPerCampaign(@Param("associationId") associationId: UUID): List<CampaignFirstOperation>
}
