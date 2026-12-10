package org.commonlink.repository

import org.commonlink.entity.AccountingExportOperationType
import org.commonlink.entity.AccountingExportPeriod
import org.commonlink.entity.AccountingExportProfile
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.ExportField
import org.commonlink.entity.ExportFileType
import org.commonlink.entity.ExportProfileColumn
import org.commonlink.entity.Payout
import org.commonlink.entity.PayoutStatus
import org.commonlink.exception.NotFoundException
import org.commonlink.service.accounting.AccountingExportRequest
import org.commonlink.service.accounting.AccountingExportService
import org.commonlink.service.accounting.AccountingOperationService
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * The export engine (EXP-5) on the real Flyway schema: history row and items written on PostgreSQL, the « new » flags
 * of the next « since » export (§0.4: an operation confirmed after a baseline but dated before it is exported next
 * time), the per-association lock (`FOR NO KEY UPDATE`), the history projection (no file selected) and byte-for-byte
 * re-download, and the proof projections feeding the `.zip`.
 */
class AccountingExportRepositoryTest : RealPostgresTest() {

    @Autowired private lateinit var exportService: AccountingExportService
    @Autowired private lateinit var operationService: AccountingOperationService
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var profileRepository: AssociationProfileRepository
    @Autowired private lateinit var campaignRepository: CampaignRepository
    @Autowired private lateinit var donorProfileRepository: DonorProfileRepository
    @Autowired private lateinit var donationRepository: DonationRepository
    @Autowired private lateinit var payeeRepository: PayeeRepository
    @Autowired private lateinit var payeeIbanRepository: PayeeIbanRepository
    @Autowired private lateinit var payoutRepository: PayoutRepository
    @Autowired private lateinit var exportProfileRepository: AccountingExportProfileRepository
    @Autowired private lateinit var exportRepository: AccountingExportRepository
    @Autowired private lateinit var jdbcTemplate: JdbcTemplate
    @Autowired private lateinit var transactionTemplate: TransactionTemplate

    /** An association: (user id, profile, campaign, CSV export format). */
    private data class Assoc(val userId: UUID, val profile: AssociationProfile, val campaign: Campaign, val format: String)

    private fun association(): Assoc {
        val user = userRepository.save(TestFixtures.associationUser(email = "exp-${UUID.randomUUID()}@example.com"))
        val profile = profileRepository.save(TestFixtures.associationProfile(user, identifier = (100_000_000..999_999_999).random().toString()))
        val campaign = campaignRepository.save(TestFixtures.campaign(profile, name = "Classe verte", status = CampaignStatus.LIVE))
        val format = exportProfileRepository.save(
            AccountingExportProfile(
                associationId = profile.id!!,
                name = "Cabinet Morel",
                fileType = ExportFileType.CSV,
                separator = ";",
                columns = listOf(ExportProfileColumn(ExportField.who, "Qui"), ExportProfileColumn(ExportField.amount, "Montant")),
                createdAt = Instant.now(),
                updatedAt = Instant.now(),
            ),
        )
        return Assoc(user.id!!, profile, campaign, format.id.toString())
    }

    private fun donation(campaign: Campaign, at: Instant, amount: String = "50.00") = donationRepository.save(
        TestFixtures.donation(
            donorProfileRepository.save(
                TestFixtures.donorProfile(userRepository.save(TestFixtures.donorUser(email = "d-${UUID.randomUUID()}@example.com"))),
            ),
            campaign, amount = BigDecimal(amount), confirmedAt = at,
        ).also { it.fundsAvailableAt = at }, // non-HelloAsso: on the association's account at confirmation
    )

    private fun payout(a: Assoc, at: Instant): Payout {
        val payee = payeeRepository.save(TestFixtures.payee(a.profile, name = "Papeterie", identifier1 = (100_000_000..999_999_999).random().toString()))
        val iban = payeeIbanRepository.save(TestFixtures.payeeIban(payee))
        return payoutRepository.save(
            TestFixtures.payout(a.campaign, payee, iban, status = PayoutStatus.CONFIRMED, typeCode = "606-mat", label = "Fournitures")
                .also { it.confirmedAt = at },
        )
    }

    private fun request(
        a: Assoc,
        type: AccountingExportOperationType = AccountingExportOperationType.BOTH,
        period: AccountingExportPeriod = AccountingExportPeriod.SINCE,
        baseline: Boolean = false,
        withProofs: Boolean = false,
    ) = AccountingExportRequest(a.format, type, null, period, null, null, withProofs, baseline)

    private fun itemCount(exportId: UUID): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM accounting_export_items WHERE export_id = ?", Int::class.java, exportId)!!

    @Test
    fun `first export is a baseline with its items, and an operation confirmed later but dated before is exported next`() {
        val a = association()
        donation(a.campaign, Instant.parse("2026-10-10T10:00:00Z"))
        val p1 = payout(a, Instant.parse("2026-10-11T10:00:00Z"))

        // First export: receipts only, every date → forced baseline.
        val first = exportService.export(a.userId, request(a, type = AccountingExportOperationType.IN, period = AccountingExportPeriod.ALL))
        assertEquals(1, first.operationCount)
        assertEquals(1, itemCount(first.exportId))
        val history = exportRepository.findHistory(a.profile.id!!)
        assertTrue(history.single().baseline)

        // Confirmed after the baseline export, dated before it (e.g. a late HelloAsso notification).
        val late = donation(a.campaign, Instant.parse("2026-10-01T10:00:00Z"), amount = "77.00")
        val newIds = operationService.loadOperations(a.profile.id!!, null, null, null).filter { it.isNew }.map { it.id }.toSet()
        assertEquals(setOf(p1.id, late.id), newIds)

        val since = exportService.export(a.userId, request(a, baseline = true))
        assertEquals(2, since.operationCount)
        val text = String(since.content, Charsets.UTF_8)
        assertTrue("\"77,00\"" in text, "late donation exported")
        assertTrue("\"Papeterie\"" in text, "payout exported")
        assertFalse("\"50,00\"" in text, "already exported donation not repeated")
        assertEquals(4, text.split("\r\n").size) // header, 2 rows, trailing empty string
        assertEquals(2, itemCount(since.exportId))

        refusal { exportService.export(a.userId, request(a, baseline = true)) } // nothing new left
        assertEquals(0, exportService.preview(a.userId, request(a)).count)
    }

    @Test
    fun `history is newest first without the file, re-download is byte for byte, another association gets 404`() {
        val a = association()
        val other = association()
        donation(a.campaign, Instant.parse("2026-10-10T10:00:00Z"))

        val first = exportService.export(a.userId, request(a, period = AccountingExportPeriod.ALL))
        val second = exportService.export(a.userId, request(a, period = AccountingExportPeriod.ALL, withProofs = true))

        val history = exportService.history(a.userId)
        assertEquals(listOf(second.exportId, first.exportId), history.map { it.id })
        assertEquals("Cabinet Morel", history[0].formatName)
        assertTrue(Regex("cabinet-morel-\\d{4}-\\d{2}\\.zip").matches(history[0].fileName), history[0].fileName)
        assertEquals(second.content.size.toLong(), history[0].sizeBytes)
        assertFalse(history[1].withProofs)

        assertArrayEquals(first.content, exportService.file(a.userId, first.exportId).content)
        assertArrayEquals(second.content, exportService.file(a.userId, second.exportId).content)
        assertThrows<NotFoundException> { exportService.file(other.userId, first.exportId) }
        assertTrue(exportService.history(other.userId).isEmpty())
    }

    @Test
    fun `proof files are read through the projections into the zip, payouts without file skipped`() {
        val a = association()
        val withFile = payout(a, Instant.parse("2026-10-11T10:00:00Z"))
        val refOnly = payout(a, Instant.parse("2026-10-12T10:00:00Z"))
        jdbcTemplate.update(
            "INSERT INTO payout_proofs (id, payout_id, reference, file_name, content_type, content, size_bytes, created_at, updated_at, updated_by) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, now(), now(), ?)",
            UUID.randomUUID(), withFile.id, "FAC 2026/7", "facture.pdf", "application/pdf", byteArrayOf(37, 80, 68, 70), 4L, a.userId,
        )
        jdbcTemplate.update(
            "INSERT INTO payout_proofs (id, payout_id, reference, created_at, updated_at, updated_by) VALUES (?, ?, ?, now(), now(), ?)",
            UUID.randomUUID(), refOnly.id, "FAC-8", a.userId,
        )

        val file = exportService.export(a.userId, request(a, period = AccountingExportPeriod.ALL, withProofs = true))

        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(file.content)).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entries[it.name] = zip.readAllBytes() }
        }
        assertEquals(listOf(file.fileName.removeSuffix(".zip") + ".csv", "justificatifs/", "justificatifs/FAC_2026_7.pdf"), entries.keys.toList())
        assertArrayEquals(byteArrayOf(37, 80, 68, 70), entries["justificatifs/FAC_2026_7.pdf"])
    }

    @Test
    fun `exports of one association are serialized by the row lock`() {
        val a = association()
        donation(a.campaign, Instant.parse("2026-10-10T10:00:00Z"))
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val holder = pool.submit {
                transactionTemplate.executeWithoutResult {
                    exportRepository.lockAssociationForExport(a.profile.id!!)
                    locked.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }
            assertTrue(locked.await(10, TimeUnit.SECONDS))
            val export = pool.submit<UUID> { exportService.export(a.userId, request(a, period = AccountingExportPeriod.ALL)).exportId }

            Thread.sleep(500)
            assertFalse(export.isDone, "the export waits for the association lock")
            release.countDown()
            holder.get(10, TimeUnit.SECONDS)
            val exportId = export.get(10, TimeUnit.SECONDS)
            assertEquals(1, itemCount(exportId))
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `two simultaneous first exports produce exactly one baseline`() {
        val a = association()
        donation(a.campaign, Instant.parse("2026-10-10T10:00:00Z"))
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = List(2) {
                pool.submit<UUID> {
                    start.await()
                    exportService.export(a.userId, request(a, period = AccountingExportPeriod.ALL)).exportId
                }
            }
            start.countDown()
            futures.forEach { it.get(20, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(listOf(false, true), exportRepository.findHistory(a.profile.id!!).map { it.baseline })
    }

    private fun refusal(block: () -> Unit) {
        assertThrows<org.commonlink.exception.AccountingExportException> { block() }
    }
}
