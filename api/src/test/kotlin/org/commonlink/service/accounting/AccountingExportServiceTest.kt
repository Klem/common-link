package org.commonlink.service.accounting

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import jakarta.persistence.EntityManager
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.commonlink.entity.AccountingExport
import org.commonlink.entity.AccountingExportOperationType
import org.commonlink.entity.AccountingExportPeriod
import org.commonlink.entity.AccountingExportProfile
import org.commonlink.entity.AccountingOperationKind
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.Campaign
import org.commonlink.entity.ExportField
import org.commonlink.entity.ExportFileType
import org.commonlink.entity.ExportProfileColumn
import org.commonlink.exception.AccountingExportErrorCode
import org.commonlink.exception.AccountingExportException
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AccountingExportItemRepository
import org.commonlink.repository.AccountingExportProfileRepository
import org.commonlink.repository.AccountingExportRepository
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.PayoutProofFileContent
import org.commonlink.repository.PayoutProofFileInfo
import org.commonlink.repository.PayoutProofRepository
import org.commonlink.repository.PayoutProofSummary
import org.commonlink.repository.StoredExportFile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * [AccountingExportService] on mocked repositories: period bounds, selection, baseline rule, format resolution (404),
 * 0 operations, BasiCompta files and split (preview agrees), packaging with proofs, size bound, history row and items. The real-database behaviour (the
 * « new » flags after a baseline, the lock, the projections) is covered by `AccountingExportRepositoryTest`.
 */
class AccountingExportServiceTest {

    private val operationService = mockk<AccountingOperationService>()
    private val exportRepository = mockk<AccountingExportRepository>()
    private val itemRepository = mockk<AccountingExportItemRepository>(relaxUnitFun = true)
    private val profileRepository = mockk<AccountingExportProfileRepository>()
    private val proofRepository = mockk<PayoutProofRepository>()
    private val campaignRepository = mockk<CampaignRepository>()
    private val associationProfileRepository = mockk<AssociationProfileRepository>()
    private val entityManager = mockk<EntityManager>(relaxUnitFun = true)
    private val service = AccountingExportService(
        operationService, exportRepository, itemRepository, profileRepository, proofRepository, campaignRepository,
        associationProfileRepository, entityManager,
    ).also {
        // 2026-11-30 23:30 UTC = 1 December 00:30 in Paris: « today » and the file month are Paris-based.
        it.clock = Clock.fixed(Instant.parse("2026-11-30T23:30:00Z"), ZoneOffset.UTC)
    }

    private val userId = UUID.randomUUID()
    private val associationId = UUID.randomUUID()
    private val campaignId = UUID.randomUUID()
    private var hasExports = true
    private var operations = listOf<AccountingOperation>()
    private val persisted = slot<AccountingExport>()

    private val csvProfile = AccountingExportProfile(
        associationId = associationId,
        name = "Cabinet Morel",
        fileType = ExportFileType.CSV,
        separator = ";",
        columns = listOf(ExportProfileColumn(ExportField.date, "Date"), ExportProfileColumn(ExportField.amount, "Montant")),
        createdAt = Instant.EPOCH,
        updatedAt = Instant.EPOCH,
    )

    @BeforeEach
    fun setUp() {
        val profile = mockk<AssociationProfile> { every { id } returns associationId }
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(profile)
        every { exportRepository.lockAssociationForExport(associationId) } returns associationId
        every { exportRepository.existsByAssociationId(associationId) } answers { hasExports }
        every { operationService.loadOperations(associationId, any(), any(), any()) } answers { operations }
        every { profileRepository.findByIdAndAssociationId(csvProfile.id, associationId) } returns Optional.of(csvProfile)
        every { profileRepository.findByIdAndAssociationId(neq(csvProfile.id), associationId) } returns Optional.empty()
        val campaign = mockk<Campaign> { every { name } returns "Classe verte" }
        every { campaignRepository.findByIdAndAssociationId(campaignId, associationId) } returns Optional.of(campaign)
        every { campaignRepository.findByIdAndAssociationId(neq(campaignId), associationId) } returns Optional.empty()
        every { entityManager.persist(capture(persisted)) } returns Unit
    }

    private fun op(
        kind: AccountingOperationKind,
        day: LocalDate,
        isNew: Boolean = true,
        amount: String = "10.00",
        proof: String? = null,
        proofFile: String? = null,
        publicRef: UUID? = UUID.randomUUID(),
    ): AccountingOperation {
        val id = UUID.randomUUID()
        return AccountingOperation(
            kind = kind, id = id, publicRef = publicRef,
            confirmedAt = day.atStartOfDay(AccountingOperationService.ZONE).toInstant(), date = day, paymentDate = day,
            label = if (kind == AccountingOperationKind.DONATION) "Don" else "Fournitures", who = "X", receipt = null,
            campaignId = campaignId, campaignName = "Classe verte", ledgerCode = "606", accountLabel = null,
            category = "Non classé", amount = BigDecimal(amount),
            proof = if (proof != null || proofFile != null) PayoutProofSummary(id, null, proof, proofFile) else null,
            isNew = isNew,
        )
    }

    private fun request(
        format: String = csvProfile.id.toString(),
        type: AccountingExportOperationType = AccountingExportOperationType.BOTH,
        campaignId: UUID? = null,
        period: AccountingExportPeriod = AccountingExportPeriod.SINCE,
        from: LocalDate? = null,
        to: LocalDate? = null,
        withProofs: Boolean = false,
        baseline: Boolean = false,
    ) = AccountingExportRequest(format, type, campaignId, period, from, to, withProofs, baseline)

    private fun refusal(code: AccountingExportErrorCode, block: () -> Unit) {
        val ex = assertThrows<AccountingExportException> { block() }
        assertEquals(code, ex.code)
    }

    // ── Baseline ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `first export is a baseline whatever the settings and the flag`() {
        hasExports = false
        operations = listOf(op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2)))

        service.export(userId, request(type = AccountingExportOperationType.IN, campaignId = campaignId, period = AccountingExportPeriod.ALL))

        assertTrue(persisted.captured.baseline)
    }

    @Test
    fun `baseline accepted for since, both directions, every campaign, and its items are recorded`() {
        val a = op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2))
        val b = op(AccountingOperationKind.PAYOUT, LocalDate.of(2026, 11, 1))
        operations = listOf(a, b)
        val items = slot<Collection<Pair<AccountingOperationKind, UUID>>>()
        every { itemRepository.insertItems(any(), capture(items)) } returns Unit

        val file = service.export(userId, request(baseline = true))

        assertTrue(persisted.captured.baseline)
        assertEquals(file.exportId, persisted.captured.id)
        assertEquals(listOf(b.kind to b.id, a.kind to a.id), items.captured.toList())
        verifyOrder {
            exportRepository.lockAssociationForExport(associationId)
            exportRepository.existsByAssociationId(associationId)
            operationService.loadOperations(associationId, null, null, null)
            entityManager.persist(any())
            entityManager.flush()
            itemRepository.insertItems(persisted.captured.id, any())
        }
    }

    @Test
    fun `items are recorded for a non-baseline export too, without making it a baseline`() {
        operations = listOf(op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2)))
        service.export(userId, request(period = AccountingExportPeriod.ALL))
        assertFalse(persisted.captured.baseline)
        verify { itemRepository.insertItems(persisted.captured.id, match { it.size == 1 }) }
    }

    @Test
    fun `baseline refused after the first export unless since, both directions, every campaign`() {
        operations = listOf(op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2)))
        val code = AccountingExportErrorCode.EXPORT_BASELINE_NOT_ALLOWED
        refusal(code) { service.export(userId, request(baseline = true, period = AccountingExportPeriod.ALL)) }
        refusal(code) { service.export(userId, request(baseline = true, type = AccountingExportOperationType.IN)) }
        refusal(code) { service.export(userId, request(baseline = true, type = AccountingExportOperationType.OUT)) }
        refusal(code) { service.export(userId, request(baseline = true, campaignId = campaignId)) }
        refusal(code) { service.preview(userId, request(baseline = true, period = AccountingExportPeriod.YEAR)) }
        verify(exactly = 0) { entityManager.persist(any()) }
    }

    // ── Selection ───────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `SINCE keeps only new operations, type filters directions, rows in export order`() {
        val oldIn = op(AccountingOperationKind.DONATION, LocalDate.of(2026, 10, 1), isNew = false)
        val newIn = op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 5), amount = "5.00")
        val newIn2 = op(AccountingOperationKind.DONATION, LocalDate.of(2026, 9, 5), amount = "7.00")
        val newOut = op(AccountingOperationKind.PAYOUT, LocalDate.of(2026, 11, 6))
        operations = listOf(oldIn, newOut, newIn, newIn2)

        val file = service.export(userId, request(type = AccountingExportOperationType.IN))

        assertEquals(2, file.operationCount)
        val lines = String(file.content, Charsets.UTF_8).split("\r\n")
        assertEquals("\"05/09/2026\";\"7,00\"", lines[1])
        assertEquals("\"05/11/2026\";\"5,00\"", lines[2])
    }

    @Test
    fun `periods resolve to Europe-Paris calendar bounds, stored in the history`() {
        operations = listOf(op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2)))

        // Paris « today » is 2026-12-01: last month is November, the year is 2026.
        service.export(userId, request(period = AccountingExportPeriod.LAST_MONTH))
        verify { operationService.loadOperations(associationId, null, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)) }
        assertEquals(LocalDate.of(2026, 11, 1), persisted.captured.periodFrom)
        assertEquals(LocalDate.of(2026, 11, 30), persisted.captured.periodTo)

        service.export(userId, request(period = AccountingExportPeriod.YEAR))
        verify { operationService.loadOperations(associationId, null, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)) }

        service.export(
            userId,
            request(period = AccountingExportPeriod.CUSTOM, from = LocalDate.of(2026, 9, 1), to = LocalDate.of(2026, 9, 1), campaignId = campaignId),
        )
        verify { operationService.loadOperations(associationId, campaignId, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 1)) }
        assertEquals("Classe verte", persisted.captured.campaignName)

        // Dates sent with another period are ignored.
        service.export(userId, request(period = AccountingExportPeriod.ALL, from = LocalDate.of(2026, 9, 1), to = LocalDate.of(2026, 9, 2)))
        verify { operationService.loadOperations(associationId, null, null, null) }
        assertNull(persisted.captured.periodFrom)
    }

    @Test
    fun `custom period needs both bounds in order`() {
        refusal(AccountingExportErrorCode.EXPORT_PERIOD_DATES_REQUIRED) {
            service.export(userId, request(period = AccountingExportPeriod.CUSTOM, from = LocalDate.of(2026, 1, 1)))
        }
        refusal(AccountingExportErrorCode.EXPORT_PERIOD_DATES_REQUIRED) {
            service.preview(userId, request(period = AccountingExportPeriod.CUSTOM, to = LocalDate.of(2026, 1, 1)))
        }
        refusal(AccountingExportErrorCode.EXPORT_PERIOD_DATES_INVERTED) {
            service.export(userId, request(period = AccountingExportPeriod.CUSTOM, from = LocalDate.of(2026, 1, 2), to = LocalDate.of(2026, 1, 1)))
        }
    }

    @Test
    fun `zero operations is a 422 on export and a zero count on preview`() {
        operations = listOf(op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2), isNew = false))
        refusal(AccountingExportErrorCode.EXPORT_NO_OPERATIONS) { service.export(userId, request()) }
        assertEquals(AccountingExportPreview(0, 0), service.preview(userId, request()))
        assertEquals(AccountingExportPreview(0, 0), service.preview(userId, request(format = "basicompta")))
        verify(exactly = 0) { entityManager.persist(any()) }
    }

    // ── Formats ─────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `BasiCompta export is a bare xlsx for one file, its history row copies the format`() {
        val later = op(AccountingOperationKind.PAYOUT, LocalDate.of(2026, 11, 3), amount = "12.30")
        val earlier = op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2), amount = "25.00")
        operations = listOf(later, earlier)

        val file = service.export(userId, request(format = "BasiCompta", period = AccountingExportPeriod.ALL))

        assertEquals("basicompta-2026-12.xlsx", file.fileName)
        assertEquals(ExportContentTypes.XLSX, file.contentType)
        assertEquals(2, file.operationCount)
        val export = persisted.captured
        assertEquals("basicompta", export.formatKey)
        assertEquals("BasiCompta", export.formatName)
        assertEquals(ExportFileType.XLSX, export.fileType)
        assertEquals(2, export.operationCount)
        assertEquals(file.fileName, export.fileName)
        assertSame(file.content, export.content)
        assertEquals(file.content.size.toLong(), export.sizeBytes)
        // Rows in export order (day ascending), signed amounts; columns: date, payment date, label, amount.
        XSSFWorkbook(ByteArrayInputStream(file.content)).use { workbook ->
            val sheet = workbook.getSheetAt(0)
            assertEquals("Don · X · Classe verte", sheet.getRow(1).getCell(2).stringCellValue)
            assertEquals(25.0, sheet.getRow(1).getCell(3).numericCellValue)
            assertEquals("Fournitures · X · Classe verte", sheet.getRow(2).getCell(2).stringCellValue)
            assertEquals(-12.3, sheet.getRow(2).getCell(3).numericCellValue)
        }
    }

    @Test
    fun `BasiCompta preview fileCount equals the files the export produces`() {
        val expected = mapOf(0 to 0, 1 to 1, 898 to 1, 899 to 2, 1796 to 2, 1797 to 3)
        expected.forEach { (n, fileCount) ->
            // Days descending: the export must reorder them, across parts.
            operations = List(n) { op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 30).minusDays((it / 100).toLong())) }
            val preview = service.preview(userId, request(format = "basicompta", period = AccountingExportPeriod.ALL))
            assertEquals(AccountingExportPreview(n, fileCount), preview, "preview of $n operations")
            if (n == 0) {
                refusal(AccountingExportErrorCode.EXPORT_NO_OPERATIONS) {
                    service.export(userId, request(format = "basicompta", period = AccountingExportPeriod.ALL))
                }
                return@forEach
            }

            val file = service.export(userId, request(format = "basicompta", period = AccountingExportPeriod.ALL))

            val parts = if (fileCount == 1) {
                assertEquals("basicompta-2026-12.xlsx", file.fileName)
                listOf(file.content)
            } else {
                assertEquals("basicompta-2026-12.zip", file.fileName)
                assertEquals(ExportContentTypes.ZIP, file.contentType)
                val entries = unzip(file.content)
                assertEquals((1..fileCount).map { "basicompta-2026-12-partie-$it-sur-$fileCount.xlsx" }, entries.keys.toList())
                entries.values.toList()
            }
            assertEquals(preview.fileCount, parts.size, "files of $n operations")
            val days = parts.flatMap { bytes ->
                XSSFWorkbook(ByteArrayInputStream(bytes)).use { workbook ->
                    val sheet = workbook.getSheetAt(0)
                    (1..sheet.lastRowNum).map { sheet.getRow(it).getCell(0).localDateTimeCellValue.toLocalDate() }
                }
            }
            assertEquals(n, days.size)
            assertEquals(days.sorted(), days, "rows of $n operations in day order across parts")
            assertEquals(n, persisted.captured.operationCount)
            assertSame(file.content, persisted.captured.content)
        }
    }

    @Test
    fun `BasiCompta with proofs is a zip of the part or parts plus the proofs folder`() {
        operations = listOf(op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2)))
        val single = service.export(userId, request(format = "basicompta", period = AccountingExportPeriod.ALL, withProofs = true))
        assertEquals("basicompta-2026-12.zip", single.fileName)
        assertEquals(listOf("basicompta-2026-12.xlsx", "justificatifs/"), unzip(single.content).keys.toList())
        assertEquals(1, service.preview(userId, request(format = "basicompta", withProofs = true)).fileCount)

        operations = List(899) { op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2)) }
        val split = service.export(userId, request(format = "basicompta", period = AccountingExportPeriod.ALL, withProofs = true))
        assertEquals("basicompta-2026-12.zip", split.fileName)
        assertEquals(
            listOf("basicompta-2026-12-partie-1-sur-2.xlsx", "basicompta-2026-12-partie-2-sur-2.xlsx", "justificatifs/"),
            unzip(split.content).keys.toList(),
        )
        assertTrue(persisted.captured.withProofs)
        assertEquals(ExportFileType.XLSX, persisted.captured.fileType)
    }

    @Test
    fun `unknown or foreign profile and foreign campaign answer 404, a malformed format 400`() {
        operations = listOf(op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2)))
        assertThrows<NotFoundException> { service.export(userId, request(format = UUID.randomUUID().toString())) }
        assertThrows<NotFoundException> { service.preview(userId, request(campaignId = UUID.randomUUID())) }
        assertThrows<IllegalArgumentException> { service.preview(userId, request(format = "excel")) }
    }

    @Test
    fun `history row copies the format and settings, file named after the format and the Paris month`() {
        operations = listOf(op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 2)))

        val file = service.export(userId, request(period = AccountingExportPeriod.ALL, type = AccountingExportOperationType.BOTH))

        val export = persisted.captured
        assertEquals("cabinet-morel-2026-12.csv", file.fileName)
        assertEquals("text/csv;charset=UTF-8", file.contentType)
        assertEquals(associationId, export.associationId)
        assertEquals(userId, export.createdBy)
        assertEquals(Instant.parse("2026-11-30T23:30:00Z"), export.createdAt)
        assertEquals(csvProfile.id.toString(), export.formatKey)
        assertEquals("Cabinet Morel", export.formatName)
        assertEquals(ExportFileType.CSV, export.fileType)
        assertEquals(AccountingExportPeriod.ALL, export.period)
        assertEquals(1, export.operationCount)
        assertEquals(file.fileName, export.fileName)
        assertSame(file.content, export.content)
        assertEquals(file.content.size.toLong(), export.sizeBytes)
        assertFalse(export.withProofs)
    }

    // ── Proofs ──────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `proofs go into a zip, named by reference, public reference or id, deduplicated, payouts without file skipped`() {
        val ref = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
        val p1 = op(AccountingOperationKind.PAYOUT, LocalDate.of(2026, 11, 1), proof = "FAC/1", proofFile = "a.pdf")
        val p2 = op(AccountingOperationKind.PAYOUT, LocalDate.of(2026, 11, 2), proof = "fac_1", proofFile = "b.PDF")
        val p3 = op(AccountingOperationKind.PAYOUT, LocalDate.of(2026, 11, 3), proof = null, proofFile = "c", publicRef = ref)
        val noFile = op(AccountingOperationKind.PAYOUT, LocalDate.of(2026, 11, 4), proof = "FAC-9")
        val gift = op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 5))
        operations = listOf(gift, noFile, p3, p2, p1)
        every { proofRepository.findFileInfoByPayoutIdIn(listOf(p1.id, p2.id, p3.id)) } returns listOf(
            PayoutProofFileInfo(p3.id, "c", "application/pdf", 3),
            PayoutProofFileInfo(p1.id, "a.pdf", "application/pdf", 1),
            PayoutProofFileInfo(p2.id, "b.PDF", "application/pdf", 2),
        )
        every { proofRepository.findFileContentByPayoutIdIn(listOf(p1.id, p2.id, p3.id)) } returns listOf(
            PayoutProofFileContent(p2.id, byteArrayOf(2, 2)),
            PayoutProofFileContent(p1.id, byteArrayOf(1)),
            PayoutProofFileContent(p3.id, byteArrayOf(3, 3, 3)),
        )

        val file = service.export(userId, request(period = AccountingExportPeriod.ALL, withProofs = true))

        assertEquals("cabinet-morel-2026-12.zip", file.fileName)
        assertEquals("application/zip", file.contentType)
        val entries = unzip(file.content)
        assertEquals(
            listOf("cabinet-morel-2026-12.csv", "justificatifs/", "justificatifs/FAC_1.pdf", "justificatifs/fac_1-2.pdf", "justificatifs/$ref.pdf"),
            entries.keys.toList(),
        )
        assertArrayEquals(byteArrayOf(2, 2), entries["justificatifs/fac_1-2.pdf"])
        assertEquals(5, file.operationCount)
        assertTrue(persisted.captured.withProofs)
        assertSame(file.content, persisted.captured.content)
        verify(exactly = 0) { proofRepository.findFileContentByPayoutIdIn(match { noFile.id in it }) }
    }

    @Test
    fun `proofs requested without any proof file still give a zip with an empty folder`() {
        operations = listOf(op(AccountingOperationKind.DONATION, LocalDate.of(2026, 11, 5)))
        val file = service.export(userId, request(period = AccountingExportPeriod.ALL, withProofs = true))
        assertEquals(listOf("cabinet-morel-2026-12.csv", "justificatifs/"), unzip(file.content).keys.toList())
        verify(exactly = 0) { proofRepository.findFileInfoByPayoutIdIn(any()) }
    }

    @Test
    fun `proofs above the size bound are refused before any content is read, in preview too`() {
        val p1 = op(AccountingOperationKind.PAYOUT, LocalDate.of(2026, 11, 1), proof = "A", proofFile = "a.pdf")
        val p2 = op(AccountingOperationKind.PAYOUT, LocalDate.of(2026, 11, 2), proof = "B", proofFile = "b.pdf")
        operations = listOf(p1, p2)
        every { proofRepository.findFileInfoByPayoutIdIn(any()) } returns listOf(
            PayoutProofFileInfo(p1.id, "a.pdf", "application/pdf", AccountingExportService.MAX_PROOFS_BYTES),
            PayoutProofFileInfo(p2.id, "b.pdf", "application/pdf", 1),
        )
        refusal(AccountingExportErrorCode.EXPORT_PROOFS_TOO_LARGE) { service.export(userId, request(withProofs = true)) }
        refusal(AccountingExportErrorCode.EXPORT_PROOFS_TOO_LARGE) { service.preview(userId, request(withProofs = true)) }
        assertEquals(AccountingExportPreview(2, 1), service.preview(userId, request(withProofs = false)))
        verify(exactly = 0) { proofRepository.findFileContentByPayoutIdIn(any()) }
    }

    // ── History and re-download ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `re-download returns the stored bytes, another association's export is a 404`() {
        val id = UUID.randomUUID()
        val bytes = byteArrayOf(9, 8, 7)
        every { exportRepository.findFile(id, associationId) } returns StoredExportFile(id, "a-2026-11.csv", "text/csv;charset=UTF-8", 4, bytes)
        every { exportRepository.findFile(neq(id), associationId) } returns null

        val file = service.file(userId, id)
        assertSame(bytes, file.content)
        assertEquals(4, file.operationCount)
        assertThrows<NotFoundException> { service.file(userId, UUID.randomUUID()) }
    }

    @Test
    fun `history is the repository's newest-first projection`() {
        every { exportRepository.findHistory(associationId) } returns emptyList()
        assertEquals(emptyList<Any>(), service.history(userId))
        verify { exportRepository.findHistory(associationId) }
    }

    /** Entries of [zip] in order, name → content. */
    private fun unzip(zip: ByteArray): LinkedHashMap<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            generateSequence { input.nextEntry }.forEach { out[it.name] = input.readAllBytes() }
        }
        return out
    }
}
