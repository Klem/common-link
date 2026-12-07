package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A Qonto response about a [DirectDebitMandate] (creation, re-read, cancellation) or a webhook it received, kept as is
 * (decision 7 of the SEPA mandate sprint): the link to the original data, for recovery and verification.
 *
 * [body] is the raw body, byte for byte (TEXT, not JSONB, which would reorder and reformat it). It contains the IBAN and,
 * for a mandate awaiting its signature, the bearer `sign_url`: encrypted at rest with [ComplianceCryptoConverter], like
 * [DirectDebitMandate.iban] (audit 2026-12-06, M2); decryption gives the body back byte for byte. Never modified nor
 * deleted: every column is `updatable = false` and the repository exposes no delete. Never a `data class`: [toString]
 * does not print the body.
 */
@Entity
@Table(name = "qonto_mandate_responses")
class QontoMandateResponse(
    /** Generated on first save. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID? = null,

    /** The mandate this response is about (`direct_debit_mandates.id`). */
    @Column(name = "mandate_id", nullable = false, updatable = false)
    val mandateId: UUID,

    /** What answered; see [QontoMandateResponseKind]. */
    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false, length = 16)
    val kind: QontoMandateResponseKind,

    /** HTTP status of the response; null for a webhook. */
    @Column(name = "http_status", updatable = false)
    val httpStatus: Int?,

    /** Raw body, exactly as received; encrypted at rest via [ComplianceCryptoConverter], never filtered on in SQL. */
    @Convert(converter = ComplianceCryptoConverter::class)
    @Column(name = "body", nullable = false, updatable = false, columnDefinition = "TEXT")
    val body: String,

    /** When CommonLink received it. */
    @Column(name = "received_at", nullable = false, updatable = false)
    val receivedAt: Instant,
) {
    /** Never prints the body (it holds the IBAN and the `sign_url`). */
    override fun toString(): String =
        "QontoMandateResponse(id=$id, mandateId=$mandateId, kind=$kind, httpStatus=$httpStatus, receivedAt=$receivedAt)"
}
