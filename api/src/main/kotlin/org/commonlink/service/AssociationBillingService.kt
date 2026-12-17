package org.commonlink.service

import org.commonlink.config.BillingProperties
import org.commonlink.dto.AssociationBilledDonationDto
import org.commonlink.dto.AssociationBillingEstimateDto
import org.commonlink.dto.AssociationBillingSummaryDto
import org.commonlink.dto.AssociationInvoiceDetailDto
import org.commonlink.dto.AssociationInvoiceLineDto
import org.commonlink.dto.AssociationInvoiceLineKind
import org.commonlink.dto.AssociationInvoiceSort
import org.commonlink.dto.AssociationInvoiceSummaryDto
import org.commonlink.dto.AssociationInvoiceTransferDto
import org.commonlink.dto.BillingInvoiceDisplayStatus
import org.commonlink.dto.BillingInvoicePdfDownload
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillableDonationDetailRow
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceDocumentRepository
import org.commonlink.repository.BillingInvoiceDonationRepository
import org.commonlink.repository.BillingInvoiceLineRepository
import org.commonlink.repository.BillingInvoiceNoticeRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.util.PageParams
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * The association's Billing screen (billing sprint F8, part 1): its invoices (list, detail, PDF) and the summary of the
 * current month. Read-only, from the database only: never a call to Qonto, HelloAsso or any other provider (a reader
 * of this screen must never wait for one, nor trigger one).
 *
 * The association is always the one of the connected user ([AssociationProfileRepository.findByUserId]); an invoice of
 * another association, or one it does not see ([BillingInvoiceDisplay.VISIBLE_STATUSES]), answers 404 like a missing one.
 * What each invoice shows is computed by [BillingInvoiceDisplay.of] on today's Paris date.
 */
@Service
@Transactional(readOnly = true)
class AssociationBillingService(
    private val profileRepository: AssociationProfileRepository,
    private val invoiceRepository: BillingInvoiceRepository,
    private val lineRepository: BillingInvoiceLineRepository,
    private val documentRepository: BillingInvoiceDocumentRepository,
    private val invoiceDonationRepository: BillingInvoiceDonationRepository,
    private val debitRepository: BillingDebitRepository,
    private val noticeRepository: BillingInvoiceNoticeRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val monthlyInvoiceService: MonthlyInvoiceService,
    private val properties: BillingProperties,
    private val transferDueReader: BillingTransferDueReader,
    private val suspensionRepository: BillingSuspensionRepository,
) {
    /** Clock of "today" and of the current month; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Largest page of the invoice list. */
        const val MAX_PAGE_SIZE = 100

        /** Beneficiary of a transfer to CommonLink, shown with its bank details. */
        const val TRANSFER_BENEFICIARY = "CommonLink"
    }

    /**
     * One page of the invoices of the association of user [userId], visible statuses only, sorted in the query on
     * [sort] in [direction], ties broken by id. The last debit and the notices sent of the page's invoices, and which of
     * them have their PDF, are read in one query each.
     *
     * @throws IllegalArgumentException (400) when [page] or [size] is out of range ([PageParams.requirePage]).
     * @throws NotFoundException when the user has no association profile.
     */
    fun listInvoices(
        userId: UUID,
        sort: AssociationInvoiceSort,
        direction: Sort.Direction,
        page: Int,
        size: Int,
    ): Page<AssociationInvoiceSummaryDto> {
        PageParams.requirePage(page, size, MAX_PAGE_SIZE)
        val associationId = associationIdOf(userId)
        val order = Sort.by(direction, sort.property).and(Sort.by(Sort.Direction.ASC, "id"))
        val invoices = invoiceRepository.findVisible(
            associationId, BillingInvoiceDisplay.VISIBLE_STATUSES, BillingInvoiceDisplay.HIDDEN_SETTLEMENT_PROBLEM,
            PageRequest.of(page, size, order),
        )
        val ids = invoices.content.map { it.id }
        // An empty page (no invoice, or past the last page): nothing more to read.
        if (ids.isEmpty()) return PageImpl(emptyList(), invoices.pageable, invoices.totalElements)
        val lastDebits = debitRepository.findByInvoiceIdInOrderByCreatedAtAsc(ids).associateBy { it.invoiceId }
        val notices = noticeRepository.findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(ids)
            .groupBy { it.invoiceId }
        val withPdf = documentRepository.findInvoiceIdsIn(ids).toSet()
        val today = today()
        return invoices.map { invoice ->
            val display = BillingInvoiceDisplay.of(invoice, lastDebits[invoice.id], notices[invoice.id].orEmpty(), today)
            AssociationInvoiceSummaryDto(
                id = invoice.id,
                number = invoice.qontoInvoiceNumber,
                periodMonth = invoice.periodMonth.toString(),
                totalAmount = invoice.totalAmount,
                displayStatus = display.status,
                displayDate = display.date,
                pdfAvailable = invoice.id in withPdf,
            )
        }
    }

    /**
     * Invoice [invoiceId] of the association of user [userId], with its lines and the donations each line billed
     * (grouped by the Paris month of their collection, [BillingPeriod.rowsBySourceMonth], like the pass that made the
     * lines), and CommonLink's bank details when they are configured and the invoice is to pay by transfer, or was
     * postponed by e-mail 5 and may still be paid early by transfer ([BillingInvoiceDisplay.earlyTransferDeadline],
     * the deadline then sent with them).
     *
     * @throws NotFoundException when the user has no association profile, or the invoice is not one it sees.
     */
    fun invoice(userId: UUID, invoiceId: UUID): AssociationInvoiceDetailDto {
        val invoice = visibleInvoice(userId, invoiceId)
        val lastDebit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).lastOrNull()
        val notices = noticeRepository.findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(listOf(invoice.id))
        val display = BillingInvoiceDisplay.of(invoice, lastDebit, notices, today())
        val donationsByMonth = BillingPeriod.rowsBySourceMonth(invoiceDonationRepository.findInvoiceDonations(invoice.id))
        val lines = lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id).map { line ->
            AssociationInvoiceLineDto(
                kind = if (line.isLate()) AssociationInvoiceLineKind.LATE else AssociationInvoiceLineKind.MONTH,
                sourceMonth = line.sourceMonth.toString(),
                periodMonth = line.periodMonth.toString(),
                baseAmount = line.baseAmount,
                netAmount = line.netAmount,
                donations = donationsByMonth[line.sourceMonth].orEmpty().map { it.toDto() },
            )
        }
        val earlyDeadline = BillingInvoiceDisplay.earlyTransferDeadline(invoice, notices, today())
        val transfer = properties.transfer.takeIf {
            it.configured && (display.status == BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER || earlyDeadline != null)
        }?.let { AssociationInvoiceTransferDto(TRANSFER_BENEFICIARY, it.iban, it.bic, invoice.qontoInvoiceNumber, earlyDeadline) }
        return AssociationInvoiceDetailDto(
            id = invoice.id,
            number = invoice.qontoInvoiceNumber,
            periodMonth = invoice.periodMonth.toString(),
            displayStatus = display.status,
            displayDate = display.date,
            pdfAvailable = documentRepository.existsById(invoice.id),
            feeRate = invoice.feeRate,
            vatRate = invoice.vatRate,
            baseAmount = invoice.baseAmount,
            netAmount = invoice.netAmount,
            vatAmount = invoice.vatAmount,
            totalAmount = invoice.totalAmount,
            lines = lines,
            transfer = transfer,
        )
    }

    /**
     * The stored PDF of invoice [invoiceId] of the association of user [userId]. Ownership and visibility are checked
     * before the document is read.
     *
     * @throws NotFoundException when the user has no association profile, the invoice is not one it sees, or it has no
     *   PDF yet.
     */
    fun invoicePdf(userId: UUID, invoiceId: UUID): BillingInvoicePdfDownload {
        val invoice = visibleInvoice(userId, invoiceId)
        val document = documentRepository.findById(invoice.id).orElseThrow { NotFoundException("Invoice PDF not found") }
        return BillingInvoicePdfDownload(document.fileName, document.pdfBytes)
    }

    /**
     * The summary of the association of user [userId]: the estimate of the current Paris month with its donations
     * ([MonthlyInvoiceService.estimateWithDonations], the same rows as the pass of the 1st would take), the day it is
     * invoiced (the 1st of the next month), the day it is debited (the 15th of the next month) when the invoice e-mail
     * would announce a debit ([MonthlyInvoiceDeliverer.announcesDebit], so the screen never contradicts the e-mail; Klem,
     * 15/12/2026), and whether an invoice is to pay by
     * transfer ([BillingTransferDueReader.hasInvoiceToPayByTransfer], the rule the « Mandat de prélèvement » tab reads too),
     * and the Paris date since which the collection is suspended for non-payment (banner B4c, billing sprint part 2,
     * point 4; the suspension in force, as [DirectDebitMandateStandingService.standing] reads it) with, while it is, the
     * debit date of the invoices taken up on a new mandate ([BillingTransferDueReader.dueInvoicesDebitOn], Julian's
     * answers of 17/12/2026; the same value as the mandate tab's).
     *
     * @throws NotFoundException when the user has no association profile.
     */
    fun summary(userId: UUID): AssociationBillingSummaryDto {
        val associationId = associationIdOf(userId)
        val now = clock.instant()
        val current = BillingPeriod.monthOf(now)
        val next = current.plusMonths(1)
        val debitDate = next.atDay(BillingPeriod.DUE_DAY)
        val debitAnnounced = MonthlyInvoiceDeliverer.announcesDebit(
            mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)),
        )
        val toPayByTransfer = transferDueReader.hasInvoiceToPayByTransfer(associationId)
        val suspension = suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId)
        val estimate = monthlyInvoiceService.estimateWithDonations(associationId, now)?.let { details ->
            AssociationBillingEstimateDto(
                base = details.estimate.base,
                net = details.estimate.net,
                vat = details.estimate.vat,
                total = details.estimate.total,
                donationCount = details.estimate.donationCount,
                donations = details.donations.map { it.toDto() },
            )
        }
        return AssociationBillingSummaryDto(
            estimate = estimate,
            period = current.toString(),
            nextInvoiceDate = next.atDay(1),
            nextDebitDate = if (debitAnnounced) debitDate else null,
            hasInvoiceToPayByTransfer = toPayByTransfer,
            nonPaymentSuspendedOn = suspension?.let { BillingPeriod.dayOf(it.suspendedAt) },
            dueInvoicesDebitOn = suspension?.let { transferDueReader.dueInvoicesDebitOn(associationId) },
        )
    }

    /** The association of user [userId]; 404 without one. */
    private fun associationIdOf(userId: UUID): UUID =
        profileRepository.findByUserId(userId).orElseThrow { NotFoundException("Association profile not found") }.id!!

    /** Invoice [invoiceId] if it belongs to the association of user [userId] and is visible; 404 otherwise. */
    private fun visibleInvoice(userId: UUID, invoiceId: UUID): BillingInvoice =
        invoiceRepository.findVisibleById(
            invoiceId, associationIdOf(userId), BillingInvoiceDisplay.VISIBLE_STATUSES, BillingInvoiceDisplay.HIDDEN_SETTLEMENT_PROBLEM,
        )
            ?: throw NotFoundException("Invoice not found")

    /** Today in Europe/Paris. */
    private fun today(): LocalDate = BillingPeriod.dayOf(clock.instant())

    /** A donation as listed on the screen: Paris day, campaign name, amount; no donor data. */
    private fun BillableDonationDetailRow.toDto() =
        AssociationBilledDonationDto(BillingPeriod.dayOf(getConfirmedAt()), getCampaignTitle(), getAmount())
}
