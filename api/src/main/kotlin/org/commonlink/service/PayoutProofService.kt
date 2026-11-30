package org.commonlink.service

import org.commonlink.dto.PayoutDto
import org.commonlink.dto.PayoutProofDto
import org.commonlink.dto.toDto
import org.commonlink.entity.PayoutProof
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.PayoutProofErrorCode
import org.commonlink.exception.PayoutProofException
import org.commonlink.exception.UnprocessableEntityException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.PayoutProofRepository
import org.commonlink.repository.PayoutRepository
import org.commonlink.util.UploadedFileValidator
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A stored proof file, ready to be streamed.
 *
 * @property fileName Original file name.
 * @property contentType MIME type checked against the bytes at upload.
 * @property content The file.
 */
class PayoutProofFile(val fileName: String, val contentType: String, val content: ByteArray)

/**
 * Proof (« justificatif ») of a payout: a date, a reference and a file, all optional, entered by the association that
 * owns the payout's campaign. Stored as-is, never verified by CommonLink, never written on-chain.
 *
 * A payout carries at most one proof, whatever its [org.commonlink.entity.PayoutStatus]: the issuance form attaches
 * it right after issuing the payout (still PENDING, awaiting the bank authorisation), and the journal lets it be
 * added or changed at any status. Accounting exports still only list CONFIRMED payouts, so a proof reaches an export
 * once its payout is executed.
 *
 * Rules mirrored by the frontend (rule 8): the reference is trimmed and at most [REFERENCE_MAX_LENGTH] characters;
 * the file is a PDF, JPEG or PNG of at most 10 MB whose bytes match its declared type ([UploadedFileValidator]);
 * removing the stored file and sending a new one are mutually exclusive. The date is not constrained.
 *
 * Also the single place that attaches proofs to payout DTOs ([proofsByPayoutId], [proofOf]) without ever loading a
 * file.
 */
@Service
class PayoutProofService(
    private val proofRepository: PayoutProofRepository,
    private val payoutRepository: PayoutRepository,
    private val associationProfileRepository: AssociationProfileRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Source of the creation/update timestamps; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Maximum length of a proof reference, after trimming (column `reference VARCHAR(100)`). */
        const val REFERENCE_MAX_LENGTH = 100

        /** Maximum length of a stored file name (column `file_name VARCHAR(255)`). */
        private const val FILE_NAME_MAX_LENGTH = 255

        /** Accepted proof file types: an invoice or receipt as PDF, or a picture of it. */
        val ALLOWED_MIME = setOf("application/pdf", "image/jpeg", "image/png")
    }

    /**
     * Creates, replaces or deletes the proof of [payoutId] (PUT semantics, as in the accounting mock-up's proof
     * dialog, plus its « Retirer le fichier » action):
     * - [date] and [reference] are always overwritten — absent (or a blank reference) clears them;
     * - a new [file] replaces the stored one; no file (absent or an empty part) keeps the stored one, unless
     *   [removeFile] is set: the stored file is then dropped (a no-op when there is none, so a replay succeeds);
     * - [removeFile] together with a new [file] is refused: the call would both drop and replace the file;
     * - when the date, the reference and the file are all empty afterwards, the proof is deleted.
     *
     * The payout row is locked for the update, so two concurrent first saves cannot both insert.
     *
     * @param campaignId Campaign the payout must belong to.
     * @param payoutId The payout to prove.
     * @param userId Authenticated association user (User id), recorded as `updated_by`.
     * @param date Date of the proof document.
     * @param reference Reference of the proof document; trimmed, blank means none.
     * @param file New proof file, if any.
     * @param removeFile Drops the stored file (« Retirer le fichier »); must not come with a new [file].
     * @return the payout with its proof (null when deleted or nothing was ever entered).
     * @throws PayoutProofException (422) [PayoutProofErrorCode.PROOF_REFERENCE_TOO_LONG] if the reference is too long;
     *   [PayoutProofErrorCode.PROOF_FILE_REJECTED] if the file is too big, of another type than PDF / JPEG / PNG, or its
     *   bytes do not match its declared type; [PayoutProofErrorCode.PROOF_REMOVE_AND_REPLACE_FILE] if [removeFile] comes
     *   with a new [file].
     * @throws NotFoundException if the payout does not exist in this campaign of the user's association.
     */
    @Transactional
    fun saveProof(
        campaignId: UUID,
        payoutId: UUID,
        userId: UUID,
        date: LocalDate?,
        reference: String?,
        file: MultipartFile?,
        removeFile: Boolean,
    ): PayoutDto {
        val cleanReference = reference?.trim()?.ifEmpty { null }
        if (cleanReference != null && cleanReference.length > REFERENCE_MAX_LENGTH) {
            throw PayoutProofException(
                PayoutProofErrorCode.PROOF_REFERENCE_TOO_LONG, "The reference exceeds $REFERENCE_MAX_LENGTH characters",
            )
        }
        val newFile = file?.takeUnless { it.isEmpty }
        if (removeFile && newFile != null) {
            throw PayoutProofException(
                PayoutProofErrorCode.PROOF_REMOVE_AND_REPLACE_FILE, "A new proof file cannot be sent with removeFile=true",
            )
        }
        newFile?.let(::validateFile)

        val associationId = resolveAssociationId(userId)
        payoutRepository.findByCampaignIdAndIdAndCampaignAssociationId(campaignId, payoutId, associationId)
            ?: throw NotFoundException("Payout not found: $payoutId")
        // Any status: a proof can be attached from the issuance of the payout on (PENDING) — Lot 5 of the post-sprint.
        val payout = payoutRepository.findByIdForUpdate(payoutId)
            ?: throw NotFoundException("Payout not found: $payoutId")

        val existing = proofRepository.findByPayoutId(payoutId)
        val hadFile = existing?.hasFile == true
        if (date == null && cleanReference == null && newFile == null && (!hadFile || removeFile)) {
            if (existing != null) {
                proofRepository.delete(existing)
                log.info("Payout proof deleted: payout={}, user={}", payoutId, userId)
            }
            return payout.toDto(proof = null)
        }

        // PostgreSQL keeps microseconds (rounded): the instant returned is the one stored.
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val proof = existing ?: PayoutProof(payoutId = payoutId, createdAt = now, updatedAt = now, updatedBy = userId)
        proof.proofDate = date
        proof.reference = cleanReference
        proof.updatedAt = now
        proof.updatedBy = userId
        if (newFile != null) {
            // After validate(), the declared type is the one the bytes were checked against.
            proof.attachFile(cleanFileName(newFile), newFile.contentType!!, newFile.bytes)
        } else if (removeFile) {
            proof.detachFile()
        }
        proofRepository.save(proof)
        log.info(
            "Payout proof {}: payout={}, user={}, fileReplaced={}, fileRemoved={}",
            if (existing == null) "created" else "updated", payoutId, userId, newFile != null,
            removeFile && hadFile,
        )
        return payout.toDto(proof = proof.toDto())
    }

    /**
     * The stored file of the proof of [payoutId].
     *
     * @param campaignId Campaign the payout must belong to.
     * @param payoutId The proven payout.
     * @param userId Authenticated association user (User id).
     * @throws NotFoundException if the payout does not exist in this campaign of the user's association, or has no
     *   proof file.
     */
    @Transactional(readOnly = true)
    fun downloadFile(campaignId: UUID, payoutId: UUID, userId: UUID): PayoutProofFile {
        val associationId = resolveAssociationId(userId)
        payoutRepository.findByCampaignIdAndIdAndCampaignAssociationId(campaignId, payoutId, associationId)
            ?: throw NotFoundException("Payout not found: $payoutId")
        val proof = proofRepository.findByPayoutId(payoutId)?.takeIf { it.hasFile }
            ?: throw NotFoundException("No proof file for payout $payoutId")
        return PayoutProofFile(proof.fileName!!, proof.contentType!!, proof.content!!)
    }

    /**
     * Proofs of [payoutIds] keyed by payout id, in one query that never loads a file; payouts without a proof are
     * absent. No query when [payoutIds] is empty. No ownership check: callers pass payouts they already scoped.
     */
    fun proofsByPayoutId(payoutIds: Collection<UUID>): Map<UUID, PayoutProofDto> {
        if (payoutIds.isEmpty()) return emptyMap()
        return proofRepository.findSummariesByPayoutIdIn(payoutIds).associate { it.payoutId to it.toDto() }
    }

    /** Proof of a single payout, without loading its file; null when it has none. See [proofsByPayoutId]. */
    fun proofOf(payoutId: UUID): PayoutProofDto? = proofsByPayoutId(listOf(payoutId))[payoutId]

    /**
     * Runs the shared [UploadedFileValidator] and turns its refusal into [PayoutProofErrorCode.PROOF_FILE_REJECTED].
     * The validator's message names the declared type (client input): the response carries a fixed message instead.
     */
    private fun validateFile(file: MultipartFile) {
        try {
            UploadedFileValidator.validate(file, ALLOWED_MIME)
        } catch (rejected: UnprocessableEntityException) {
            // Validator message deliberately dropped: it echoes the declared type.
            throw PayoutProofException(
                PayoutProofErrorCode.PROOF_FILE_REJECTED,
                "The proof file must be a PDF, JPEG or PNG of at most ${UploadedFileValidator.MAX_FILE_SIZE / (1024 * 1024)} MB " +
                    "whose content matches its type",
            )
        }
    }

    /** The uploaded file name without any client path, capped to the column length; a generic name when absent. */
    private fun cleanFileName(file: MultipartFile): String =
        (file.originalFilename ?: "").substringAfterLast('/').substringAfterLast('\\').trim()
            .ifEmpty { "proof" }
            .take(FILE_NAME_MAX_LENGTH)

    private fun PayoutProof.toDto() = PayoutProofDto(
        date = proofDate,
        reference = reference,
        fileName = fileName,
        hasFile = hasFile,
    )

    private fun resolveAssociationId(userId: UUID): UUID =
        associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
            .id!!
}
