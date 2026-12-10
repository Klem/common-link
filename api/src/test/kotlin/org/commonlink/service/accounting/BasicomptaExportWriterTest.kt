package org.commonlink.service.accounting

import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.commonlink.entity.AccountingOperationKind
import org.commonlink.entity.ExportFileType
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * [BasicomptaExportWriter] (accounting-export sprint EXP-6, §0.6): the vendor sample's headers byte for byte plus
 * « Date de paiement » (BasiCompta, December 2026), typed cells, the two dates side by side, signed amounts, composed labels without any empty cell, no formula, no total row, and the split into files
 * of at most 898 operations agreeing with [BasiComptaFormat.fileCount].
 */
class BasicomptaExportWriterTest {

    private val baseName = "basicompta-2026-12"

    private fun operation(
        kind: AccountingOperationKind = AccountingOperationKind.DONATION,
        date: LocalDate = LocalDate.of(2026, 11, 4),
        paymentDate: LocalDate = date.plusDays(3),
        label: String = if (kind == AccountingOperationKind.DONATION) AccountingOperation.DONATION_LABEL else "Fournitures",
        who: String = "Zoé Martin",
        campaignName: String = "Classe verte",
        amount: String = "10.00",
    ) = AccountingOperation(
        kind = kind,
        id = UUID.randomUUID(),
        publicRef = UUID.randomUUID(),
        confirmedAt = date.atStartOfDay(AccountingOperationService.ZONE).toInstant(),
        date = date,
        paymentDate = paymentDate,
        label = label,
        who = who,
        receipt = null,
        campaignId = UUID.randomUUID(),
        campaignName = campaignName,
        ledgerCode = "606",
        accountLabel = null,
        category = "Non classé",
        amount = BigDecimal(amount),
        proof = null,
        isNew = true,
    )

    /**
     * [n] operations mixing every edge case of the label: anonymous donor, payout with an empty label, blank payee,
     * empty campaign name, a label looking like a formula; days ascending so that parts can be checked in order.
     */
    private fun mixed(n: Int): List<AccountingOperation> = List(n) { i ->
        val date = LocalDate.of(2026, 1, 1).plusDays((i / 10).toLong())
        when (i % 5) {
            0 -> operation(date = date, who = "Anonyme", amount = "25.50")
            1 -> operation(kind = AccountingOperationKind.PAYOUT, date = date, label = "", who = "Papeterie", amount = "12.30")
            2 -> operation(kind = AccountingOperationKind.PAYOUT, date = date, who = "   ", campaignName = "", amount = "7")
            3 -> operation(date = date, who = "", campaignName = " ", amount = "0.01")
            else -> operation(kind = AccountingOperationKind.PAYOUT, date = date, label = "=SUM(A1:A2)", amount = "99.99")
        }
    }

    private fun open(bytes: ByteArray): XSSFWorkbook = XSSFWorkbook(ByteArrayInputStream(bytes))

    /** Whether [cell] exists, is not blank and holds a non-blank value. */
    private fun filled(cell: Cell?): Boolean = cell != null && when (cell.cellType) {
        CellType.STRING -> cell.stringCellValue.isNotBlank()
        CellType.NUMERIC -> true
        else -> false
    }

    // ── Headers and cells ──────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `headers are the vendor sample's strings, byte for byte`() {
        val file = BasicomptaExportWriter.write(listOf(operation()), baseName).single()
        open(file.content).use { workbook ->
            assertEquals(1, workbook.numberOfSheets)
            val header = workbook.getSheetAt(0).getRow(0)
            assertEquals(4, header.lastCellNum.toInt())
            // Expected values written as literals, independent of the writer's constants: ASCII apostrophe U+0027,
            // plain space U+0020 before « ( », euro sign U+20AC (what the sample's sharedStrings.xml holds).
            val expected = listOf("Date d'opération", "Date de paiement", "Libellé comptable", "Montant (€)")
            expected.forEachIndexed { index, text ->
                val cell = header.getCell(index)
                assertEquals(CellType.STRING, cell.cellType)
                assertArrayEquals(text.toByteArray(Charsets.UTF_8), cell.stringCellValue.toByteArray(Charsets.UTF_8))
            }
        }
    }

    @Test
    fun `dates and amount are typed cells, the amount signed and rounded to the cent`() {
        val gift = operation(date = LocalDate.of(2026, 11, 4), paymentDate = LocalDate.of(2026, 11, 12), amount = "1234.5")
        val expense = operation(
            kind = AccountingOperationKind.PAYOUT,
            date = LocalDate.of(2026, 1, 9),
            paymentDate = LocalDate.of(2026, 1, 9),
            amount = "12.005",
        )
        val file = BasicomptaExportWriter.write(listOf(gift, expense), baseName).single()

        assertEquals("$baseName.xlsx", file.name)
        assertEquals(ExportContentTypes.XLSX, file.contentType)
        assertEquals(ExportFileType.XLSX, BasicomptaExportWriter.fileType)
        open(file.content).use { workbook ->
            val sheet = workbook.getSheetAt(0)
            assertEquals(XlsxExportWriter.SHEET_NAME, sheet.sheetName)
            val rows = listOf(sheet.getRow(1), sheet.getRow(2))
            rows.forEach { row ->
                (0..1).forEach { column ->
                    val date = row.getCell(column)
                    assertEquals(CellType.NUMERIC, date.cellType)
                    assertTrue(DateUtil.isCellDateFormatted(date))
                    assertEquals("dd/mm/yyyy", date.cellStyle.dataFormatString)
                }
                assertEquals(CellType.STRING, row.getCell(2).cellType)
                val amount = row.getCell(3)
                assertEquals(CellType.NUMERIC, amount.cellType)
                assertEquals("#,##0.00", amount.cellStyle.dataFormatString)
            }
            assertEquals(LocalDate.of(2026, 11, 4), rows[0].getCell(0).localDateTimeCellValue.toLocalDate())
            assertEquals(LocalDate.of(2026, 11, 12), rows[0].getCell(1).localDateTimeCellValue.toLocalDate())
            assertEquals(LocalDate.of(2026, 1, 9), rows[1].getCell(0).localDateTimeCellValue.toLocalDate())
            assertEquals(LocalDate.of(2026, 1, 9), rows[1].getCell(1).localDateTimeCellValue.toLocalDate())
            assertEquals(1234.5, rows[0].getCell(3).numericCellValue)
            assertEquals(-12.01, rows[1].getCell(3).numericCellValue)
        }
    }

    @Test
    fun `label is label, who and campaign joined by a middle dot, every empty part an em dash`() {
        assertEquals("Don · Anonyme · Classe verte", BasicomptaExportWriter.label(operation(who = "Anonyme")))
        assertEquals(
            "Fournitures · Papeterie · Classe verte",
            BasicomptaExportWriter.label(operation(kind = AccountingOperationKind.PAYOUT, who = "Papeterie")),
        )
        assertEquals(
            "— · — · —",
            BasicomptaExportWriter.label(operation(kind = AccountingOperationKind.PAYOUT, label = "", who = "  ", campaignName = "")),
        )
        assertEquals(" · ", BasicomptaExportWriter.LABEL_SEPARATOR)
        assertEquals("—", BasicomptaExportWriter.EMPTY_PLACEHOLDER)
    }

    @Test
    fun `no operation is a programming error`() {
        assertThrows<IllegalArgumentException> { BasicomptaExportWriter.write(emptyList(), baseName) }
    }

    // ── Split ──────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `split into files of at most 898 operations, every cell filled, no formula, no total row`() {
        val expectedFiles = mapOf(1 to 1, 898 to 1, 899 to 2, 1796 to 2, 1797 to 3)
        expectedFiles.forEach { (n, fileCount) ->
            val operations = mixed(n)
            val files = BasicomptaExportWriter.write(operations, baseName)

            assertEquals(fileCount, files.size, "files for $n operations")
            assertEquals(BasiComptaFormat.fileCount(n), files.size, "fileCount for $n operations")
            val expectedNames = if (fileCount == 1) {
                listOf("$baseName.xlsx")
            } else {
                (1..fileCount).map { "$baseName-partie-$it-sur-$fileCount.xlsx" }
            }
            assertEquals(expectedNames, files.map { it.name })

            val parts = operations.chunked(898)
            val written = mutableListOf<Double>()
            var previousLastDay: LocalDate? = null
            files.forEachIndexed { index, file ->
                assertTrue(file.content.size < 2 * 1024 * 1024, "${file.name} is ${file.content.size} bytes")
                open(file.content).use { workbook ->
                    assertEquals(1, workbook.numberOfSheets)
                    assertTrue(workbook.numCellStyles <= 5, "${workbook.numCellStyles} cell styles")
                    val sheet = workbook.getSheetAt(0)
                    assertEquals(parts[index].size + 1, sheet.physicalNumberOfRows, "rows of ${file.name}")
                    assertEquals(parts[index].size, sheet.lastRowNum, "last row of ${file.name}")
                    assertTrue(sheet.physicalNumberOfRows <= BasiComptaFormat.ROWS_PER_FILE_WITH_HEADER)
                    sheet.forEach { row ->
                        assertEquals(4, row.lastCellNum.toInt(), "cells of row ${row.rowNum} of ${file.name}")
                        (0 until 4).forEach { column ->
                            val cell = row.getCell(column)
                            assertTrue(filled(cell), "empty cell ($column) row ${row.rowNum} of ${file.name}")
                            assertTrue(cell.cellType != CellType.FORMULA)
                        }
                        if (row.rowNum > 0) {
                            assertTrue(row.getCell(2).stringCellValue != "TOTAL")
                            written += row.getCell(3).numericCellValue
                        }
                    }
                    val firstDay = sheet.getRow(1).getCell(0).localDateTimeCellValue.toLocalDate()
                    previousLastDay?.let { assertTrue(!firstDay.isBefore(it), "parts out of order in ${file.name}") }
                    previousLastDay = sheet.getRow(sheet.lastRowNum).getCell(0).localDateTimeCellValue.toLocalDate()
                }
            }
            // Every operation written once, in the order received (parts concatenated = input).
            assertEquals(operations.map { BasicomptaExportWriter.signedAmount(it).toDouble() }, written)
        }
    }

    @Test
    fun `signs follow the direction and the mixed sample has both`() {
        val (receipts, expenses) = mixed(10).partition { it.direction == AccountingDirection.IN }
        assertTrue(receipts.all { BasicomptaExportWriter.signedAmount(it).signum() > 0 })
        assertTrue(expenses.all { BasicomptaExportWriter.signedAmount(it).signum() < 0 })
        assertEquals(BigDecimal("-7.00"), BasicomptaExportWriter.signedAmount(expenses.first { it.amount == BigDecimal("7") }))
    }
}
