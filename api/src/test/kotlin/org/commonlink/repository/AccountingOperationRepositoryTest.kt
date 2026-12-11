package org.commonlink.repository

import org.commonlink.entity.AccountingExport
import org.commonlink.entity.AccountingExportItem
import org.commonlink.entity.AccountingExportItemId
import org.commonlink.entity.AccountingExportOperationType
import org.commonlink.entity.AccountingExportPeriod
import org.commonlink.entity.AccountingOperationKind
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.Donation
import org.commonlink.entity.DonationReceipt
import org.commonlink.entity.ExportFileType
import org.commonlink.entity.FundsState
import org.commonlink.entity.HelloAssoDonationFunds
import org.commonlink.entity.PayoutStatus
import org.commonlink.exception.NotFoundException
import org.commonlink.service.accounting.AccountingChartScale
import org.commonlink.service.accounting.AccountingEntriesQuery
import org.commonlink.service.accounting.AccountingOperationService
import org.commonlink.service.accounting.AccountingSortKey
import org.commonlink.service.accounting.BasiComptaFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The accounting read side (EXP-3) on the real Flyway schema: V104 (`accounting_exports`, `accounting_export_items`)
 * validated against the entities (`ddl-auto: validate`), and the two JPQL projections of
 * [AccountingOperationService] — association scope, Europe/Paris bounds bound as instants, receipt and proof joins,
 * the « already exported » `EXISTS`, the arrival rule and the payment instant — run on PostgreSQL rather than the
 * suite's H2.
 */
class AccountingOperationRepositoryTest : RealPostgresTest() {

    @Autowired private lateinit var service: AccountingOperationService
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var profileRepository: AssociationProfileRepository
    @Autowired private lateinit var campaignRepository: CampaignRepository
    @Autowired private lateinit var donorProfileRepository: DonorProfileRepository
    @Autowired private lateinit var donationRepository: DonationRepository
    @Autowired private lateinit var receiptRepository: DonationReceiptRepository
    @Autowired private lateinit var payeeRepository: PayeeRepository
    @Autowired private lateinit var payeeIbanRepository: PayeeIbanRepository
    @Autowired private lateinit var payoutRepository: PayoutRepository
    @Autowired private lateinit var exportRepository: AccountingExportRepository
    @Autowired private lateinit var exportItemRepository: AccountingExportItemRepository
    @Autowired private lateinit var fundsRepository: HelloAssoDonationFundsRepository
    @Autowired private lateinit var jdbcTemplate: JdbcTemplate

    /** An association: (user id, profile, campaign). */
    private data class Assoc(val userId: UUID, val profile: AssociationProfile, val campaign: Campaign)

    private fun association(campaignName: String = "Classe verte"): Assoc {
        val user = userRepository.save(TestFixtures.associationUser(email = "acc-${UUID.randomUUID()}@example.com"))
        val identifier = (100_000_000..999_999_999).random().toString()
        val profile = profileRepository.save(TestFixtures.associationProfile(user, identifier = identifier))
        val campaign = campaignRepository.save(TestFixtures.campaign(profile, name = campaignName, status = CampaignStatus.LIVE))
        return Assoc(user.id!!, profile, campaign)
    }

    private fun donor(displayName: String?, anonymous: Boolean) = donorProfileRepository.save(
        TestFixtures.donorProfile(
            userRepository.save(TestFixtures.donorUser(email = "donor-${UUID.randomUUID()}@example.com")),
            displayName = displayName,
            anonymous = anonymous,
        ),
    )

    /** A non-HelloAsso donation: its money is on the association's account at confirmation (`DonationService`). */
    private fun donation(campaign: Campaign, at: Instant?, amount: String = "50.00", displayName: String? = "Alice D.", anonymous: Boolean = false) =
        donationRepository.save(
            TestFixtures.donation(donor(displayName, anonymous), campaign, amount = BigDecimal(amount), confirmedAt = at)
                .also { it.fundsAvailableAt = at },
        )

    /** A HelloAsso donation confirmed at [at], arrived at [arrivedAt] (null: not yet), with its tracking row set by [funds]. */
    private fun helloAssoDonation(
        campaign: Campaign,
        at: Instant,
        arrivedAt: Instant?,
        funds: HelloAssoDonationFunds.() -> Unit,
    ): Donation {
        val donation = donationRepository.save(
            TestFixtures.donation(donor("Alice D.", false), campaign, providerRef = "helloasso:${UUID.randomUUID()}", confirmedAt = at)
                .also { it.fundsAvailableAt = arrivedAt },
        )
        fundsRepository.save(HelloAssoDonationFunds(donation = donation, haPaymentId = (1L..999_999_999L).random()).apply(funds))
        return donation
    }

    private fun payout(campaign: Campaign, assoc: AssociationProfile, at: Instant?, status: PayoutStatus, typeCode: String = "606-mat") =
        payeeRepository.save(
            TestFixtures.payee(assoc, name = "Papeterie Martin", identifier1 = (100_000_000..999_999_999).random().toString()),
        ).let { payee ->
            val iban = payeeIbanRepository.save(TestFixtures.payeeIban(payee))
            payoutRepository.save(
                TestFixtures.payout(campaign, payee, iban, status = status, typeCode = typeCode, label = "Fournitures")
                    .also { it.confirmedAt = at },
            )
        }

    private fun export(assoc: Assoc, baseline: Boolean, vararg items: Pair<AccountingOperationKind, UUID>): AccountingExport {
        val export = exportRepository.save(
            AccountingExport(
                associationId = assoc.profile.id!!,
                createdAt = Instant.now(),
                createdBy = assoc.userId,
                formatKey = "basicompta",
                formatName = "BasiCompta",
                fileType = ExportFileType.XLSX,
                operationType = AccountingExportOperationType.BOTH,
                period = AccountingExportPeriod.ALL,
                withProofs = false,
                baseline = baseline,
                operationCount = items.size,
                fileName = "basicompta-2026-11.xlsx",
                contentType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                content = byteArrayOf(1, 2, 3),
                sizeBytes = 3,
            ),
        )
        exportItemRepository.saveAll(items.map { (kind, id) -> AccountingExportItem(AccountingExportItemId(export.id, kind, id)) })
        return export
    }

    @Test
    fun `reads confirmed donations and payouts of the association only, with receipt, proof and masked donor`() {
        val a = association()
        val other = association()
        val at = Instant.parse("2026-11-10T10:00:00Z")
        val named = donation(a.campaign, at, displayName = "Zoé Martin")
        val hidden = donation(a.campaign, at, displayName = "Secret Name", anonymous = true)
        donation(a.campaign, null) // not confirmed
        donation(other.campaign, at) // other association
        receiptRepository.save(DonationReceipt(donation = named, receiptNumber = "2026-0042", pdfBytes = byteArrayOf(9), generatedAt = at))
        val confirmed = payout(a.campaign, a.profile, at, PayoutStatus.CONFIRMED)
        payout(a.campaign, a.profile, null, PayoutStatus.PENDING)
        jdbcTemplate.update(
            "INSERT INTO payout_proofs (id, payout_id, reference, created_at, updated_at, updated_by) VALUES (?, ?, ?, now(), now(), ?)",
            UUID.randomUUID(), confirmed.id, "FAC-7", a.userId,
        )

        val ops = service.loadOperations(a.profile.id!!, null, null, null).associateBy { it.id }

        assertEquals(setOf(named.id, hidden.id, confirmed.id), ops.keys)
        assertEquals("Zoé Martin", ops[named.id]!!.who)
        assertEquals("2026-0042", ops[named.id]!!.receipt)
        assertEquals("Anonyme", ops[hidden.id]!!.who)
        assertNull(ops[hidden.id]!!.receipt)
        assertEquals("Dons", ops[named.id]!!.category)
        assertEquals("7541", ops[named.id]!!.ledgerCode)
        val out = ops[confirmed.id]!!
        assertEquals("Fournitures", out.label)
        assertEquals("Papeterie Martin", out.who)
        assertEquals("606", out.ledgerCode)
        assertEquals("Achats non stockés de matière et fournitures", out.accountLabel)
        assertEquals("FAC-7", out.proof!!.reference)
        assertNull(out.proof!!.fileName)
        assertEquals(confirmed.publicRef, out.publicRef)
        assertTrue(ops.values.all { it.isNew })
    }

    @Test
    fun `a HelloAsso donation is an operation only once arrived, paid on HelloAsso's payout day`() {
        val a = association()
        val at = Instant.parse("2026-11-10T10:00:00Z")
        // Confirmed earlier than every other operation, still on its way: absent from the rows, counters and first day.
        helloAssoDonation(a.campaign, Instant.parse("2026-11-01T10:00:00Z"), arrivedAt = null) {
            fundsState = FundsState.IN_TRANSIT
            cashOutDate = Instant.parse("2026-11-03T09:00:00Z")
        }
        // 23:30 UTC on 30 November = 00:30 on 1 December in Paris (CET).
        val paidOut = helloAssoDonation(a.campaign, at, arrivedAt = Instant.parse("2026-12-04T08:00:00Z")) {
            fundsState = FundsState.AVAILABLE
            cashOutDate = Instant.parse("2026-11-30T23:30:00Z")
            cashedOutSeenAt = Instant.parse("2026-12-01T06:00:00Z")
        }
        val seenOnly = helloAssoDonation(a.campaign, at, arrivedAt = Instant.parse("2026-11-20T08:00:00Z")) {
            fundsState = FundsState.AVAILABLE
            cashedOutSeenAt = Instant.parse("2026-11-14T10:00:00Z")
        }
        val released = helloAssoDonation(a.campaign, at, arrivedAt = Instant.parse("2026-11-18T10:00:00Z")) {
            fundsState = FundsState.AVAILABLE
        }
        val other = donation(a.campaign, at)

        val ops = service.loadOperations(a.profile.id!!, null, null, null).associateBy { it.id }

        assertEquals(setOf(paidOut.id, seenOnly.id, released.id, other.id), ops.keys)
        assertEquals(LocalDate.of(2026, 12, 1), ops[paidOut.id]!!.paymentDate)
        assertEquals(LocalDate.of(2026, 11, 14), ops[seenOnly.id]!!.paymentDate)
        assertEquals(LocalDate.of(2026, 11, 18), ops[released.id]!!.paymentDate)
        assertEquals(LocalDate.of(2026, 11, 10), ops[other.id]!!.paymentDate)
        assertTrue(ops.values.all { it.date == LocalDate.of(2026, 11, 10) })
        val summary = service.summary(a.userId)
        assertEquals(4, summary.totalCount)
        assertEquals(4, summary.newIn)
        assertEquals(LocalDate.of(2026, 11, 10), summary.firstOperationDate)
        assertEquals(mapOf(a.campaign.id!! to LocalDate.of(2026, 11, 10)), summary.firstOperationDateByCampaign)
    }

    @Test
    fun `day bounds are Europe Paris midnights`() {
        val a = association()
        // 22:30 UTC on 31 March 2026 = 00:30 on 1 April in Paris (CEST, UTC+2).
        val lateMarch = donation(a.campaign, Instant.parse("2026-03-31T22:30:00Z"))
        // 21:59 UTC on 31 March = 23:59 on 31 March in Paris.
        val march = donation(a.campaign, Instant.parse("2026-03-31T21:59:00Z"))

        val april = service.loadOperations(a.profile.id!!, null, LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 30))
        val inMarch = service.loadOperations(a.profile.id!!, null, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31))

        assertEquals(listOf(lateMarch.id), april.map { it.id })
        assertEquals(LocalDate.of(2026, 4, 1), april.single().date)
        assertEquals(listOf(march.id), inMarch.map { it.id })
    }

    @Test
    fun `an operation stops being new only once a baseline export contained it`() {
        val a = association()
        val at = Instant.parse("2026-10-05T09:00:00Z")
        val d1 = donation(a.campaign, at)
        val d2 = donation(a.campaign, at)
        val p1 = payout(a.campaign, a.profile, at, PayoutStatus.CONFIRMED)
        val p2 = payout(a.campaign, a.profile, at, PayoutStatus.CONFIRMED)

        val before = service.summary(a.userId)
        assertFalse(before.hasExports)
        assertNull(before.lastBaselineExport)
        assertEquals(4L, before.newCount)
        assertEquals(4L, before.totalCount)
        assertEquals(LocalDate.of(2026, 10, 5), before.firstOperationDate)
        assertEquals(BasiComptaFormat.OPERATIONS_PER_FILE, before.basicomptaRowsPerFile)

        // A non-baseline export (one campaign, say) does not consume « new » operations.
        export(a, baseline = false, AccountingOperationKind.DONATION to d1.id!!, AccountingOperationKind.PAYOUT to p1.id)
        // Same id under the other kind must not count either.
        val baseline = export(a, baseline = true, AccountingOperationKind.DONATION to d2.id!!, AccountingOperationKind.DONATION to p2.id)

        val after = service.summary(a.userId)
        assertTrue(after.hasExports)
        assertEquals(baseline.id, after.lastBaselineExport!!.id)
        assertEquals(2, after.lastBaselineExport!!.operationCount)
        assertEquals("basicompta-2026-11.xlsx", after.lastBaselineExport!!.fileName)
        assertEquals(1L, after.newIn)
        assertEquals(2L, after.newOut)

        val isNew = service.loadOperations(a.profile.id!!, null, null, null).associate { it.id to it.isNew }
        assertEquals(mapOf(d1.id to true, d2.id to false, p1.id to true, p2.id to true), isNew)
    }

    @Test
    fun `summary gives each campaign its own oldest Paris day, CONFIRMED payouts only`() {
        val a = association()
        val second = campaignRepository.save(TestFixtures.campaign(a.profile, name = "Bibliothèque", status = CampaignStatus.LIVE))
        val empty = campaignRepository.save(TestFixtures.campaign(a.profile, name = "Sans opération", status = CampaignStatus.LIVE))
        // First campaign: a donation at 22:30 UTC on 31 March (1 April in Paris), a later CONFIRMED payout, and an
        // earlier non-confirmed payout that must not count.
        donation(a.campaign, Instant.parse("2026-03-31T22:30:00Z"))
        payout(a.campaign, a.profile, Instant.parse("2026-05-02T09:00:00Z"), PayoutStatus.CONFIRMED)
        payout(a.campaign, a.profile, Instant.parse("2026-01-02T09:00:00Z"), PayoutStatus.PENDING)
        // Second campaign: its oldest operation is a payout.
        donation(second, Instant.parse("2026-07-10T09:00:00Z"))
        payout(second, a.profile, Instant.parse("2026-06-15T09:00:00Z"), PayoutStatus.CONFIRMED)
        // Another association's operation never leaks in.
        donation(association().campaign, Instant.parse("2025-01-01T09:00:00Z"))

        val summary = service.summary(a.userId)

        assertEquals(LocalDate.of(2026, 4, 1), summary.firstOperationDate)
        assertEquals(
            mapOf(a.campaign.id to LocalDate.of(2026, 4, 1), second.id to LocalDate.of(2026, 6, 15)),
            summary.firstOperationDateByCampaign,
        )
        assertNull(summary.firstOperationDateByCampaign[empty.id])
    }

    @Test
    fun `entries and chart are scoped to an owned campaign`() {
        val a = association()
        val second = campaignRepository.save(TestFixtures.campaign(a.profile, name = "Bibliothèque", status = CampaignStatus.LIVE))
        val other = association()
        donation(a.campaign, Instant.parse("2026-11-02T10:00:00Z"), amount = "30.00")
        donation(second, Instant.parse("2026-11-02T10:00:00Z"), amount = "70.00")
        payout(second, a.profile, Instant.parse("2026-11-03T10:00:00Z"), PayoutStatus.CONFIRMED)

        val page = service.entries(a.userId, AccountingEntriesQuery(campaignId = second.id, sort = AccountingSortKey.AMOUNT))
        assertEquals(2, page.total)
        assertEquals(listOf("Bibliothèque", "Bibliothèque"), page.items.map { it.campaignName })
        assertEquals(1, page.countIn)
        assertEquals(1, page.countOut)

        val bars = service.chart(a.userId, null, AccountingChartScale.MONTH, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30))
        assertEquals(30, bars.size)
        assertEquals(BigDecimal("100.00"), bars[1].inAmount)
        assertEquals(BigDecimal("500.00"), bars[2].outAmount)

        assertThrows<NotFoundException> { service.entries(a.userId, AccountingEntriesQuery(campaignId = other.campaign.id)) }
    }

    /** V104: enum CHECK constraints, SET NULL of a deleted campaign (its name stays), cascade of items. */
    @Test
    fun `history survives a deleted campaign and enum columns are checked`() {
        val a = association()
        val gone = campaignRepository.save(TestFixtures.campaign(a.profile, name = "Éphémère"))
        val export = exportRepository.save(
            AccountingExport(
                associationId = a.profile.id!!, createdAt = Instant.now(), createdBy = a.userId, formatKey = "basicompta",
                formatName = "BasiCompta", fileType = ExportFileType.CSV, operationType = AccountingExportOperationType.IN,
                campaignId = gone.id, campaignName = gone.name, period = AccountingExportPeriod.CUSTOM,
                periodFrom = LocalDate.of(2026, 1, 1), periodTo = LocalDate.of(2026, 1, 31), withProofs = false,
                baseline = false, operationCount = 0, fileName = "f.csv", contentType = "text/csv",
                content = byteArrayOf(), sizeBytes = 0,
            ),
        )
        exportItemRepository.save(AccountingExportItem(AccountingExportItemId(export.id, AccountingOperationKind.DONATION, UUID.randomUUID())))

        jdbcTemplate.update("DELETE FROM campaigns WHERE id = ?", gone.id)
        assertNull(jdbcTemplate.queryForObject("SELECT campaign_id FROM accounting_exports WHERE id = ?", UUID::class.java, export.id))
        assertEquals("Éphémère", jdbcTemplate.queryForObject("SELECT campaign_name FROM accounting_exports WHERE id = ?", String::class.java, export.id))

        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update("UPDATE accounting_exports SET period = 'LAST_WEEK' WHERE id = ?", export.id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update("UPDATE accounting_exports SET period_from = DATE '2026-02-01' WHERE id = ?", export.id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(
                "INSERT INTO accounting_export_items (export_id, operation_kind, operation_id) VALUES (?, 'REFUND', ?)",
                export.id, UUID.randomUUID(),
            )
        }

        jdbcTemplate.update("DELETE FROM accounting_exports WHERE id = ?", export.id)
        assertEquals(0L, jdbcTemplate.queryForObject(
            "SELECT count(*) FROM accounting_export_items WHERE export_id = ?", Long::class.java, export.id,
        ))
    }
}
