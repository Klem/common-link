package org.commonlink.service.accounting

import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.commonlink.entity.ExportFileType
import org.commonlink.entity.ExportProfileColumn
import java.io.ByteArrayOutputStream

/**
 * Excel writer of a custom format (accounting-export sprint §0.6): one `.xlsx` file with one sheet, a bold header row,
 * then one row per operation, with typed cells (mock-up: « en XLSX, montants en cellules nombre et date en cellule
 * date »):
 * - days → date cells formatted `dd/mm/yyyy`;
 * - amounts → numeric cells formatted `#,##0.00` (signed as the field defines it);
 * - text → string cells. A string cell is never evaluated, so text starting with `=` stays text: no formula is ever
 *   written and, unlike CSV ([CsvExportWriter]), no `'` prefix is needed;
 * - empty values → no cell at all.
 *
 * Column widths are computed from the longest value (no `autoSizeColumn`, which needs AWT fonts on the host).
 *
 * @param columns Ordered columns of the profile.
 */
class XlsxExportWriter(private val columns: List<ExportProfileColumn>) : ExportFormatWriter {

    override val fileType: ExportFileType = ExportFileType.XLSX

    companion object {
        /** Name of the single sheet. */
        const val SHEET_NAME = "Opérations"

        /** Excel number format of the date cells. */
        const val DATE_FORMAT = "dd/mm/yyyy"

        /** Excel number format of the amount cells. */
        const val AMOUNT_FORMAT = "#,##0.00"

        /** Width bounds of a column, in characters. */
        private const val MIN_WIDTH = 10
        private const val MAX_WIDTH = 60
    }

    /** One `{baseName}.xlsx` file (see the class doc). */
    override fun write(operations: List<AccountingOperation>, baseName: String): List<ExportFile> {
        XSSFWorkbook().use { workbook ->
            val sheet = workbook.createSheet(SHEET_NAME)
            val helper = workbook.creationHelper
            val headerStyle = workbook.createCellStyle().apply {
                setFont(workbook.createFont().apply { bold = true })
            }
            val dateStyle = workbook.createCellStyle().apply {
                dataFormat = helper.createDataFormat().getFormat(DATE_FORMAT)
            }
            val amountStyle = workbook.createCellStyle().apply {
                dataFormat = helper.createDataFormat().getFormat(AMOUNT_FORMAT)
            }
            val widths = IntArray(columns.size) { maxOf(MIN_WIDTH, columns[it].header.length + 2) }

            val header = sheet.createRow(0)
            columns.forEachIndexed { index, column ->
                header.createCell(index).apply {
                    setCellValue(column.header)
                    cellStyle = headerStyle
                }
            }
            operations.forEachIndexed { rowIndex, operation ->
                val row = sheet.createRow(rowIndex + 1)
                columns.forEachIndexed { index, column ->
                    when (val cell = ExportFieldRenderer.cell(column.field, operation)) {
                        is ExportCell.Text -> {
                            row.createCell(index).setCellValue(cell.value)
                            widths[index] = maxOf(widths[index], cell.value.length + 2)
                        }
                        is ExportCell.Day -> row.createCell(index).apply {
                            setCellValue(cell.value)
                            cellStyle = dateStyle
                        }
                        is ExportCell.Amount -> row.createCell(index).apply {
                            setCellValue(cell.value.toDouble())
                            cellStyle = amountStyle
                        }
                        ExportCell.Empty -> Unit
                    }
                }
            }
            widths.forEachIndexed { index, width -> sheet.setColumnWidth(index, minOf(width, MAX_WIDTH) * 256) }

            val bytes = ByteArrayOutputStream().also { workbook.write(it) }.toByteArray()
            return listOf(ExportFile("$baseName.xlsx", ExportContentTypes.XLSX, bytes))
        }
    }
}
