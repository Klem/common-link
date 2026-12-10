package org.commonlink.service.accounting

import org.commonlink.entity.AccountingOperationKind
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UnprocessableEntityException
import org.commonlink.util.PageParams
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AccountingExportRepository
import org.commonlink.repository.AccountingExportSummary
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DonationRepository
import org.commonlink.repository.PayoutProofSummary
import org.commonlink.repository.PayoutRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Filters of the operations table (`GET /api/association/accounting/entries`).
 *
 * @property campaignId One campaign of the association, or null for every campaign.
 * @property from First day (inclusive, Europe/Paris), or null for no lower bound.
 * @property to Last day (inclusive, Europe/Paris), or null for no upper bound.
 * @property direction Direction filter (`type` query parameter); does not affect [AccountingEntries.counts].
 * @property query Search text (case- and accent-insensitive); blank → no search. Does not affect the counts.
 * @property sort Sort column.
 * @property descending Sort direction (`direction` query parameter); null → the column's first direction
 *   ([AccountingSortKey.descendingFirst]).
 * @property offset Number of sorted operations to skip (≥ 0).
 * @property limit Number of operations to return (1..[AccountingOperationService.MAX_LIMIT]).
 */
data class AccountingEntriesQuery(
    val campaignId: UUID? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val direction: AccountingDirectionFilter = AccountingDirectionFilter.ALL,
    val query: String? = null,
    val sort: AccountingSortKey = AccountingSortKey.DATE,
    val descending: Boolean? = null,
    val offset: Int = 0,
    val limit: Int = AccountingOperationService.DEFAULT_LIMIT,
)

/**
 * One page of the operations table.
 *
 * @property items The requested slice of the sorted, filtered operations.
 * @property total Number of operations matching every filter (before slicing).
 * @property countAll Operations of the campaign + period, before the direction filter and the search (« Tout »).
 * @property countIn Receipts among [countAll] (« Recettes »).
 * @property countOut Expenses among [countAll] (« Dépenses »).
 */
data class AccountingEntries(
    val items: List<AccountingOperation>,
    val total: Int,
    val countAll: Int,
    val countIn: Int,
    val countOut: Int,
)

/**
 * Header of the accounting page.
 *
 * @property newIn Receipts no baseline export contained yet (every campaign, every date).
 * @property newOut Expenses no baseline export contained yet.
 * @property lastBaselineExport Latest baseline export (« dernier export »), or null.
 * @property hasExports Whether the association ever exported (false → first-export state).
 * @property totalCount Every confirmed operation of the association (0 → empty state).
 * @property firstOperationDate Europe/Paris day of the oldest operation, or null when there is none.
 * @property firstOperationDateByCampaign Europe/Paris day of the oldest operation of each campaign that has one (a
 *   campaign without operation is absent): bound of the card's ‹ navigation once a campaign is selected.
 * @property basicomptaRowsPerFile Operations per BasiCompta file ([BasiComptaFormat.OPERATIONS_PER_FILE]).
 */
data class AccountingSummary(
    val newIn: Long,
    val newOut: Long,
    val lastBaselineExport: AccountingExportSummary?,
    val hasExports: Boolean,
    val totalCount: Long,
    val firstOperationDate: LocalDate?,
    val firstOperationDateByCampaign: Map<UUID, LocalDate>,
    val basicomptaRowsPerFile: Int,
) {
    /** Operations no baseline export contained yet. */
    val newCount: Long get() = newIn + newOut
}

/**
 * One bar of the accounting chart.
 *
 * @property start First day of the bar (the day itself for a daily bar, the 1st of the month for a monthly one).
 * @property inAmount Sum of the receipts of the bar.
 * @property outAmount Sum of the expenses of the bar.
 */
data class AccountingChartBar(
    val start: LocalDate,
    val inAmount: BigDecimal,
    val outAmount: BigDecimal,
)

/**
 * Read side of the accounting page (« Comptabilité », accounting-export sprint EXP-3): the unified view of an
 * association's operations (confirmed donations arrived on the association's account and CONFIRMED payouts, §0.2), its
 * summary, table and chart. The export engine (EXP-5) selects its operations through [loadOperations] too, so the
 * screen and the files never disagree. A HelloAsso donation not paid out to the association yet is left out everywhere
 * (summary counters included) until it arrives: it has no payment date, and BasiCompta refuses an empty cell. Only
 * this page applies the rule; the campaign Donors tab and payment journal still list every confirmed donation.
 *
 * **Query strategy — two projections merged in memory.** Donations and payouts are read by two JPQL constructor
 * projections ([DonationRepository.findAccountingRows], [PayoutRepository.findAccountingRows]) restricted in SQL to
 * the association, the campaign and the period; the merged list is then searched, sorted **as a whole** and only
 * then sliced (sprint §0.8: sorting never applies to the displayed page only). This departs on purpose from the
 * « sort in the query » rule, because none of the sort or search keys exists in the database:
 * - the category is resolved by [AccountingCategoryResolver] (longest prefix against a hand-maintained table);
 *   sorting on it in SQL would duplicate that rule;
 * - the donor's name must be masked (« Anonyme ») before it is searched or sorted on, or the hidden name leaks;
 * - the search is accent-insensitive and the PostgreSQL `unaccent` extension is not available (creating it may need
 *   superuser rights on the hosting), see [AccountingSearch];
 * - the order is the mock-up's French natural collation, which portable SQL cannot express ([FrenchNaturalComparator]).
 *
 * A native `UNION` would have saved nothing (it would still return every row of the window to sort them in Kotlin)
 * and would not run on the H2 database of the test suite. Trade-off: memory is proportional to the operations of the
 * filtered window — a week, a month or a year of one association on the accounting page — as narrow scalar rows.
 *
 * **No N+1, no file loaded.** Campaign, donor, payee, receipt number, proof metadata and the « already exported »
 * flag come from joins and an `EXISTS` inside the two projections; the category table is read once per request
 * ([AccountingCategoryResolver.snapshot]). The receipt's PDF, the proof's file and the export files are never
 * selected.
 *
 * **Dates.** Every day boundary is Europe/Paris ([ZONE]): a `LocalDate` bound covers `[day 00:00 Paris, next day
 * 00:00 Paris)`, an operation's day is its confirmation instant in Paris (23:30 UTC on 31 March = 1 April).
 */
@Service
class AccountingOperationService(
    private val donationRepository: DonationRepository,
    private val payoutRepository: PayoutRepository,
    private val exportRepository: AccountingExportRepository,
    private val campaignRepository: CampaignRepository,
    private val associationProfileRepository: AssociationProfileRepository,
    private val categoryResolver: AccountingCategoryResolver,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Zone of every date of the accounting page and the export files (sprint §0.2, Q6). */
        val ZONE: ZoneId = ZoneId.of("Europe/Paris")

        /** Page size when the request gives none. */
        const val DEFAULT_LIMIT = 20

        /** Largest page of the operations table. */
        const val MAX_LIMIT = 100

        /** Longest accepted search text. */
        const val MAX_QUERY_LENGTH = 200

        /** Longest chart window, in days (inclusive): a leap year. */
        const val MAX_CHART_DAYS = 366L

        /** First instant of [day] in Europe/Paris (inclusive lower bound). */
        fun startOf(day: LocalDate): Instant = day.atStartOfDay(ZONE).toInstant()

        /** First instant after [day] in Europe/Paris (exclusive upper bound). */
        fun endOf(day: LocalDate): Instant = day.plusDays(1).atStartOfDay(ZONE).toInstant()

        /** Europe/Paris day of [instant]. */
        fun dayOf(instant: Instant): LocalDate = instant.atZone(ZONE).toLocalDate()
    }

    /**
     * Header of the accounting page for the association of [userId]: new operations (absent from every baseline
     * export), latest baseline export, whether any export exists, total count, oldest operation day (of the
     * association and of each campaign) and the BasiCompta file size. Seven small queries, no operation row loaded.
     *
     * @throws UserNotFoundException when [userId] has no association profile (404).
     */
    @Transactional(readOnly = true)
    fun summary(userId: UUID): AccountingSummary {
        val associationId = resolveAssociationId(userId)
        val donations = donationRepository.accountingStats(associationId)
        val payouts = payoutRepository.accountingStats(associationId)
        val first = listOfNotNull(donations.firstConfirmedAt, payouts.firstConfirmedAt).minOrNull()
        val summary = AccountingSummary(
            newIn = donations.notExported ?: 0,
            newOut = payouts.notExported ?: 0,
            lastBaselineExport = exportRepository.findBaselineSummaries(associationId, PageRequest.of(0, 1)).firstOrNull(),
            hasExports = exportRepository.existsByAssociationId(associationId),
            totalCount = donations.total + payouts.total,
            firstOperationDate = first?.let(::dayOf),
            firstOperationDateByCampaign = firstOperationDateByCampaign(associationId),
            basicomptaRowsPerFile = BasiComptaFormat.OPERATIONS_PER_FILE,
        )
        log.debug(
            "Accounting summary for association {}: total={}, new={} ({} in, {} out)",
            associationId, summary.totalCount, summary.newCount, summary.newIn, summary.newOut,
        )
        return summary
    }

    /**
     * Europe/Paris day of the oldest operation (donation or CONFIRMED payout) of each campaign of [associationId] that
     * has one: the earliest of the two per-campaign minimums.
     */
    private fun firstOperationDateByCampaign(associationId: UUID): Map<UUID, LocalDate> =
        (donationRepository.accountingFirstOperationPerCampaign(associationId) +
            payoutRepository.accountingFirstOperationPerCampaign(associationId))
            .groupBy({ it.campaignId }, { it.firstConfirmedAt })
            .mapValues { (_, instants) -> dayOf(instants.min()) }

    /**
     * One page of the operations table for the association of [userId]: operations of the campaign and period of
     * [query], counted per direction (« Tout / Recettes / Dépenses »), then filtered by direction and search, sorted
     * as a whole, then sliced by offset/limit.
     *
     * Sort (mock-up l.1003-1015): `date` by confirmation instant, `op` by « label + donor/payee » text, `type` by
     * category, `amount` by (positive) amount, all text in French natural order; ties → newest first, then kind and
     * id, so pages never overlap.
     *
     * @throws IllegalArgumentException (400) when offset < 0 or limit is outside 1..[MAX_LIMIT] (paging parameters,
     *   same rule as every sorted list endpoint: [PageParams]).
     * @throws UnprocessableEntityException (422) when from > to or the search text exceeds [MAX_QUERY_LENGTH]
     *   characters.
     * @throws NotFoundException (404) when the campaign does not belong to the association.
     */
    @Transactional(readOnly = true)
    fun entries(userId: UUID, query: AccountingEntriesQuery): AccountingEntries {
        PageParams.requireSlice(query.offset, query.limit, MAX_LIMIT)
        validateRange(query.from, query.to)
        if ((query.query?.length ?: 0) > MAX_QUERY_LENGTH) {
            throw UnprocessableEntityException("q must not exceed $MAX_QUERY_LENGTH characters")
        }
        val associationId = resolveAssociationId(userId)
        query.campaignId?.let { assertCampaignOwnership(it, associationId) }

        val base = loadOperations(associationId, query.campaignId, query.from, query.to)
        val needle = query.query?.trim()?.takeIf { it.isNotEmpty() }?.let(AccountingSearch::fold)
        val filtered = base.filter { query.direction.accepts(it) && (needle == null || AccountingSearch.matches(it, needle)) }
        val sorted = filtered.sortedWith(comparator(query.sort, query.descending ?: query.sort.descendingFirst))
        val page = sorted.drop(query.offset).take(query.limit)

        val countIn = base.count { it.direction == AccountingDirection.IN }
        log.debug(
            "Accounting entries for association {}: {} in window, {} matching, returning {} from offset {}",
            associationId, base.size, filtered.size, page.size, query.offset,
        )
        return AccountingEntries(page, filtered.size, base.size, countIn, base.size - countIn)
    }

    /**
     * Bars of the accounting chart for the association of [userId]: receipts and expenses summed per Europe/Paris
     * day ([AccountingChartScale.WEEK], [AccountingChartScale.MONTH]) or per calendar month
     * ([AccountingChartScale.YEAR]) over `[from, to]`. Every day or month of the window has a bar, zero when empty.
     * Monthly bars start on the 1st of the month; only operations inside `[from, to]` are summed.
     *
     * @throws UnprocessableEntityException (422) when from > to or the window exceeds [MAX_CHART_DAYS] days.
     * @throws NotFoundException (404) when the campaign does not belong to the association.
     */
    @Transactional(readOnly = true)
    fun chart(userId: UUID, campaignId: UUID?, scale: AccountingChartScale, from: LocalDate, to: LocalDate): List<AccountingChartBar> {
        validateRange(from, to)
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_CHART_DAYS) {
            throw UnprocessableEntityException("The chart window must not exceed $MAX_CHART_DAYS days")
        }
        val associationId = resolveAssociationId(userId)
        campaignId?.let { assertCampaignOwnership(it, associationId) }

        val operations = loadOperations(associationId, campaignId, from, to)
        val bars = buckets(operations, scale, from, to)
        log.debug("Accounting chart for association {}: {} operations in {} bars", associationId, operations.size, bars.size)
        return bars
    }

    /**
     * Every operation of [associationId] confirmed in `[from, to]` (Europe/Paris days, each bound optional), for one
     * campaign or all, resolved (donor name masked, account/category resolved, proof metadata, « new » flag) and
     * unordered. Two queries plus one read of the category table, whatever the number of operations.
     *
     * The caller has checked that [campaignId], if any, belongs to [associationId].
     */
    @Transactional(readOnly = true)
    fun loadOperations(associationId: UUID, campaignId: UUID?, from: LocalDate?, to: LocalDate?): List<AccountingOperation> {
        val fromInclusive = from?.let(::startOf)
        val toExclusive = to?.let(::endOf)
        val table = categoryResolver.snapshot()

        val donations = donationRepository.findAccountingRows(associationId, campaignId, fromInclusive, toExclusive).map { row ->
            val account = table.resolve(row.typeCode)
            AccountingOperation(
                kind = AccountingOperationKind.DONATION,
                id = row.id,
                publicRef = row.publicRef,
                confirmedAt = row.confirmedAt,
                date = dayOf(row.confirmedAt),
                paymentDate = dayOf(row.paidAt),
                label = AccountingOperation.DONATION_LABEL,
                who = AccountingOperation.donorName(row.donorDisplayName, row.donorAnonymous),
                receipt = row.receiptNumber,
                campaignId = row.campaignId,
                campaignName = row.campaignName,
                ledgerCode = account.ledgerCode,
                accountLabel = account.accountLabel,
                category = account.category,
                amount = row.amount,
                proof = null,
                isNew = !row.exported,
            )
        }
        val payouts = payoutRepository.findAccountingRows(associationId, campaignId, fromInclusive, toExclusive).map { row ->
            val account = table.resolve(row.typeCode)
            AccountingOperation(
                kind = AccountingOperationKind.PAYOUT,
                id = row.id,
                publicRef = row.publicRef,
                confirmedAt = row.confirmedAt,
                date = dayOf(row.confirmedAt),
                paymentDate = dayOf(row.confirmedAt),
                label = row.label,
                who = row.payeeName,
                receipt = null,
                campaignId = row.campaignId,
                campaignName = row.campaignName,
                ledgerCode = account.ledgerCode,
                accountLabel = account.accountLabel,
                category = account.category,
                amount = row.amount,
                proof = row.proofId?.let { PayoutProofSummary(row.id, row.proofDate, row.proofReference, row.proofFileName) },
                isNew = !row.exported,
            )
        }
        return donations + payouts
    }

    /**
     * Order of the operations table for [sort] in direction [descending]; ties → confirmation instant descending
     * (whatever [descending]), then kind and id for a total, stable order across pages.
     */
    private fun comparator(sort: AccountingSortKey, descending: Boolean): Comparator<AccountingOperation> {
        val text = FrenchNaturalComparator()
        val primary: Comparator<AccountingOperation> = when (sort) {
            AccountingSortKey.DATE -> compareBy { it.confirmedAt }
            AccountingSortKey.OP -> Comparator { a, b -> text.compare(a.operationText, b.operationText) }
            AccountingSortKey.TYPE -> Comparator { a, b -> text.compare(a.category, b.category) }
            AccountingSortKey.AMOUNT -> compareBy { it.amount.abs() }
        }
        return (if (descending) primary.reversed() else primary)
            .thenByDescending { it.confirmedAt }
            .thenBy { it.kind }
            .thenBy { it.id }
    }

    /** Zero-filled bars of [operations] over `[from, to]` for [scale]. */
    private fun buckets(
        operations: List<AccountingOperation>,
        scale: AccountingChartScale,
        from: LocalDate,
        to: LocalDate,
    ): List<AccountingChartBar> {
        val keyOf: (LocalDate) -> LocalDate = when (scale) {
            AccountingChartScale.WEEK, AccountingChartScale.MONTH -> { day -> day }
            AccountingChartScale.YEAR -> { day -> YearMonth.from(day).atDay(1) }
        }
        val starts = when (scale) {
            AccountingChartScale.WEEK, AccountingChartScale.MONTH ->
                generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()
            AccountingChartScale.YEAR ->
                generateSequence(YearMonth.from(from)) { it.plusMonths(1) }
                    .takeWhile { !it.isAfter(YearMonth.from(to)) }
                    .map { it.atDay(1) }
                    .toList()
        }
        val byStart = operations.groupBy { keyOf(it.date) }
        return starts.map { start ->
            val inBar = byStart[start].orEmpty()
            AccountingChartBar(
                start = start,
                inAmount = inBar.filter { it.direction == AccountingDirection.IN }.sumOf { it.amount },
                outAmount = inBar.filter { it.direction == AccountingDirection.OUT }.sumOf { it.amount },
            )
        }
    }

    /** 422 when both bounds are set and [from] is after [to]. */
    private fun validateRange(from: LocalDate?, to: LocalDate?) {
        if (from != null && to != null && from.isAfter(to)) throw UnprocessableEntityException("from must not be after to")
    }

    /** 404 unless [campaignId] belongs to [associationId] (another association's campaign is indistinguishable from none). */
    private fun assertCampaignOwnership(campaignId: UUID, associationId: UUID) {
        if (campaignRepository.findByIdAndAssociationId(campaignId, associationId).isEmpty) {
            throw NotFoundException("Campaign not found: $campaignId")
        }
    }

    /** Association profile id of the association user [userId] (`principal.username` is the User id). */
    private fun resolveAssociationId(userId: UUID): UUID =
        associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
            .id!!
}
