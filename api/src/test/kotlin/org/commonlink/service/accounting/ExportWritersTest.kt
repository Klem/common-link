package org.commonlink.service.accounting

import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.commonlink.entity.AccountingOperationKind
import org.commonlink.entity.ExportField
import org.commonlink.entity.ExportFileType
import org.commonlink.entity.ExportProfileColumn
import org.commonlink.repository.PayoutProofSummary
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Writers of the custom formats (CSV, TSV, XLSX), cell rendering of every field, file and proof names, and the export
 * archive (accounting-export sprint EXP-5).
 */
class ExportWritersTest {

    private val donationRef = UUID.fromString("00000000-0000-0000-0000-0000000000d1")
    private val payoutRef = UUID.fromString("00000000-0000-0000-0000-0000000000b1")

    private val donation = operation(
        kind = AccountingOperationKind.DONATION, publicRef = donationRef, label = "Don", who = "Zoé \"Zaza\" Martin",
        receipt = "2026-0042", ledgerCode = "7541", accountLabel = "Dons manuels", category = "Dons",
        amount = "1234.5", date = LocalDate.of(2026, 11, 4), paymentDate = LocalDate.of(2026, 11, 12),
    )
    private val payout = operation(
        kind = AccountingOperationKind.PAYOUT, publicRef = payoutRef, label = "=HYPERLINK(\"http://x\")", who = "@Papeterie",
        receipt = null, ledgerCode = "606", accountLabel = null, category = "Non classé",
        amount = "12.05", date = LocalDate.of(2026, 1, 9), proofRef = "-FAC-7",
    )

    private fun operation(
        kind: AccountingOperationKind,
        publicRef: UUID?,
        label: String,
        who: String,
        receipt: String?,
        ledgerCode: String,
        accountLabel: String?,
        category: String,
        amount: String,
        date: LocalDate,
        paymentDate: LocalDate = date,
        proofRef: String? = null,
        id: UUID = UUID.randomUUID(),
    ) = AccountingOperation(
        kind = kind,
        id = id,
        publicRef = publicRef,
        confirmedAt = date.atStartOfDay(AccountingOperationService.ZONE).toInstant(),
        date = date,
        paymentDate = paymentDate,
        label = label,
        who = who,
        receipt = receipt,
        campaignId = UUID.randomUUID(),
        campaignName = "Classe verte; 2026",
        ledgerCode = ledgerCode,
        accountLabel = accountLabel,
        category = category,
        amount = BigDecimal(amount),
        proof = proofRef?.let { PayoutProofSummary(id, null, it, "f.pdf") },
        isNew = true,
    )

    private val allColumns = ExportField.entries.map { ExportProfileColumn(it, it.name) }

    private fun csvText(writer: CsvExportWriter, vararg operations: AccountingOperation): String {
        val file = writer.write(operations.toList(), "cabinet-morel-2026-11").single()
        return String(file.content, Charsets.UTF_8)
    }

    // ── Cell rendering ──────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `every field renders per its KDoc for a receipt and an expense`() {
        fun cell(field: ExportField, op: AccountingOperation) = ExportFieldRenderer.cell(field, op)

        assertEquals(ExportCell.Day(LocalDate.of(2026, 11, 4)), cell(ExportField.date, donation))
        assertEquals(ExportCell.Day(LocalDate.of(2026, 11, 12)), cell(ExportField.paymentDate, donation))
        assertEquals(ExportCell.Day(LocalDate.of(2026, 1, 9)), cell(ExportField.paymentDate, payout))
        assertEquals(ExportCell.Text("Recette"), cell(ExportField.kind, donation))
        assertEquals(ExportCell.Text("Dépense"), cell(ExportField.kind, payout))
        assertEquals(ExportCell.Amount(BigDecimal("1234.5")), cell(ExportField.amount, donation))
        assertEquals(ExportCell.Amount(BigDecimal("-12.05")), cell(ExportField.amount, payout))
        assertEquals(ExportCell.Amount(BigDecimal("1234.5")), cell(ExportField.inAmt, donation))
        assertEquals(ExportCell.Empty, cell(ExportField.inAmt, payout))
        assertEquals(ExportCell.Empty, cell(ExportField.outAmt, donation))
        assertEquals(ExportCell.Amount(BigDecimal("12.05")), cell(ExportField.outAmt, payout))
        assertEquals(ExportCell.Text("2026-0042"), cell(ExportField.receipt, donation))
        assertEquals(ExportCell.Empty, cell(ExportField.receipt, payout))
        assertEquals(ExportCell.Text("Dons manuels"), cell(ExportField.accountLabel, donation))
        assertEquals(ExportCell.Empty, cell(ExportField.accountLabel, payout))
        assertEquals(ExportCell.Empty, cell(ExportField.ref, donation))
        assertEquals(ExportCell.Text("-FAC-7"), cell(ExportField.ref, payout))
        assertEquals(ExportCell.Text(donationRef.toString()), cell(ExportField.id, donation))
        assertEquals(ExportCell.Empty, cell(ExportField.id, donation.copy(publicRef = null)))
        assertEquals(ExportCell.Text("606"), cell(ExportField.code, payout))
        assertEquals(ExportCell.Text("Non classé"), cell(ExportField.cat, payout))
        assertEquals(ExportCell.Text("Classe verte; 2026"), cell(ExportField.camp, payout))
    }

    // ── CSV / TSV ───────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `CSV starts with a BOM, quotes every field, ends every line with CRLF`() {
        val writer = CsvExportWriter(ExportFileType.CSV, ";", listOf(ExportProfileColumn(ExportField.date, "Date"), ExportProfileColumn(ExportField.who, "Qui")))
        val file = writer.write(listOf(donation), "cabinet-morel-2026-11").single()

        assertEquals("cabinet-morel-2026-11.csv", file.name)
        assertEquals("text/csv;charset=UTF-8", file.contentType)
        assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), file.content.copyOfRange(0, 3))
        assertEquals("﻿\"Date\";\"Qui\"\r\n\"04/11/2026\";\"Zoé \"\"Zaza\"\" Martin\"\r\n", String(file.content, Charsets.UTF_8))
    }

    @Test
    fun `CSV with a comma separator keeps separators inside quoted values`() {
        val writer = CsvExportWriter(ExportFileType.CSV, ",", listOf(ExportProfileColumn(ExportField.camp, "Campagne"), ExportProfileColumn(ExportField.inAmt, "Crédit")))
        assertEquals("﻿\"Campagne\",\"Crédit\"\r\n\"Classe verte; 2026\",\"1234,50\"\r\n", csvText(writer, donation))
    }

    @Test
    fun `CSV amounts are text with a decimal comma and no thousands separator, negative for amount of an expense`() {
        val writer = CsvExportWriter(
            ExportFileType.CSV, ";",
            listOf(ExportProfileColumn(ExportField.amount, "M"), ExportProfileColumn(ExportField.inAmt, "C"), ExportProfileColumn(ExportField.outAmt, "D")),
        )
        val lines = csvText(writer, donation, payout).split("\r\n")
        assertEquals("\"1234,50\";\"1234,50\";\"\"", lines[1])
        // The negative amount is rendered by the writer: never prefixed by the formula guard.
        assertEquals("\"-12,05\";\"\";\"12,05\"", lines[2])
    }

    @Test
    fun `CSV text cells starting with a formula trigger are prefixed with a quote, headers included`() {
        val writer = CsvExportWriter(
            ExportFileType.CSV, ";",
            listOf(
                ExportProfileColumn(ExportField.label, "=Libellé"),
                ExportProfileColumn(ExportField.who, "Qui"),
                ExportProfileColumn(ExportField.ref, "+Réf"),
                ExportProfileColumn(ExportField.date, "Date"),
            ),
        )
        val lines = csvText(writer, payout).split("\r\n")
        assertEquals("﻿\"'=Libellé\";\"Qui\";\"'+Réf\";\"Date\"", lines[0])
        assertEquals("\"'=HYPERLINK(\"\"http://x\"\")\";\"'@Papeterie\";\"'-FAC-7\";\"09/01/2026\"", lines[1])
    }

    @Test
    fun `formula guard covers tab and carriage return and leaves plain text alone`() {
        assertEquals("'\tx", CsvExportWriter.neutralize("\tx"))
        assertEquals("'\rx", CsvExportWriter.neutralize("\rx"))
        assertEquals("'-x", CsvExportWriter.neutralize("-x"))
        assertEquals("Don", CsvExportWriter.neutralize("Don"))
        assertEquals("", CsvExportWriter.neutralize(""))
    }

    @Test
    fun `TSV uses tabs, the same quoting, BOM and CRLF`() {
        val writer = CsvExportWriter(ExportFileType.TSV, null, listOf(ExportProfileColumn(ExportField.label, "Libellé"), ExportProfileColumn(ExportField.amount, "Montant")))
        val file = writer.write(listOf(donation), "x-2026-11").single()
        assertEquals("x-2026-11.tsv", file.name)
        assertEquals("text/tab-separated-values;charset=UTF-8", file.contentType)
        assertEquals("﻿\"Libellé\"\t\"Montant\"\r\n\"Don\"\t\"1234,50\"\r\n", String(file.content, Charsets.UTF_8))
    }

    @Test
    fun `every field has a CSV column in the full template`() {
        val lines = csvText(CsvExportWriter(ExportFileType.CSV, ";", allColumns), donation, payout).split("\r\n")
        assertEquals(4, lines.size) // header, 2 rows, trailing empty string after the final CRLF
        assertEquals("", lines[3])
        assertEquals(ExportField.entries.size, lines[1].split("\";\"").size)
    }

    // ── XLSX ────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `XLSX has one sheet, a header row and typed cells, never formulas`() {
        val file = XlsxExportWriter(allColumns).write(listOf(donation, payout), "complet-2026-11").single()
        assertEquals("complet-2026-11.xlsx", file.name)
        assertEquals(ExportContentTypes.XLSX, file.contentType)

        XSSFWorkbook(ByteArrayInputStream(file.content)).use { workbook ->
            assertEquals(1, workbook.numberOfSheets)
            val sheet = workbook.getSheetAt(0)
            assertEquals(2, sheet.lastRowNum)
            fun col(field: ExportField) = ExportField.entries.indexOf(field)
            val header = sheet.getRow(0)
            assertEquals("date", header.getCell(0).stringCellValue)
            assertTrue(workbook.getFontAt(header.getCell(0).cellStyle.fontIndex).bold)

            val receipt = sheet.getRow(1)
            val date = receipt.getCell(col(ExportField.date))
            assertEquals(CellType.NUMERIC, date.cellType)
            assertTrue(DateUtil.isCellDateFormatted(date))
            assertEquals(LocalDate.of(2026, 11, 4), date.localDateTimeCellValue.toLocalDate())
            assertEquals("dd/mm/yyyy", date.cellStyle.dataFormatString)
            val paymentDate = receipt.getCell(col(ExportField.paymentDate))
            assertTrue(DateUtil.isCellDateFormatted(paymentDate))
            assertEquals(LocalDate.of(2026, 11, 12), paymentDate.localDateTimeCellValue.toLocalDate())
            val amount = receipt.getCell(col(ExportField.amount))
            assertEquals(CellType.NUMERIC, amount.cellType)
            assertEquals(1234.5, amount.numericCellValue)
            assertEquals("#,##0.00", amount.cellStyle.dataFormatString)
            assertNull(receipt.getCell(col(ExportField.outAmt)), "empty value → no cell")
            assertEquals(CellType.STRING, receipt.getCell(col(ExportField.code)).cellType)
            assertEquals("7541", receipt.getCell(col(ExportField.code)).stringCellValue)

            val expense = sheet.getRow(2)
            assertEquals(-12.05, expense.getCell(col(ExportField.amount)).numericCellValue)
            val label = expense.getCell(col(ExportField.label))
            assertEquals(CellType.STRING, label.cellType, "text starting with = stays a string cell")
            assertEquals("=HYPERLINK(\"http://x\")", label.stringCellValue, "no quote prefix in XLSX")
            sheet.forEach { row -> row.forEach { assertFalse(it.cellType == CellType.FORMULA) } }
        }
    }

    // ── Order ───────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `export order is day ascending, then operation number, operations without one last`() {
        val day = LocalDate.of(2026, 3, 1)
        val a = donation.copy(date = day, publicRef = UUID.fromString("00000000-0000-0000-0000-00000000000a"))
        val b = payout.copy(date = day, publicRef = UUID.fromString("00000000-0000-0000-0000-00000000000b"))
        val none = payout.copy(date = day, publicRef = null)
        val earlier = donation.copy(date = day.minusDays(1), publicRef = null)
        assertEquals(listOf(earlier, a, b, none), listOf(none, b, a, earlier).sortedWith(ExportOrder))
    }

    // ── Names ───────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `slug is ASCII lower case with accents stripped`() {
        assertEquals("cabinet-morel", ExportFileNames.slug("Cabinet Morel"))
        assertEquals("basicompta", ExportFileNames.slug("BasiCompta"))
        assertEquals("expert-comptable-oeuvre-2", ExportFileNames.slug("  Expert-comptable — Œuvre #2 "))
        assertEquals("export", ExportFileNames.slug("🧾 !!"))
        assertEquals(ExportFileNames.MAX_SLUG_LENGTH, ExportFileNames.slug("a".repeat(200)).length)
        assertEquals("cabinet-morel-2026-01", ExportFileNames.baseName("Cabinet Morel", LocalDate.of(2026, 1, 31)))
    }

    @Test
    fun `proof names are sanitized, fall back to the public reference then the id, and are deduplicated case-insensitively`() {
        val namer = ProofFileNamer()
        val ref = UUID.fromString("00000000-0000-0000-0000-000000000123")
        val id = UUID.fromString("00000000-0000-0000-0000-000000000456")

        assertEquals("FAC-2026-001.pdf", namer.name("FAC-2026-001", ref, id, "facture.PDF", "application/pdf"))
        assertEquals("fac-2026-001-2.pdf", namer.name("fac-2026-001", ref, id, "x.pdf", null))
        assertEquals("FAC-2026-001-3.pdf", namer.name("FAC-2026-001", ref, id, "x.pdf", null))
        assertEquals("Facture_n_12_2026.png", namer.name("Facture n°12/2026", ref, id, null, "image/png"))
        assertEquals("etc_passwd.jpg", namer.name("../../etc/passwd", ref, id, "scan.jpeg.exe/", "image/jpeg"))
        assertEquals("$ref.pdf", namer.name(null, ref, id, "a.pdf", null))
        assertEquals("$ref-2.pdf", namer.name("  ///  ", ref, id, "a.pdf", null))
        assertEquals("$id.bin", namer.name(null, null, id, null, null))
        assertEquals("CON_.pdf", namer.name("CON", ref, id, "a.pdf", null))
        assertEquals("Ecole.pdf", namer.name(".École", ref, id, "a.pdf", null))
        assertEquals(ProofFileNamer.MAX_STEM_LENGTH + 4, namer.name("x".repeat(300), ref, id, "a.pdf", null).length)
    }

    @Test
    fun `zip puts the files at the root and the proofs in justificatifs, the folder even when empty`() {
        val at = Instant.parse("2026-11-28T10:00:00Z")
        val empty = ExportZipBuilder(at).apply {
            addRootFile("a-2026-11.csv", byteArrayOf(1))
            addProofsFolder()
        }.finish()
        assertEquals(listOf("a-2026-11.csv", "justificatifs/"), entries(empty).keys.toList())

        val full = ExportZipBuilder(at).apply {
            addRootFile("a-2026-11.csv", byteArrayOf(1, 2))
            addProofsFolder()
            addProof("Écolé.pdf", byteArrayOf(3))
        }.finish()
        val read = entries(full)
        assertEquals(listOf("a-2026-11.csv", "justificatifs/", "justificatifs/Écolé.pdf"), read.keys.toList())
        assertArrayEquals(byteArrayOf(3), read["justificatifs/Écolé.pdf"])
    }

    /** Entries of [zip] in order, name → content. */
    private fun entries(zip: ByteArray): LinkedHashMap<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            generateSequence { input.nextEntry }.forEach { out[it.name] = input.readAllBytes() }
        }
        return out
    }
}
