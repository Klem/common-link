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
}
