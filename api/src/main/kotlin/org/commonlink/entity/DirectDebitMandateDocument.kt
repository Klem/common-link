package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * The PDF of a signed SEPA direct debit mandate ([DirectDebitMandate]), produced by CommonLink when the mandate becomes
 * `APPROVED` (SEPA mandate sprint S4, decisions 10 and 23). It is our document, built from the trace and from what Qonto
 * returns, not the text signed on Qonto's page. Produced once and never regenerated: [pdfBytes] are the bytes sent with
 * the copy e-mail and served by the download. One per mandate (`uq_direct_debit_mandate_documents_mandate`); never
 * deleted (kept for the whole contract, then 5 years).
 *
 * Never a `data class`: [toString] does not print the bytes.
 */
@Entity
@Table(name = "direct_debit_mandate_documents")
class DirectDebitMandateDocument(
    /** Generated on first save. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID? = null,

    /** The signed mandate (`direct_debit_mandates.id`). */
    @Column(name = "mandate_id", nullable = false, updatable = false)
    val mandateId: UUID,

    /** The PDF, as produced at signature time; the IBAN in it is masked. */
    @Column(name = "pdf_bytes", nullable = false, updatable = false, columnDefinition = "BYTEA")
    val pdfBytes: ByteArray,

    /** When the PDF was produced. */
    @Column(name = "generated_at", nullable = false, updatable = false)
    val generatedAt: Instant,

    /** When the copy e-mail was sent; null until then (a failed send is not retried). */
    @Column(name = "emailed_at")
    var emailedAt: Instant? = null,
) {
    /** Never prints the PDF bytes. */
    override fun toString(): String = "DirectDebitMandateDocument(id=$id, mandateId=$mandateId, emailedAt=$emailedAt)"
}
