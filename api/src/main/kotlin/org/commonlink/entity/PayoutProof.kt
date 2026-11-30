package org.commonlink.entity

import jakarta.persistence.Basic
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.DynamicUpdate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Proof (« justificatif ») of a [Payout], entered by the association: a document date, a reference (e.g. an invoice
 * number) and a file. Every part is optional; [org.commonlink.service.PayoutProofService] deletes the row once none is
 * left. Stored as-is: CommonLink never verifies it and never writes it on-chain.
 *
 * A payout carries at most one proof (`payout_id` UNIQUE), **whatever its [PayoutStatus]**: since the post-sprint
 * Lot 5 (2026-11-30) the issuance form attaches it to the payout it has just issued (PENDING), and the journal accepts
 * it on PENDING, CONFIRMED, FAILED or CANCELLED payouts alike. The V103 migration comment (« only a CONFIRMED payout
 * can carry one ») predates that decision and is left untouched (Flyway checksum): this KDoc supersedes it. Accounting
 * exports still only take CONFIRMED payouts, so a proof is exported once its payout is executed.
 *
 * The proof follows its payout row: when [org.commonlink.service.PayoutConfirmer.discardNeverInitiated] deletes a
 * PENDING payout Bridge never accepted, `ON DELETE CASCADE` (V103) deletes its proof in the database — Hibernate is
 * not involved, the payout entity holds no relation to it.
 *
 * The four file fields ([fileName], [contentType], [content], [sizeBytes]) are all set or all null — enforced by the
 * `payout_proofs_file_all_or_nothing_check` constraint (V103) and by [attachFile] / [detachFile] / [hasFile].
 *
 * [content] is annotated LAZY like [AssociationDocument.content], but without Hibernate bytecode enhancement (not
 * enabled in this build) the hint is ignored: loading the entity loads the file. Read paths that only need the
 * metadata therefore never load the entity — they use
 * [org.commonlink.repository.PayoutProofRepository.findSummariesByPayoutIdIn]. [DynamicUpdate] keeps an update that
 * only changes the date or the reference from rewriting the file.
 */
@Entity
@Table(name = "payout_proofs")
@DynamicUpdate
class PayoutProof(

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID = UUID.randomUUID(),

    /** The proven payout (unique: one proof per payout). Plain id, not a relation: the payout is never needed here. */
    @Column(name = "payout_id", nullable = false, updatable = false)
    val payoutId: UUID,

    /** Date of the proof document (e.g. invoice date), as entered; not checked against the payout. */
    @Column(name = "proof_date")
    var proofDate: LocalDate? = null,

    /** Reference of the proof document (e.g. invoice number), trimmed, at most 100 characters. */
    @Column(name = "reference", length = 100)
    var reference: String? = null,

    /** Original file name, path stripped. Null when the proof has no file. */
    @Column(name = "file_name", length = 255)
    var fileName: String? = null,

    /** MIME type of [content], checked against its bytes at upload (PDF, JPEG or PNG). Null without a file. */
    @Column(name = "content_type", length = 100)
    var contentType: String? = null,

    /** The file (BYTEA). Null without a file. See the class doc on laziness. */
    @Basic(fetch = FetchType.LAZY)
    @Column(name = "content")
    var content: ByteArray? = null,

    /** Size of [content] in bytes. Null without a file. */
    @Column(name = "size_bytes")
    var sizeBytes: Long? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,

    /** The association user (User id) who last created or changed the proof. */
    @Column(name = "updated_by", nullable = false)
    var updatedBy: UUID,
) {

    /** Whether a file is stored with this proof. */
    val hasFile: Boolean
        get() = fileName != null

    /** Sets the four file fields together, replacing any previous file. */
    fun attachFile(name: String, type: String, bytes: ByteArray) {
        fileName = name
        contentType = type
        content = bytes
        sizeBytes = bytes.size.toLong()
    }

    /** Clears the four file fields together (« Retirer le fichier »); a no-op when no file is stored. */
    fun detachFile() {
        fileName = null
        contentType = null
        content = null
        sizeBytes = null
    }
}
