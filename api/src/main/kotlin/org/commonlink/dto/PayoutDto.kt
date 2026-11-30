package org.commonlink.dto

import org.commonlink.entity.BridgePaymentStatus
import org.commonlink.entity.Payout
import org.commonlink.entity.PayoutErrorCode
import org.commonlink.entity.PayoutKind
import org.commonlink.entity.PayoutStatus
import org.commonlink.repository.PayoutProofSummary
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Response DTO for a single [org.commonlink.entity.Payout].
 *
 * @param id Payout UUID.
 * @param campaignId Campaign the payout belongs to.
 * @param payeeId Payee receiving the funds.
 * @param payeeName Registered name of the payee.
 * @param payeeIbanId IBAN record used for the transfer.
 * @param ibanValue Masked or full IBAN string.
 * @param amount Amount in euros.
 * @param kind High-level category (REMUNERATION or EXPENSE).
 * @param typeCode French plan comptable code, e.g. "606-mat", "641-rem".
 * @param publicRef Opaque public reference (« N° d'opération » of accounting exports); null for older payouts.
 * @param label Justification text provided by the association.
 * @param status Current lifecycle status.
 * @param createdAt When the payout was created.
 * @param confirmedAt When the payout was confirmed; null if still PENDING.
 * @param onchainJobId UUID of the on-chain job enqueued on confirmation; null until confirmed.
 * @param proof Proof (« justificatif ») entered by the association, or null when there is none. Any payout can carry
 *   one, whatever its status; filled by the list/get/proof endpoints only — create/confirm/cancel do not look it up
 *   and return null (a created payout has none yet; the frontend re-reads the list after confirm and cancel).
 */
data class PayoutDto(
    val id: UUID,
    val campaignId: UUID,
    val payeeId: UUID,
    val payeeName: String,
    val payeeIbanId: UUID,
    val ibanValue: String,
    val amount: BigDecimal,
    val kind: PayoutKind,
    val typeCode: String,
    val publicRef: UUID?,
    val label: String,
    val status: PayoutStatus,
    val createdAt: Instant,
    val confirmedAt: Instant?,
    val onchainJobId: UUID?,
    /**
     * State of the real SEPA transfer at Bridge, or null when no transfer has been initiated.
     * Distinct from [status]: it lets the UI show "awaiting bank authorisation" or "in transit"
     * without altering the three-state lifecycle that balance and KPI computations depend on.
     */
    val bridgeStatus: BridgePaymentStatus? = null,
    /**
     * Stable cause of the last failure, which the frontend turns into a sentence.
     *
     * Replaces exposing [org.commonlink.entity.Payout.bridgeLastError], which mixed Bridge's bare
     * ISO codes with our own English messages — one of them carrying a payout id — and was shown
     * verbatim in a tooltip meant for an association.
     */
    val bridgeLastErrorCode: PayoutErrorCode? = null,
    /**
     * URL the association must open to authorise the transfer at its own bank. Non-null while a
     * confirmed payout still awaits that authorisation.
     */
    val bridgeCheckoutUrl: String? = null,
    /**
     * Bridge's own identifier for the transfer, or null until one has been ordered.
     *
     * The only reference a payout ever carries that also exists outside CommonLink, which is why
     * the journal shows it: it is what a support request about "this transfer" can be about. It
     * appears when Bridge reports the transaction, so a payout that never reached a bank has none.
     */
    val bridgePaymentTransactionId: String? = null,
    val proof: PayoutProofDto? = null,
)

/**
 * Proof (« justificatif ») of a payout as shown to the association, without the file itself (downloaded separately).
 *
 * @param date Date of the proof document, if entered.
 * @param reference Reference of the proof document (e.g. invoice number), if entered.
 * @param fileName Name of the stored file, or null when the proof has no file.
 * @param hasFile Whether a file can be downloaded (`GET …/proof/file`).
 */
data class PayoutProofDto(
    val date: LocalDate?,
    val reference: String?,
    val fileName: String?,
    val hasFile: Boolean,
)

/** Maps the file-less projection of a proof to its DTO. */
fun PayoutProofSummary.toDto() = PayoutProofDto(
    date = proofDate,
    reference = reference,
    fileName = fileName,
    hasFile = fileName != null,
)

/**
 * Maps a payout to its DTO.
 *
 * @param proof The payout's proof, looked up by the caller in one batch query (null when it has none, or when the
 *   caller knows none can exist).
 */
fun Payout.toDto(proof: PayoutProofDto? = null) = PayoutDto(
    id = id,
    campaignId = campaign.id!!,
    payeeId = payee.id!!,
    payeeName = payee.name,
    payeeIbanId = payeeIbanId,
    ibanValue = payeeIbanValue,
    amount = amount,
    kind = kind,
    typeCode = typeCode,
    publicRef = publicRef,
    label = label,
    status = status,
    createdAt = createdAt,
    confirmedAt = confirmedAt,
    onchainJobId = onchainJobId,
    bridgeStatus = bridgeStatus,
    bridgeLastErrorCode = bridgeLastErrorCode,
    bridgeCheckoutUrl = bridgeCheckoutUrl,
    bridgePaymentTransactionId = bridgePaymentTransactionId,
    proof = proof,
)
