package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * The PDF of a monthly invoice ([BillingInvoice]) as Qonto generated it (billing sprint F4, table
 * `billing_invoice_documents`, V117, C10): read at Qonto once its `attachment_id` exists, then kept, so that both
 * sendings and the Billing tab (F8) never call Qonto again (Qonto's download link expires after 30 minutes). One per
 * invoice (primary key on [invoiceId]), written by the native `ON CONFLICT DO NOTHING` insert of
 * [org.commonlink.repository.BillingInvoiceDocumentRepository.insertIfAbsent], never changed nor deleted.
 *
 * Never a `data class`: [toString] does not print the bytes.
 */
@Entity
@Table(name = "billing_invoice_documents")
class BillingInvoiceDocument(

    /** The invoice (`billing_invoices.id`). */
    @Id
    @Column(name = "invoice_id", nullable = false, updatable = false)
    val invoiceId: UUID,

    /** Name of the file attached to our e-mail: `facture-<Qonto number>.pdf`. */
    @Column(name = "file_name", nullable = false, updatable = false, length = 255)
    val fileName: String,

    /** The PDF bytes, as downloaded from Qonto. */
    @Column(name = "pdf_bytes", nullable = false, updatable = false, columnDefinition = "BYTEA")
    val pdfBytes: ByteArray,

    /** When the PDF was stored. */
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) {
    /** Never prints the PDF bytes. */
    override fun toString(): String = "BillingInvoiceDocument(invoiceId=$invoiceId, fileName=$fileName, pdf=${pdfBytes.size} bytes)"
}
