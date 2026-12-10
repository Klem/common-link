package org.commonlink.service.accounting

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.entity.AccountingCategory
import org.commonlink.entity.AccountingOperationKind
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.Campaign
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UnprocessableEntityException
import org.commonlink.repository.AccountingExportRepository
import org.commonlink.repository.AccountingExportSummary
import org.commonlink.repository.AccountingOperationStats
import org.commonlink.repository.CampaignFirstOperation
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DonationOperationRow
import org.commonlink.repository.DonationRepository
import org.commonlink.repository.PayoutOperationRow
import org.commonlink.repository.PayoutRepository
import org.commonlink.util.SortParams
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Optional
import java.util.UUID

/**
 * [AccountingOperationService] logic on top of mocked projections: masking, category resolution, search, sort on the
 * whole set before slicing, counters, Europe/Paris dates and chart buckets, parameter validation. The projections
 * themselves run on PostgreSQL in `AccountingOperationRepositoryTest`.
 */
class AccountingOperationServiceTest {

    private val donationRepository = mockk<DonationRepository>()
    private val payoutRepository = mockk<PayoutRepository>()
    private val exportRepository = mockk<AccountingExportRepository>()
    private val campaignRepository = mockk<CampaignRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val resolver = mockk<AccountingCategoryResolver>()
    private val service = AccountingOperationService(
        donationRepository, payoutRepository, exportRepository, campaignRepository, profileRepository, resolver,
    )

    private val userId = UUID.randomUUID()
    private val associationId = UUID.randomUUID()
    private val campaignId = UUID.randomUUID()

    private var donations = listOf<DonationOperationRow>()
    private var payouts = listOf<PayoutOperationRow>()

    @BeforeEach
    fun setUp() {
        val profile = mockk<AssociationProfile> { every { id } returns associationId }
        every { profileRepository.findByUserId(userId) } returns Optional.of(profile)
        every { resolver.snapshot() } returns AccountingCategoryTable(
            listOf(
                AccountingCategory("606", "Achats non stockés de matière et fournitures", "Matières / fournitures", "PCG"),
                AccountingCategory("62", "Autres services extérieurs", null, "PCG"),
                AccountingCategory("7541", "Dons manuels", "Dons", "ANC 2018-06"),
            ),
        )
        every { donationRepository.findAccountingRows(associationId, any(), any(), any()) } answers { donations }
        every { payoutRepository.findAccountingRows(associationId, any(), any(), any()) } answers { payouts }
    }

    private fun donation(
        at: String,
        amount: String = "10.00",
        name: String? = "Alice",
        anonymous: Boolean = false,
        exported: Boolean = false,
        campaign: String = "Classe verte",
        id: UUID = UUID.randomUUID(),
        paidAt: String = at,
    ) = DonationOperationRow(
        id, Instant.parse(at), BigDecimal(amount), "7541", UUID.randomUUID(), campaignId, campaign, name, anonymous, null,
        Instant.parse(paidAt), exported,
    )

    private fun payout(
        at: String,
        amount: String = "10.00",
        label: String = "Fournitures",
        payee: String = "Papeterie",
        typeCode: String = "606-mat",
        reference: String? = null,
        exported: Boolean = false,
        id: UUID = UUID.randomUUID(),
    ) = PayoutOperationRow(
        id, Instant.parse(at), BigDecimal(amount), typeCode, UUID.randomUUID(), label, payee, campaignId, "Classe verte",
        reference?.let { UUID.randomUUID() }, null, reference, null, exported,
    )

    private fun entries(query: AccountingEntriesQuery = AccountingEntriesQuery()) = service.entries(userId, query)

    // ── Mapping ──────────────────────────────────────────────────────────

    @Test
    fun `operations carry the masked donor, the resolved account and the proof`() {
        donations = listOf(
            donation("2026-11-01T10:00:00Z", name = "Zoé", exported = true),
            donation("2026-11-02T10:00:00Z", name = "Hidden Name", anonymous = true),
            donation("2026-11-03T10:00:00Z", name = null),
        )
        payouts = listOf(
            payout("2026-11-04T10:00:00Z", typeCode = "6226", reference = "FAC-1"),
            payout("2026-11-05T10:00:00Z", typeCode = "autre libre"),
        )

        val ops = service.loadOperations(associationId, null, null, null).sortedBy { it.confirmedAt }

        assertEquals(listOf("Zoé", "Anonyme", "Anonyme", "Papeterie", "Papeterie"), ops.map { it.who })
        assertEquals(listOf(false, true, true, true, true), ops.map { it.isNew })
        assertEquals("Dons", ops[0].category)
        assertEquals("Dons manuels", ops[0].accountLabel)
        assertEquals("Don", ops[0].label)
        assertEquals("6226", ops[3].ledgerCode)
        assertEquals("Autres services extérieurs", ops[3].category)
        assertEquals("FAC-1", ops[3].proof!!.reference)
        assertNull(ops[4].proof)
        assertEquals(ResolvedAccount.UNCLASSIFIED, ops[4].category)
        assertNull(ops[4].accountLabel)
        verify(exactly = 1) { resolver.snapshot() }
    }

    @Test
    fun `the date is the Europe Paris day of the confirmation`() {
        donations = listOf(
            donation("2026-03-31T22:30:00Z"), // 00:30 on 1 April, CEST
            donation("2026-01-31T23:30:00Z"), // 00:30 on 1 February, CET
            donation("2026-10-25T22:59:00Z"), // 23:59 on 25 October, CET (after the switch back)
        )

        val dates = service.loadOperations(associationId, null, null, null).map { it.date }

        assertEquals(listOf(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 2, 1), LocalDate.of(2026, 10, 25)), dates)
    }

    @Test
    fun `the payment date is the Europe Paris day of the payment for a donation, the operation day for a payout`() {
        donations = listOf(donation("2026-11-20T10:00:00Z", paidAt = "2026-11-30T23:30:00Z")) // 00:30 on 1 December, CET
        payouts = listOf(payout("2026-11-03T23:30:00Z")) // 00:30 on 4 November

        val ops = service.loadOperations(associationId, null, null, null).associateBy { it.kind }

        val gift = ops.getValue(AccountingOperationKind.DONATION)
        assertEquals(LocalDate.of(2026, 11, 20), gift.date)
        assertEquals(LocalDate.of(2026, 12, 1), gift.paymentDate)
        val expense = ops.getValue(AccountingOperationKind.PAYOUT)
        assertEquals(LocalDate.of(2026, 11, 4), expense.date)
        assertEquals(expense.date, expense.paymentDate)
    }

    @Test
    fun `day bounds are passed as Europe Paris midnights`() {
        entries(AccountingEntriesQuery(from = LocalDate.of(2026, 3, 29), to = LocalDate.of(2026, 10, 25)))

        // 29 March 2026 starts in CET (UTC+1); the day after 25 October starts in CET again.
        verify {
            donationRepository.findAccountingRows(
                associationId, null, Instant.parse("2026-03-28T23:00:00Z"), Instant.parse("2026-10-25T23:00:00Z"),
            )
        }
    }

    // ── Sort, filter, slice ──────────────────────────────────────────────

    @Test
    fun `sorting applies to the whole filtered set before slicing`() {
        // Biggest amounts are the oldest: a per-page sort of the newest page would miss them.
        donations = (1..30).map { day -> donation("2026-11-%02dT10:00:00Z".format(day), amount = "${(31 - day) * 10}.00") }

        val first = entries(AccountingEntriesQuery(sort = AccountingSortKey.AMOUNT, limit = 5))
        val second = entries(AccountingEntriesQuery(sort = AccountingSortKey.AMOUNT, offset = 5, limit = 5))

        assertEquals(listOf("300.00", "290.00", "280.00", "270.00", "260.00"), first.items.map { it.amount.toPlainString() })
        assertEquals(listOf("250.00", "240.00", "230.00", "220.00", "210.00"), second.items.map { it.amount.toPlainString() })
        assertEquals(30, first.total)
    }

    @Test
    fun `default directions, ties newest first, French natural order`() {
        val t1 = "2026-11-01T10:00:00Z"
        val t2 = "2026-11-02T10:00:00Z"
        donations = listOf(donation(t1, amount = "50.00", name = "émile"), donation(t2, amount = "50.00", name = "Zoé"))
        payouts = listOf(
            payout(t1, amount = "20.00", label = "Facture 10", payee = "B"),
            payout(t2, amount = "20.00", label = "Facture 9", payee = "B", typeCode = "62-loc"),
        )

        val byDate = entries().items.map { it.confirmedAt }
        assertEquals(byDate.sortedDescending(), byDate)

        val byOp = entries(AccountingEntriesQuery(sort = AccountingSortKey.OP)).items.map { it.operationText }
        assertEquals(listOf("Don émile", "Don Zoé", "Facture 9 B", "Facture 10 B"), byOp)

        val byOpDesc = entries(AccountingEntriesQuery(sort = AccountingSortKey.OP, descending = true)).items.map { it.operationText }
        assertEquals(listOf("Facture 10 B", "Facture 9 B", "Don Zoé", "Don émile"), byOpDesc)

        // Amount: largest first; equal amounts → newest first whatever the direction.
        val byAmount = entries(AccountingEntriesQuery(sort = AccountingSortKey.AMOUNT)).items
        assertEquals(listOf("Zoé", "émile", "B", "B"), byAmount.map { it.who })
        assertEquals(Instant.parse(t2), byAmount[2].confirmedAt)
        val byAmountAsc = entries(AccountingEntriesQuery(sort = AccountingSortKey.AMOUNT, descending = false)).items
        assertEquals(listOf(Instant.parse(t2), Instant.parse(t1)), byAmountAsc.take(2).map { it.confirmedAt })

        val byCategory = entries(AccountingEntriesQuery(sort = AccountingSortKey.TYPE)).items.map { it.category }
        assertEquals(listOf("Autres services extérieurs", "Dons", "Dons", "Matières / fournitures"), byCategory)
    }

    @Test
    fun `an anonymous donor sorts as Anonyme and cannot be found by its hidden name`() {
        donations = listOf(
            donation("2026-11-01T10:00:00Z", name = "Aaron"),
            donation("2026-11-02T10:00:00Z", name = "Zzz Hidden", anonymous = true),
            donation("2026-11-03T10:00:00Z", name = "Bob"),
        )

        val byOp = entries(AccountingEntriesQuery(sort = AccountingSortKey.OP)).items.map { it.who }
        assertEquals(listOf("Aaron", "Anonyme", "Bob"), byOp)
        assertEquals(0, entries(AccountingEntriesQuery(query = "hidden")).total)
        assertEquals(1, entries(AccountingEntriesQuery(query = "anonyme")).total)
    }

    @Test
    fun `search is case- and accent-insensitive over label, who, campaign and proof reference`() {
        donations = listOf(
            donation("2026-11-01T10:00:00Z", name = "Hélène Œuvre"),
            donation("2026-11-02T10:00:00Z", name = "Paul", campaign = "Rénovation de la cour"),
        )
        payouts = listOf(payout("2026-11-03T10:00:00Z", label = "Loyer", payee = "SCI", reference = "FAC-2026-ÉTÉ"))

        assertEquals(1, entries(AccountingEntriesQuery(query = "HELENE")).total)
        assertEquals(1, entries(AccountingEntriesQuery(query = "oeuvre")).total)
        assertEquals(1, entries(AccountingEntriesQuery(query = "renovation")).total)
        assertEquals(1, entries(AccountingEntriesQuery(query = "  fac-2026-ete ")).total)
        assertEquals(1, entries(AccountingEntriesQuery(query = "loyer")).total)
        assertEquals(2, entries(AccountingEntriesQuery(query = "don")).total)
        assertEquals(3, entries(AccountingEntriesQuery(query = "   ")).total)
    }

    @Test
    fun `counts ignore the direction filter and the search`() {
        donations = listOf(donation("2026-11-01T10:00:00Z", name = "Alice"), donation("2026-11-02T10:00:00Z", name = "Bob"))
        payouts = listOf(payout("2026-11-03T10:00:00Z"))

        val page = entries(AccountingEntriesQuery(direction = AccountingDirectionFilter.OUT, query = "zzz"))

        assertEquals(0, page.total)
        assertTrue(page.items.isEmpty())
        assertEquals(3, page.countAll)
        assertEquals(2, page.countIn)
        assertEquals(1, page.countOut)
        assertEquals(1, entries(AccountingEntriesQuery(direction = AccountingDirectionFilter.OUT)).total)
        assertEquals(2, entries(AccountingEntriesQuery(direction = AccountingDirectionFilter.IN)).total)
    }

    // ── Validation and ownership ─────────────────────────────────────────

    @Test
    fun `invalid paging is a 400 like every sorted list, an invalid range or search length a 422`() {
        assertThrows<IllegalArgumentException> { entries(AccountingEntriesQuery(offset = -1)) }
        assertThrows<IllegalArgumentException> { entries(AccountingEntriesQuery(limit = 0)) }
        assertThrows<IllegalArgumentException> { entries(AccountingEntriesQuery(limit = 101)) }
        assertThrows<UnprocessableEntityException> {
            entries(AccountingEntriesQuery(from = LocalDate.of(2026, 2, 1), to = LocalDate.of(2026, 1, 31)))
        }
        assertThrows<UnprocessableEntityException> { entries(AccountingEntriesQuery(query = "x".repeat(201))) }
        assertEquals(0, entries(AccountingEntriesQuery(limit = 100, from = LocalDate.of(2026, 1, 1), to = LocalDate.of(2026, 1, 1))).total)
    }

    @Test
    fun `a campaign of another association is a 404`() {
        val foreign = UUID.randomUUID()
        every { campaignRepository.findByIdAndAssociationId(foreign, associationId) } returns Optional.empty()
        val own = mockk<Campaign>()
        every { campaignRepository.findByIdAndAssociationId(campaignId, associationId) } returns Optional.of(own)

        assertThrows<NotFoundException> { entries(AccountingEntriesQuery(campaignId = foreign)) }
        assertThrows<NotFoundException> {
            service.chart(userId, foreign, AccountingChartScale.WEEK, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 8))
        }
        entries(AccountingEntriesQuery(campaignId = campaignId))
        verify { donationRepository.findAccountingRows(associationId, campaignId, null, null) }
    }

    // ── Chart ────────────────────────────────────────────────────────────

    @Test
    fun `week and month scales give one zero-filled bar per Paris day`() {
        donations = listOf(
            donation("2026-11-01T23:30:00Z", amount = "15.00"), // Monday 2 November in Paris
            donation("2026-11-02T09:00:00Z", amount = "5.00"),
        )
        payouts = listOf(payout("2026-11-04T12:00:00Z", amount = "7.50"))

        val week = service.chart(userId, null, AccountingChartScale.WEEK, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 8))

        assertEquals((2..8).map { LocalDate.of(2026, 11, it) }, week.map { it.start })
        assertEquals(BigDecimal("20.00"), week[0].inAmount)
        assertEquals(BigDecimal.ZERO, week[0].outAmount)
        assertEquals(BigDecimal("7.50"), week[2].outAmount)
        assertEquals(BigDecimal.ZERO, week[6].inAmount)

        val february = service.chart(userId, null, AccountingChartScale.MONTH, LocalDate.of(2028, 2, 1), LocalDate.of(2028, 2, 29))
        assertEquals(29, february.size)
    }

    @Test
    fun `year scale gives one bar per calendar month`() {
        donations = listOf(
            donation("2026-01-31T23:30:00Z", amount = "10.00"), // 1 February in Paris
            donation("2026-02-15T10:00:00Z", amount = "5.00"),
            donation("2026-12-31T22:59:00Z", amount = "1.00"), // 23:59 on 31 December in Paris
        )

        val year = service.chart(userId, null, AccountingChartScale.YEAR, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))

        assertEquals((1..12).map { LocalDate.of(2026, it, 1) }, year.map { it.start })
        assertEquals(BigDecimal.ZERO, year[0].inAmount)
        assertEquals(BigDecimal("15.00"), year[1].inAmount)
        assertEquals(BigDecimal("1.00"), year[11].inAmount)
    }

    @Test
    fun `chart window is bounded`() {
        service.chart(userId, null, AccountingChartScale.YEAR, LocalDate.of(2028, 1, 1), LocalDate.of(2028, 12, 31))
        assertThrows<UnprocessableEntityException> {
            // 367 days inclusive.
            service.chart(userId, null, AccountingChartScale.WEEK, LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 2))
        }
        assertThrows<UnprocessableEntityException> {
            service.chart(userId, null, AccountingChartScale.WEEK, LocalDate.of(2026, 1, 8), LocalDate.of(2026, 1, 1))
        }
    }

    // ── Summary ──────────────────────────────────────────────────────────

    @Test
    fun `summary counts new operations, the latest baseline export and the oldest Paris day`() {
        val last = AccountingExportSummary(UUID.randomUUID(), Instant.parse("2026-11-20T08:00:00Z"), 12, "BasiCompta", "export.xlsx")
        every { donationRepository.accountingStats(associationId) } returns
            AccountingOperationStats(5, 2, Instant.parse("2026-01-31T23:30:00Z"))
        every { payoutRepository.accountingStats(associationId) } returns AccountingOperationStats(0, null, null)
        every { donationRepository.accountingFirstOperationPerCampaign(associationId) } returns emptyList()
        every { payoutRepository.accountingFirstOperationPerCampaign(associationId) } returns emptyList()
        every { exportRepository.findBaselineSummaries(associationId, any()) } returns listOf(last)
        every { exportRepository.existsByAssociationId(associationId) } returns true

        val summary = service.summary(userId)

        assertEquals(2L, summary.newCount)
        assertEquals(2L, summary.newIn)
        assertEquals(0L, summary.newOut)
        assertEquals(5L, summary.totalCount)
        assertEquals(LocalDate.of(2026, 2, 1), summary.firstOperationDate)
        assertEquals(last, summary.lastBaselineExport)
        assertTrue(summary.hasExports)
        assertEquals(898, summary.basicomptaRowsPerFile)
    }

    @Test
    fun `summary of an association without operations nor exports`() {
        every { donationRepository.accountingStats(associationId) } returns AccountingOperationStats(0, null, null)
        every { payoutRepository.accountingStats(associationId) } returns AccountingOperationStats(0, null, null)
        every { donationRepository.accountingFirstOperationPerCampaign(associationId) } returns emptyList()
        every { payoutRepository.accountingFirstOperationPerCampaign(associationId) } returns emptyList()
        every { exportRepository.findBaselineSummaries(associationId, any()) } returns emptyList()
        every { exportRepository.existsByAssociationId(associationId) } returns false

        val summary = service.summary(userId)

        assertEquals(0L, summary.newCount)
        assertEquals(0L, summary.totalCount)
        assertNull(summary.firstOperationDate)
        assertTrue(summary.firstOperationDateByCampaign.isEmpty())
        assertNull(summary.lastBaselineExport)
        assertFalse(summary.hasExports)
    }

    @Test
    fun `summary gives each campaign the Paris day of its oldest donation or payout, whichever comes first`() {
        val donationsFirst = UUID.randomUUID()
        val payoutsFirst = UUID.randomUUID()
        val donationsOnly = UUID.randomUUID()
        every { donationRepository.accountingStats(associationId) } returns
            AccountingOperationStats(3, 3, Instant.parse("2026-01-31T23:30:00Z"))
        every { payoutRepository.accountingStats(associationId) } returns
            AccountingOperationStats(2, 2, Instant.parse("2026-03-01T10:00:00Z"))
        every { donationRepository.accountingFirstOperationPerCampaign(associationId) } returns listOf(
            // 23:30 UTC on 31 January = 1 February in Paris.
            CampaignFirstOperation(donationsFirst, Instant.parse("2026-01-31T23:30:00Z")),
            CampaignFirstOperation(payoutsFirst, Instant.parse("2026-05-10T10:00:00Z")),
            CampaignFirstOperation(donationsOnly, Instant.parse("2026-06-01T10:00:00Z")),
        )
        every { payoutRepository.accountingFirstOperationPerCampaign(associationId) } returns listOf(
            CampaignFirstOperation(donationsFirst, Instant.parse("2026-04-01T10:00:00Z")),
            CampaignFirstOperation(payoutsFirst, Instant.parse("2026-03-01T10:00:00Z")),
        )
        every { exportRepository.findBaselineSummaries(associationId, any()) } returns emptyList()
        every { exportRepository.existsByAssociationId(associationId) } returns false

        val summary = service.summary(userId)

        assertEquals(LocalDate.of(2026, 2, 1), summary.firstOperationDate)
        assertEquals(
            mapOf(
                donationsFirst to LocalDate.of(2026, 2, 1),
                payoutsFirst to LocalDate.of(2026, 3, 1),
                donationsOnly to LocalDate.of(2026, 6, 1),
            ),
            summary.firstOperationDateByCampaign,
        )
    }

    // ── Params ───────────────────────────────────────────────────────────

    @Test
    fun `query parameters parse case-insensitively and reject unknown values`() {
        assertEquals(AccountingSortKey.OP, SortParams.key<AccountingSortKey>("op"))
        assertEquals(AccountingSortKey.AMOUNT, SortParams.key<AccountingSortKey>("AMOUNT"))
        assertEquals(AccountingDirectionFilter.IN, AccountingDirectionFilter.fromParam("in"))
        assertEquals(AccountingChartScale.YEAR, AccountingChartScale.fromParam("year"))
        assertThrows<IllegalArgumentException> { SortParams.key<AccountingSortKey>("label") }
        assertThrows<IllegalArgumentException> { AccountingDirectionFilter.fromParam("BOTH") }
        assertThrows<IllegalArgumentException> { AccountingChartScale.fromParam("day") }
        assertEquals(AccountingOperationKind.DONATION.direction, AccountingDirection.IN)
    }
}
