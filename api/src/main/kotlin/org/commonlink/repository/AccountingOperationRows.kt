package org.commonlink.repository

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * A confirmed donation arrived on the association's account, as the accounting page reads it
 * ([DonationRepository.findAccountingRows]): scalars only, so neither the donation receipt's PDF nor any lazy relation
 * is ever loaded.
 *
 * @property donorDisplayName The donor's display name, **not yet masked**: the service applies the anonymity rule of
 *   the campaign Donors tab before anything (search, sort, response) can see it.
 * @property donorAnonymous Whether the donor chose to stay anonymous.
 * @property receiptNumber Number of the donation's tax receipt (`AAAA-NNNN`), or null when none was issued.
 * @property paidAt When the money was paid to the association's account: HelloAsso's payout date, else its first
 *   observation, else the arrival instant (see [DonationRepository.findAccountingRows]).
 * @property exported Whether a baseline export of the association already contained the donation.
 */
data class DonationOperationRow(
    val id: UUID,
    val confirmedAt: Instant,
    val amount: BigDecimal,
    val typeCode: String,
    val publicRef: UUID?,
    val campaignId: UUID,
    val campaignName: String,
    val donorDisplayName: String?,
    val donorAnonymous: Boolean,
    val receiptNumber: String?,
    val paidAt: Instant,
    val exported: Boolean,
)

/**
 * A confirmed payout as the accounting page reads it ([PayoutRepository.findAccountingRows]): scalars only, the
 * proof's metadata included (left join), its file never.
 *
 * @property proofId Id of the payout's proof, or null when it has none; [proofDate], [proofReference] and
 *   [proofFileName] are then null too.
 * @property exported Whether a baseline export of the association already contained the payout.
 */
data class PayoutOperationRow(
    val id: UUID,
    val confirmedAt: Instant,
    val amount: BigDecimal,
    val typeCode: String,
    val publicRef: UUID?,
    val label: String,
    val payeeName: String,
    val campaignId: UUID,
    val campaignName: String,
    val proofId: UUID?,
    val proofDate: LocalDate?,
    val proofReference: String?,
    val proofFileName: String?,
    val exported: Boolean,
)

/**
 * Counters of an association's confirmed operations of one kind, for the accounting summary.
 *
 * @property total Number of confirmed operations.
 * @property notExported Number of them absent from every baseline export (null when [total] is 0: SQL `SUM` of no
 *   row).
 * @property firstConfirmedAt Confirmation instant of the oldest one, or null when there is none.
 */
data class AccountingOperationStats(
    val total: Long,
    val notExported: Long?,
    val firstConfirmedAt: Instant?,
)

/**
 * Oldest confirmed operation of one kind in one campaign, for the accounting summary (bound of the card's ‹ navigation
 * when a campaign is selected).
 *
 * @property campaignId The campaign.
 * @property firstConfirmedAt Confirmation instant of its oldest operation of that kind.
 */
data class CampaignFirstOperation(
    val campaignId: UUID,
    val firstConfirmedAt: Instant,
)
