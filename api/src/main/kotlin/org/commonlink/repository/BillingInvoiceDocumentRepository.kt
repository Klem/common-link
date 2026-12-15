package org.commonlink.repository

import org.commonlink.entity.BillingInvoiceDocument
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/**
 * PDFs of the monthly invoices ([BillingInvoiceDocument], billing sprint F4, V117). Extends [Repository], not
 * `JpaRepository`, on purpose: inserting and reading only, so no code path can change or delete an invoice's PDF.
 */
interface BillingInvoiceDocumentRepository : Repository<BillingInvoiceDocument, UUID> {

    /** Whether invoice [invoiceId] has its PDF, without loading it (primary key). */
    fun existsById(invoiceId: UUID): Boolean

    /**
     * Those of invoices [invoiceIds] that have their PDF, ids only (the bytes are never loaded): the `pdfAvailable` flag of
     * a page of the association's Billing screen in one read (billing sprint F8, primary key).
     */
    @Query("SELECT d.invoiceId FROM BillingInvoiceDocument d WHERE d.invoiceId IN :invoiceIds")
    fun findInvoiceIdsIn(@Param("invoiceIds") invoiceIds: Collection<UUID>): List<UUID>

    /** The PDF of invoice [invoiceId], if stored (primary key). */
    fun findById(invoiceId: UUID): java.util.Optional<BillingInvoiceDocument>

    /**
     * Stores the PDF of invoice [invoiceId] unless it is already there: native `ON CONFLICT (invoice_id) DO NOTHING`, so
     * two instances storing the same PDF never raise a unique violation. Returns 1 when stored, 0 when it already was.
     * Must run inside the caller's transaction.
     */
    @Modifying
    @Query(
        value = """
            INSERT INTO billing_invoice_documents (invoice_id, file_name, pdf_bytes, created_at)
            VALUES (:invoiceId, :fileName, :pdfBytes, :now)
            ON CONFLICT (invoice_id) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("invoiceId") invoiceId: UUID,
        @Param("fileName") fileName: String,
        @Param("pdfBytes") pdfBytes: ByteArray,
        @Param("now") now: Instant,
    ): Int
}
