package org.commonlink.dto

/**
 * The PDF of the association's signed SEPA direct debit mandate, as served for download: the stored bytes, never a
 * regeneration.
 *
 * @param fileName `mandat-prelevement-<RUM>.pdf`.
 * @param pdfBytes The stored PDF.
 */
data class DirectDebitMandatePdfDownload(
    val fileName: String,
    val pdfBytes: ByteArray,
) {
    /** Equal when the file names and the PDF contents are equal (a `ByteArray` alone compares by identity). */
    override fun equals(other: Any?): Boolean =
        this === other || (other is DirectDebitMandatePdfDownload && fileName == other.fileName && pdfBytes.contentEquals(other.pdfBytes))

    /** Consistent with [equals]: computed on the file name and the PDF contents. */
    override fun hashCode(): Int = 31 * fileName.hashCode() + pdfBytes.contentHashCode()

    /** Never prints the bytes. */
    override fun toString(): String = "DirectDebitMandatePdfDownload(fileName=$fileName, pdf=${pdfBytes.size} bytes)"
}
