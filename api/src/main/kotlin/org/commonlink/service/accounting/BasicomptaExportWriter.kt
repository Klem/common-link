package org.commonlink.service.accounting

import org.apache.poi.xssf.usermodel.XSSFCellStyle
import org.apache.poi.xssf.usermodel.XSSFSheet
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.commonlink.entity.ExportFileType
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Writer of the fixed BasiCompta format (accounting-export sprint §0.6, EXP-6), built from the vendor's import tutorial
 * and sample file (`app/minisite/`): « Prêt à importer, rien à régler ».
 *
 * Each file is an `.xlsx` with one sheet and exactly four columns ([HEADER_DATE], [HEADER_PAYMENT_DATE],
 * [HEADER_LABEL], [HEADER_AMOUNT]), then one row per operation, in the order received ([ExportOrder], applied by
 * [AccountingExportService]):
 * - date → date cell formatted [DATE_FORMAT] (the tutorial asks for a « date » cell JJ/MM/AAAA): the operation's day;
 * - payment date → date cell formatted [DATE_FORMAT]: the day the money reached (or left) the association's account
 *   ([AccountingOperation.paymentDate]). The tutorial prefers both dates in two columns, and BasiCompta asked for both
 *   (exchange of 7 December 2026); the date column and its sample header come first, the two dates side by side;
 * - label → string cell `{label} · {who} · {campaign}`, i.e. `Don · {donor or « Anonyme »} · {campaign}` for a
 *   donation and `{payout label} · {payee} · {campaign}` for a payout (see [label]);
 * - amount → numeric cell formatted [AMOUNT_FORMAT], signed: receipts positive, expenses negative (the tutorial's
 *   « single column » option), rounded to the cent (HALF_UP) on the [BigDecimal] before the conversion to double.
 *
 * The tutorial refuses any empty cell inside the table, any formula and any total row: every row has its four cells
 * (a donation without payment date, i.e. not arrived yet, is not an operation at all),
 * an empty part of the label is written [EMPTY_PLACEHOLDER], text is always written as a string cell (never evaluated,
 * so a label starting with `=` stays text) and no total row is added (the sample's TOTAL row, with an empty date and a
 * `SUM` formula, is exactly what the tutorial forbids). The label parts are bounded by their columns (payout label 500,
 * payee name 255…), far below Excel's 32,767 characters per cell.
 *
 * **Split**: at most [BasiComptaFormat.OPERATIONS_PER_FILE] operations per file (899 rows with the header, under the
 * tutorial's 900). One file is named `{baseName}.xlsx`; several are named `{baseName}-partie-{i}-sur-{n}.xlsx` and
 * [AccountingExportService] delivers them in `{baseName}.zip`, to be imported in order. The number of files always
 * equals [BasiComptaFormat.fileCount], which the export preview announces.
 *
 * Stateless: a single instance serves every export.
 */
object BasicomptaExportWriter : ExportFormatWriter {

    private val log = LoggerFactory.getLogger(BasicomptaExportWriter::class.java)

    /**
     * Header of the date column, as in the vendor sample: ASCII apostrophe, not a typographic one.
     * Code points: U+0044 U+0061 U+0074 U+0065 U+0020 U+0064 U+0027 U+006F U+0070 U+00E9 U+0072 U+0061 U+0074 U+0069
     * U+006F U+006E.
     */
    const val HEADER_DATE = "Date d'opération"

    /**
     * Header of the label column, as in the vendor sample.
     * Code points: U+004C U+0069 U+0062 U+0065 U+006C U+006C U+00E9 U+0020 U+0063 U+006F U+006D U+0070 U+0074 U+0061
     * U+0062 U+006C U+0065.
     */
    const val HEADER_LABEL = "Libellé comptable"

    /**
     * Header of the amount column, as in the vendor sample: an ordinary space, not a non-breaking one.
     * Code points: U+004D U+006F U+006E U+0074 U+0061 U+006E U+0074 U+0020 U+0028 U+20AC U+0029.
     */
    const val HEADER_AMOUNT = "Montant (€)"

    /**
     * Header of the payment date column, the wording of the tutorial and of BasiCompta's request.
     * Code points: U+0044 U+0061 U+0074 U+0065 U+0020 U+0064 U+0065 U+0020 U+0070 U+0061 U+0069 U+0065 U+006D U+0065
     * U+006E U+0074.
     */
    const val HEADER_PAYMENT_DATE = "Date de paiement"

    /** The four headers, in column order. */
    val HEADERS: List<String> = listOf(HEADER_DATE, HEADER_PAYMENT_DATE, HEADER_LABEL, HEADER_AMOUNT)

    /** Separator of the label parts: space, U+00B7 MIDDLE DOT, space (sprint §0.6, mock-up l.1048). */
    const val LABEL_SEPARATOR = " · "

    /** Written instead of an empty or blank label part (U+2014 EM DASH): BasiCompta refuses empty cells. */
    const val EMPTY_PLACEHOLDER = "—"

    /** Excel number format of the date cells. */
    const val DATE_FORMAT = XlsxExportWriter.DATE_FORMAT

    /** Excel number format of the amount cells. */
    const val AMOUNT_FORMAT = XlsxExportWriter.AMOUNT_FORMAT

    /** Column widths, in characters, taken from the vendor sample (date, label, amount); payment date as wide as date. */
    private val COLUMN_WIDTHS = intArrayOf(18, 18, 45, 16)

    override val fileType: ExportFileType = ExportFileType.XLSX

    /**
     * The BasiCompta file(s) of [operations] (see the object doc): one `{baseName}.xlsx`, or
     * `{baseName}-partie-{i}-sur-{n}.xlsx` for each run of at most [BasiComptaFormat.OPERATIONS_PER_FILE] operations.
     *
     * @param operations Operations in export order, never empty.
     * @param baseName `basicompta-{AAAA-MM}`.
     */
    override fun write(operations: List<AccountingOperation>, baseName: String): List<ExportFile> {
        require(operations.isNotEmpty()) { "A BasiCompta export needs at least one operation" }
        val parts = operations.chunked(BasiComptaFormat.OPERATIONS_PER_FILE)
        check(parts.size == BasiComptaFormat.fileCount(operations.size)) { "BasiCompta split disagrees with fileCount" }
        val files = parts.mapIndexed { index, part ->
            ExportFile(fileName(baseName, index + 1, parts.size), ExportContentTypes.XLSX, workbook(part))
        }
        log.debug("BasiCompta export {}: {} operations in {} files", baseName, operations.size, files.size)
        return files
    }

    /**
     * Name of part [part] (1-based) of [partCount]: `{baseName}.xlsx` when there is a single part, else
     * `{baseName}-partie-{part}-sur-{partCount}.xlsx` (sprint §0.6).
     */
    fun fileName(baseName: String, part: Int, partCount: Int): String =
        if (partCount == 1) "$baseName.xlsx" else "$baseName-partie-$part-sur-$partCount.xlsx"

    /**
     * Label cell of [operation]: `{label} · {who} · {campaign}`, each part trimmed and replaced by [EMPTY_PLACEHOLDER]
     * when blank. A donation's label is « Don » and its `who` already « Anonyme » for an anonymous donor
     * ([AccountingOperation.donorName]).
     */
    fun label(operation: AccountingOperation): String =
        listOf(operation.label, operation.who, operation.campaignName)
            .joinToString(LABEL_SEPARATOR) { part -> part.trim().ifEmpty { EMPTY_PLACEHOLDER } }

    /** Signed amount of [operation], rounded to the cent: receipts positive, expenses negative. */
    fun signedAmount(operation: AccountingOperation): BigDecimal {
        val cents = operation.amount.setScale(2, RoundingMode.HALF_UP)
        return if (operation.direction == AccountingDirection.IN) cents else cents.negate()
    }

    /**
     * Bytes of one `.xlsx` holding [operations] (at most [BasiComptaFormat.OPERATIONS_PER_FILE]). The header, date and
     * amount styles are created once per workbook, never per cell (Excel caps a workbook at 64,000 styles).
     */
    private fun workbook(operations: List<AccountingOperation>): ByteArray =
        XSSFWorkbook().use { workbook ->
            val sheet = workbook.createSheet(XlsxExportWriter.SHEET_NAME)
            val formats = workbook.creationHelper.createDataFormat()
            val headerStyle = workbook.createCellStyle().apply {
                setFont(workbook.createFont().apply { bold = true })
            }
            val dateStyle = workbook.createCellStyle().apply { dataFormat = formats.getFormat(DATE_FORMAT) }
            val amountStyle = workbook.createCellStyle().apply { dataFormat = formats.getFormat(AMOUNT_FORMAT) }

            writeHeader(sheet, headerStyle)
            operations.forEachIndexed { index, operation ->
                val row = sheet.createRow(index + 1)
                row.createCell(0).apply {
                    setCellValue(operation.date)
                    cellStyle = dateStyle
                }
                row.createCell(1).apply {
                    setCellValue(operation.paymentDate)
                    cellStyle = dateStyle
                }
                row.createCell(2).setCellValue(label(operation))
                row.createCell(3).apply {
                    setCellValue(signedAmount(operation).toDouble())
                    cellStyle = amountStyle
                }
            }
            COLUMN_WIDTHS.forEachIndexed { index, width -> sheet.setColumnWidth(index, width * 256) }
            sheet.createFreezePane(0, 1)

            ByteArrayOutputStream().also { workbook.write(it) }.toByteArray()
        }

    /** Header row of [sheet]: [HEADERS] in bold. */
    private fun writeHeader(sheet: XSSFSheet, style: XSSFCellStyle) {
        val header = sheet.createRow(0)
        HEADERS.forEachIndexed { index, text ->
            header.createCell(index).apply {
                setCellValue(text)
                cellStyle = style
            }
        }
    }
}
