package org.commonlink.service.accounting

import org.commonlink.entity.ExportFileType
import org.commonlink.entity.ExportProfileColumn
import java.math.RoundingMode
import java.time.format.DateTimeFormatter

/**
 * CSV and TSV writer of a custom format (accounting-export sprint §0.6), one file, same convention as the front's
 * `buildCsv` (`app/src/components/campaign/payoutDisplay.ts`): UTF-8 with BOM (Excel otherwise garbles accents), CRLF
 * after every line including the last, **every** field between double quotes with `"` doubled.
 *
 * - CSV: [separator] `;` or `,` (profile setting).
 * - TSV: tab separator, **quoted exactly like CSV**. The mock-up has no TSV code and §0.6 states the quoting for
 *   « CSV/TSV »; quoting also keeps a tab or line break typed in a label inside its cell. Excel and LibreOffice read
 *   quoted TSV fields.
 *
 * Rendering (mock-up `FIELDS`, l.707-719): days `dd/mm/yyyy` (`toLocaleDateString('fr-FR')`); amounts as text with
 * two decimals and a decimal comma, no thousands separator (`toFixed(2).replace('.', ',')`), `-` for a negative
 * amount; empty values as `""`.
 *
 * **Formula injection** (OWASP « CSV Injection »): donor names, labels, references and headers are user input, and a
 * spreadsheet evaluates a cell starting with `=`, `+`, `-` or `@` (or tab / carriage return, which some programs strip
 * before evaluating). Every text cell — headers included — starting with one of these characters is prefixed with a
 * single quote `'`. Dates and amounts are rendered by this writer, never prefixed (a negative amount keeps its `-`).
 *
 * @param fileType [ExportFileType.CSV] or [ExportFileType.TSV].
 * @param separator `;` or `,` for CSV; ignored for TSV (tab).
 * @param columns Ordered columns of the profile.
 */
class CsvExportWriter(
    override val fileType: ExportFileType,
    separator: String?,
    private val columns: List<ExportProfileColumn>,
) : ExportFormatWriter {

    private val delimiter: String = when (fileType) {
        ExportFileType.CSV -> requireNotNull(separator) { "A CSV export needs a separator" }
        ExportFileType.TSV -> "\t"
        ExportFileType.XLSX -> throw IllegalArgumentException("CsvExportWriter writes CSV or TSV only")
    }

    companion object {
        /** UTF-8 byte order mark opening every CSV/TSV file (Excel otherwise garbles accents). */
        const val BOM = "﻿"
        private const val CRLF = "\r\n"
        private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")

        /** First characters a spreadsheet may evaluate as a formula (OWASP). */
        private val FORMULA_TRIGGERS = setOf('=', '+', '-', '@', '\t', '\r')

        /** [text] with a leading `'` when it starts with a formula trigger (see the class doc). */
        fun neutralize(text: String): String =
            if (text.isNotEmpty() && text[0] in FORMULA_TRIGGERS) "'$text" else text

        /** Text of [cell] in a CSV/TSV file (see the class doc). */
        fun render(cell: ExportCell): String = when (cell) {
            is ExportCell.Text -> neutralize(cell.value)
            is ExportCell.Day -> cell.value.format(DAY)
            is ExportCell.Amount -> cell.value.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ',')
            ExportCell.Empty -> ""
        }

        /** [value] between double quotes, inner quotes doubled. */
        private fun quote(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""

        /**
         * One line of a CSV/TSV file: every value quoted (inner quotes doubled), joined with [delimiter], ending with
         * CRLF. Values are written as given: render or [neutralize] them first. Also used by the campaign donors CSV
         * ([org.commonlink.service.DonorAggregateService.exportDonorsCsv]).
         */
        fun line(values: List<String>, delimiter: String): String =
            values.joinToString(delimiter, postfix = CRLF) { quote(it) }
    }

    /** One `{baseName}.csv` / `.tsv` file: header row, then one row per operation (see the class doc). */
    override fun write(operations: List<AccountingOperation>, baseName: String): List<ExportFile> {
        val out = StringBuilder(BOM)
        out.appendLine(columns.map { neutralize(it.header) })
        operations.forEach { operation ->
            out.appendLine(columns.map { render(ExportFieldRenderer.cell(it.field, operation)) })
        }
        val contentType = if (fileType == ExportFileType.CSV) ExportContentTypes.CSV else ExportContentTypes.TSV
        val name = "$baseName.${ExportContentTypes.extension(fileType)}"
        return listOf(ExportFile(name, contentType, out.toString().toByteArray(Charsets.UTF_8)))
    }

    /** Appends one quoted, delimited line ending with CRLF. */
    private fun StringBuilder.appendLine(values: List<String>) {
        append(line(values, delimiter))
    }
}
