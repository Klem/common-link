package org.commonlink.repository

import org.commonlink.entity.PayoutProof
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDate
import java.util.UUID

/**
 * Metadata of a [PayoutProof], without its file content: what a payout listing shows.
 *
 * @property payoutId The proven payout.
 * @property proofDate Date of the proof document, if entered.
 * @property reference Reference of the proof document, if entered.
 * @property fileName Name of the stored file; null when the proof has no file.
 */
data class PayoutProofSummary(
    val payoutId: UUID,
    val proofDate: LocalDate?,
    val reference: String?,
    val fileName: String?,
)

/**
 * File metadata of a [PayoutProof] that has a file, without the content: what the export engine needs to name the
 * file and bound the archive before loading anything.
 *
 * @property payoutId The proven payout.
 * @property fileName Stored file name.
 * @property contentType Stored MIME type.
 * @property sizeBytes Size of the file in bytes.
 */
data class PayoutProofFileInfo(
    val payoutId: UUID,
    val fileName: String,
    val contentType: String,
    val sizeBytes: Long,
)

/**
 * The file of a [PayoutProof], read through a projection so the entity never enters the persistence context.
 *
 * @property payoutId The proven payout.
 * @property content The stored bytes.
 */
class PayoutProofFileContent(val payoutId: UUID, val content: ByteArray)

/** Repository of [PayoutProof]. Every lookup goes through the unique `payout_id` index (V103). */
interface PayoutProofRepository : JpaRepository<PayoutProof, UUID> {

    /**
     * The proof of [payoutId], file content included (no bytecode enhancement: see [PayoutProof]). For the write and
     * download paths only; listings use [findSummariesByPayoutIdIn].
     */
    fun findByPayoutId(payoutId: UUID): PayoutProof?

    /**
     * Metadata of the proofs of [payoutIds] in one query, never selecting the file content. Payouts without a proof
     * are simply absent from the result. Callers skip the call when [payoutIds] is empty.
     */
    @Query(
        """
        SELECT new org.commonlink.repository.PayoutProofSummary(p.payoutId, p.proofDate, p.reference, p.fileName)
        FROM PayoutProof p
        WHERE p.payoutId IN :payoutIds
        """
    )
    fun findSummariesByPayoutIdIn(@Param("payoutIds") payoutIds: Collection<UUID>): List<PayoutProofSummary>

    /**
     * File metadata (name, type, size) of the proofs of [payoutIds] that have a file, in one query, never selecting the
     * content. Callers skip the call when [payoutIds] is empty.
     */
    @Query(
        """
        SELECT new org.commonlink.repository.PayoutProofFileInfo(p.payoutId, p.fileName, p.contentType, p.sizeBytes)
        FROM PayoutProof p
        WHERE p.payoutId IN :payoutIds
          AND p.fileName IS NOT NULL
        """
    )
    fun findFileInfoByPayoutIdIn(@Param("payoutIds") payoutIds: Collection<UUID>): List<PayoutProofFileInfo>

    /**
     * File contents of the proofs of [payoutIds] that have a file, as detached projections (no entity loaded).
     * Callers bound the total size of [payoutIds] beforehand ([findFileInfoByPayoutIdIn]).
     */
    @Query(
        """
        SELECT new org.commonlink.repository.PayoutProofFileContent(p.payoutId, p.content)
        FROM PayoutProof p
        WHERE p.payoutId IN :payoutIds
          AND p.content IS NOT NULL
        """
    )
    fun findFileContentByPayoutIdIn(@Param("payoutIds") payoutIds: Collection<UUID>): List<PayoutProofFileContent>
}
