package org.commonlink.dto

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceContest
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.service.BillingContestDeadlines
import org.commonlink.service.BillingContestService
import org.commonlink.service.BillingInvoiceDisplay
import org.commonlink.service.BillingSuspensionService
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * One invoice of an association as the curator sees it (billing sprint F6, plan F, C13): where its settlement stands,
 * whether it is contested, its contestations past and in force ([AdminBillingContestDto]), and its last debit. No IBAN,
 * no e-mail of the association.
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
    @field:Schema(description = "Its contestations, oldest first, the one in force (not lifted) included; empty when never contested")
    val contests: List<AdminBillingContestDto>,
)

/**
 * One contestation of an invoice as the curator sees it (article 36 of the terms, Julian's request of 17/12/2026), kept
 * after its lifting. The two deadlines are computed by [BillingContestDeadlines], for information only.
 */
@Schema(description = "A contestation of an invoice, kept after its lifting (article 36)")
data class AdminBillingContestDto(
    @field:Schema(description = "Day the association sent its message (Paris day)")
    val messageSentOn: LocalDate,
    @field:Schema(description = "When the curator recorded the contestation")
    val contestedAt: Instant,
    @field:Schema(description = "E-mail of the curator who recorded it; null when the user no longer exists")
    val contestedByEmail: String?,
    @field:Schema(description = "When it was lifted; null while in force")
    val liftedAt: Instant?,
    @field:Schema(description = "E-mail of the curator who lifted it; null while in force or when the user no longer exists")
    val liftedByEmail: String?,
    @field:Schema(description = "Answer given to the association, entered at the lifting; null while in force")
    val answer: String?,
    @field:Schema(
        description = "Last day to acknowledge the message: messageSentOn + 10 working days (Monday to Saturday, French " +
            "public holidays excluded); shown, never enforced",
    )
    val acknowledgeBy: LocalDate,
    @field:Schema(description = "Last day to answer the message: messageSentOn + 2 months; shown, never enforced")
    val answerBy: LocalDate,
)

/**
 * Body of `POST /api/admin/associations/{associationId}/billing/invoices/{invoiceId}/contest`.
 *
 * @property messageSentOn the day the association sent its message (`YYYY-MM-DD`); mandatory (422 by bean validation when
 *   missing, nullable for that reason); not after today, Europe/Paris (422 with `code`
 *   `BILLING_CONTEST_MESSAGE_IN_FUTURE`, checked by [BillingContestService.contest]; mirrored by the curator card).
 */
data class BillingContestRequest(
    @field:NotNull
    val messageSentOn: LocalDate? = null,
)

/**
 * Body of `POST /api/admin/associations/{associationId}/billing/invoices/{invoiceId}/resume`.
 *
 * @property answer the answer given to the association; mandatory, non-blank, at most
 *   [BillingContestService.ANSWER_MAX_LENGTH] characters, stored trimmed (mirrored by the curator card, which sends it
 *   trimmed); kept in the contestation's row, never sent by the application nor logged. Nullable so that a missing answer
 *   is a 422 (bean validation) like a blank one, not a 400.
 */
data class BillingContestLiftRequest(
    @field:NotBlank
    @field:Size(max = BillingContestService.ANSWER_MAX_LENGTH)
    val answer: String? = null,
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

/** Curator view of this contestation; [emails]: e-mail by user id (a user that no longer exists is absent). */
fun BillingInvoiceContest.toAdminDto(emails: Map<UUID, String>) = AdminBillingContestDto(
    messageSentOn = messageSentOn,
    contestedAt = contestedAt,
    contestedByEmail = emails[contestedBy],
    liftedAt = liftedAt,
    liftedByEmail = liftedBy?.let { emails[it] },
    answer = answer,
    acknowledgeBy = BillingContestDeadlines.acknowledgeBy(messageSentOn),
    answerBy = BillingContestDeadlines.answerBy(messageSentOn),
)

/** Curator view of this invoice, with its [lastDebit] (null when never debited) and its [contests], oldest first. */
fun BillingInvoice.toAdminDto(lastDebit: BillingDebit?, contests: List<AdminBillingContestDto>) = AdminBillingInvoiceDto(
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
    contests = contests,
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
    @field:Schema(description = "Day the formal notice was sent to the association (Paris day); null when not suspended")
    val formalNoticeSentOn: LocalDate? = null,
)

/**
 * Body of `POST /api/admin/associations/{associationId}/billing/suspension` (suspension for non-payment).
 *
 * @property reason why the curator suspends; mandatory, non-blank, at most [BillingSuspensionService.REASON_MAX_LENGTH]
 *   characters after trim (mirrored by the curator card); kept in the suspension row and the compliance journal, never
 *   sent to the association. Nullable so that a missing reason is a 422 (bean validation) like a blank one, not a 400.
 * @property formalNoticeSentOn the day the formal notice was sent to the association (`YYYY-MM-DD`); mandatory (422 by
 *   bean validation when missing, nullable for that reason); not after today and at least
 *   [BillingSuspensionService.FORMAL_NOTICE_MIN_DAYS] days ago, Europe/Paris (422 with a `code`, checked by the service;
 *   mirrored by the curator card).
 */
data class BillingSuspendRequest(
    @field:NotBlank
    @field:Size(max = BillingSuspensionService.REASON_MAX_LENGTH)
    val reason: String? = null,
    @field:NotNull
    val formalNoticeSentOn: LocalDate? = null,
)

/**
 * Body of `DELETE /api/admin/associations/{associationId}/billing/suspension` (manual lifting).
 *
 * @property reason why the curator lifts; mandatory, non-blank, at most [BillingSuspensionService.REASON_MAX_LENGTH]
 *   characters after trim (mirrored by the curator card); kept in the suspension row and the compliance journal, never
 *   sent to the association. Nullable so that a missing reason is a 422 (bean validation) like a blank one, not a 400.
 */
data class BillingSuspensionLiftRequest(
    @field:NotBlank
    @field:Size(max = BillingSuspensionService.REASON_MAX_LENGTH)
    val reason: String? = null,
)
