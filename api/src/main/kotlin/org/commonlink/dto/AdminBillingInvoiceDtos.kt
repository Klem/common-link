package org.commonlink.dto

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.service.BillingInvoiceDisplay
import org.commonlink.service.BillingSuspensionService
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * One invoice of an association as the curator sees it (billing sprint F6, plan F, C13): where its settlement stands,
 * whether it is contested, and its last debit. No IBAN, no e-mail.
 */
@Schema(description = "An association's monthly invoice, curator view (billing sprint F6)")
data class AdminBillingInvoiceDto(
    val id: UUID,
    @field:Schema(description = "Qonto invoice number, null before issue")
    val number: String?,
    @field:Schema(description = "Month of the donations billed, YYYY-MM", example = "2026-12")
    val periodMonth: String,
    @field:Schema(description = "Amount including VAT")
    val totalAmount: BigDecimal,
    val status: BillingInvoiceStatus,
    @field:Schema(description = "Why the invoice is handled by hand (status SETTLEMENT_FAILED)")
    val settlementProblem: BillingInvoiceSettlementProblem?,
    @field:Schema(description = "Why the invoice is to pay by transfer (status TRANSFER_DUE)")
    val transferReason: BillingInvoiceTransferReason?,
    @field:Schema(description = "Presentation of the debit under way: 1 (invoice e-mail), 2 (new presentation), 3 (postponement)")
    val presentation: Int,
    val announcedSettlement: BillingInvoiceSettlement?,
    @field:Schema(description = "Date announced to the association for the settlement under way")
    val announcedSettlementDate: LocalDate?,
    val paidAt: Instant?,
    @field:Schema(description = "When a curator contested it; null when not contested")
    val contestedAt: Instant?,
    val lastDebitStatus: BillingDebitStatus?,
    val lastDebitCollectionDate: LocalDate?,
    @field:Schema(description = "Whether the association reads « À régler par virement » for it (contested: false)")
    val toPayByTransfer: Boolean,
    @field:Schema(
        description = "Since when it is « À régler par virement »: its e-mail for a transfer invoice, otherwise its " +
            "entry into TRANSFER_DUE or SETTLEMENT_FAILED; null when not to pay by transfer or not recorded (before V124)",
    )
    val toPayByTransferSince: Instant?,
)

/** The outcome of a contestation (billing sprint F6, plan F). */
@Schema(description = "Contested invoice")
data class BillingContestResultDto(
    val invoice: AdminBillingInvoiceDto,
    @field:Schema(
        description = "True when its last debit already left for the bank (COLLECTED): it can no longer be stopped, " +
            "the transfer back is done by hand if the contestation is founded",
    )
    val debitAlreadySent: Boolean,
)

/** Curator view of this invoice, with its [lastDebit] (null when never debited). */
fun BillingInvoice.toAdminDto(lastDebit: BillingDebit?) = AdminBillingInvoiceDto(
    id = id,
    number = qontoInvoiceNumber,
    periodMonth = periodMonth.toString(),
    totalAmount = totalAmount,
    status = status,
    settlementProblem = settlementProblem,
    transferReason = transferReason,
    presentation = presentation.toInt(),
    announcedSettlement = announcedSettlement,
    announcedSettlementDate = announcedSettlementDate,
    paidAt = paidAt,
    contestedAt = contestedAt,
    lastDebitStatus = lastDebit?.status,
    lastDebitCollectionDate = lastDebit?.collectionDate,
    toPayByTransfer = BillingInvoiceDisplay.isToPayByTransfer(this),
    toPayByTransferSince = BillingInvoiceDisplay.toPayByTransferSince(this),
)

/**
 * The suspension for non-payment of an association as the curator sees it (billing sprint part 2, point 4, F9): answer
 * of `GET`, `POST` and `DELETE /api/admin/associations/{associationId}/billing/suspension`.
 */
@Schema(description = "Suspension for non-payment of an association, curator view (billing sprint part 2, point 4)")
data class AdminBillingSuspensionDto(
    @field:Schema(description = "Whether the collection is suspended for non-payment")
    val suspended: Boolean,
    @field:Schema(description = "When the suspension in force was decided; null when not suspended")
    val suspendedAt: Instant?,
    @field:Schema(description = "E-mail of the curator who decided it; null when not suspended or the user no longer exists")
    val suspendedByEmail: String?,
    @field:Schema(description = "The curator's reason; null when not suspended")
    val reason: String?,
    @field:Schema(description = "Whether an invoice is « À régler par virement » (the condition of a suspension)")
    val hasInvoiceToPayByTransfer: Boolean,
)

/**
 * Body of `POST` (suspension) and `DELETE` (manual lifting) `/api/admin/associations/{associationId}/billing/suspension`.
 *
 * @property reason why the curator suspends or lifts; mandatory, non-blank, at most
 *   [BillingSuspensionService.REASON_MAX_LENGTH] characters after trim (mirrored by the curator card); kept in the
 *   suspension row and the compliance journal, never sent to the association. Nullable so that a missing reason is a
 *   422 (bean validation) like a blank one, not a 400.
 */
data class BillingSuspensionRequest(
    @field:NotBlank
    @field:Size(max = BillingSuspensionService.REASON_MAX_LENGTH)
    val reason: String? = null,
)
