package org.commonlink.service.accounting

import org.commonlink.entity.ExportField
import org.commonlink.entity.ExportFileType
import java.math.BigDecimal
import java.time.LocalDate

/**
 * One generated file of an export: the file itself when it is delivered alone, or one entry of the `.zip`.
 *
 * @property name File name, extension included (e.g. `cabinet-morel-2026-11.csv`).
 * @property contentType MIME type of [content].
 * @property content The file's bytes.
 */
class ExportFile(val name: String, val contentType: String, val content: ByteArray)

/**
 * Writes the operations of an export as files (accounting-export sprint §0.6). One implementation per kind of format:
 * custom formats ([CsvExportWriter], [XlsxExportWriter], built from a profile by [AccountingExportService]) and
 * BasiCompta ([BasicomptaExportWriter]).
 *
 * A writer only renders: selection, order ([ExportOrder]), packaging and storage belong to [AccountingExportService].
 * It may split the operations into several files (BasiCompta: at most [BasiComptaFormat.OPERATIONS_PER_FILE] per
 * file); the service then delivers them in one `.zip`, in the returned order, like it does whenever proofs are joined.
 */
interface ExportFormatWriter {

    /** File type of the files this writer produces. */
    val fileType: ExportFileType

    /**
     * The files of [operations], already in export order and never empty.
     *
     * @param baseName File name without extension (`{slug}-{AAAA-MM}`); a single file is named `{baseName}.{ext}`.
     * @return At least one file.
     */
    fun write(operations: List<AccountingOperation>, baseName: String): List<ExportFile>
}

/** MIME types and extensions of the export files. */
object ExportContentTypes {
    /** `.xlsx`. */
    const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    /** `.csv`, UTF-8. */
    const val CSV = "text/csv;charset=UTF-8"

    /** `.tsv`, UTF-8. */
    const val TSV = "text/tab-separated-values;charset=UTF-8"

    /** `.zip` (several files, or proofs joined). */
    const val ZIP = "application/zip"

    /** File extension of [type], without dot. */
    fun extension(type: ExportFileType): String = when (type) {
        ExportFileType.XLSX -> "xlsx"
        ExportFileType.CSV -> "csv"
        ExportFileType.TSV -> "tsv"
    }
}

/**
 * Typed value of one cell of a custom format, before a writer renders it: CSV/TSV write text (dates `dd/mm/yyyy`,
 * amounts with a decimal comma), XLSX writes typed cells (date cell, numeric cell, string cell, no cell when empty).
 */
sealed interface ExportCell {
    /** User or reference-table text (label, names, codes…), never interpreted as a formula. */
    data class Text(val value: String) : ExportCell

    /** A Europe/Paris day. */
    data class Day(val value: LocalDate) : ExportCell

    /** An amount in euros, signed as the field defines it. */
    data class Amount(val value: BigDecimal) : ExportCell

    /** No value (e.g. the expense amount of a receipt). */
    data object Empty : ExportCell
}

/**
 * Cell of each [ExportField] for one operation, following the field's KDoc (sprint §0.2, mock-up `FIELDS`
 * l.707-719): a single source for every custom-format writer.
 */
object ExportFieldRenderer {

    /** « Recette » / « Dépense » of the `kind` field (the files are French, like BasiCompta's). */
    const val RECEIPT_KIND = "Recette"

    /** See [RECEIPT_KIND]. */
    const val EXPENSE_KIND = "Dépense"

    /** Cell of [field] for [operation]. */
    fun cell(field: ExportField, operation: AccountingOperation): ExportCell {
        val isIn = operation.direction == AccountingDirection.IN
        return when (field) {
            ExportField.date -> ExportCell.Day(operation.date)
            ExportField.paymentDate -> ExportCell.Day(operation.paymentDate)
            ExportField.kind -> ExportCell.Text(if (isIn) RECEIPT_KIND else EXPENSE_KIND)
            ExportField.amount -> ExportCell.Amount(if (isIn) operation.amount else operation.amount.negate())
            ExportField.inAmt -> if (isIn) ExportCell.Amount(operation.amount) else ExportCell.Empty
            ExportField.outAmt -> if (isIn) ExportCell.Empty else ExportCell.Amount(operation.amount)
            ExportField.label -> text(operation.label)
            ExportField.who -> text(operation.who)
            ExportField.receipt -> text(operation.receipt)
            ExportField.camp -> text(operation.campaignName)
            ExportField.cat -> text(operation.category)
            ExportField.code -> text(operation.ledgerCode)
            ExportField.accountLabel -> text(operation.accountLabel)
            ExportField.ref -> text(operation.proof?.reference)
            ExportField.id -> text(operation.publicRef?.toString())
        }
    }

    /** [value] as text, or [ExportCell.Empty] when null or empty. */
    private fun text(value: String?): ExportCell =
        if (value.isNullOrEmpty()) ExportCell.Empty else ExportCell.Text(value)
}

/**
 * Row order of every export file (sprint §0.6): Europe/Paris day ascending, then operation number (public reference,
 * as text; operations without one last), then kind and internal id so the order is total and stable. Shared by every
 * writer (BasiCompta included, EXP-6).
 */
object ExportOrder : Comparator<AccountingOperation> {

    private val delegate: Comparator<AccountingOperation> =
        compareBy<AccountingOperation> { it.date }
            .thenBy(nullsLast<String>()) { it.publicRef?.toString() }
            .thenBy { it.kind }
            .thenBy { it.id }

    /** See the object doc. */
    override fun compare(a: AccountingOperation, b: AccountingOperation): Int = delegate.compare(a, b)
}
