package org.commonlink.service

import org.commonlink.entity.BillingInvoiceIssueProblem
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.repository.BillingInvoiceDocumentRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Every state change of a monthly invoice during its issue at Qonto and its sending (billing sprint F4, C3 and C4): one
 * short transaction per method, committed before the caller makes any HTTP call, never a call to Qonto here. A separate
 * bean from [MonthlyInvoiceIssueService] and [MonthlyInvoiceDeliverer] so that its transactions apply (no
 * self-invocation).
 *
 * - The three **claims** are conditional native updates (status, and lease, in the `WHERE`): of two instances, one
 *   only gets the row; they return whether this call took it.
 * - The other changes read the invoice under a row lock (`SELECT … FOR UPDATE`) and act only when its status is the one
 *   expected: an invoice another instance has moved on is left alone (false returned). They are written by dirty
 *   checking at the commit of the method's transaction.
 * - Recording a reason returns whether it **changed**, so that the caller raises an alert once per change and not at
 *   each pass (C5).
 *
 * Instants come truncated to the microsecond from the callers (PostgreSQL precision).
 */
@Service
class MonthlyInvoiceIssueStore(
    private val invoiceRepository: BillingInvoiceRepository,
    private val documentRepository: BillingInvoiceDocumentRepository,
) {

    /**
     * Takes `CALCULATED` invoice [id] for its creation at Qonto: `ISSUING`, lease [now], first attempt kept or set to
     * [now], [issueDate] and [dueDate] written (C3: the row says "maybe created" before the call).
     *
     * @return false when the invoice is no longer `CALCULATED`.
     */
    @Transactional
    fun claimForIssue(id: UUID, now: Instant, issueDate: LocalDate, dueDate: LocalDate): Boolean =
        invoiceRepository.claimForIssue(id, now, issueDate, dueDate) == 1

    /**
     * Takes back `ISSUING` invoice [id] whose lease ended before [cutoff] (`now − lease`), for the search at Qonto.
     *
     * @return false while another instance holds a lease, or when the invoice is no longer `ISSUING`.
     */
    @Transactional
    fun claimIssuing(id: UUID, now: Instant, cutoff: Instant): Boolean = invoiceRepository.claimIssuing(id, now, cutoff) == 1

    /**
     * Takes `ISSUED` invoice [id] for its sending, unless another instance holds a lease ending after [cutoff].
     *
     * @return false when not taken.
     */
    @Transactional
    fun claimForSending(id: UUID, now: Instant, cutoff: Instant): Boolean =
        invoiceRepository.claimForSending(id, now, cutoff) == 1

    /**
     * New dates for `ISSUING` invoice [id] before a new creation, after a search that found nothing at Qonto; the lease
     * becomes [now].
     *
     * @return false when the invoice is no longer `ISSUING`.
     */
    @Transactional
    fun redateIssuing(id: UUID, now: Instant, issueDate: LocalDate, dueDate: LocalDate): Boolean {
        val invoice = invoiceRepository.findForUpdate(id)?.takeIf { it.status == BillingInvoiceStatus.ISSUING } ?: return false
        invoice.issueDate = issueDate
        invoice.dueDate = dueDate
        invoice.claimedAt = now
        invoice.updatedAt = now
        return true
    }

    /**
     * `ISSUING` → `ISSUED` with Qonto's id, number and dates, issued at [now] (start of the 24-hour wait for the PDF and
     * for Qonto); lease and reason cleared.
     *
     * @return false when the invoice is no longer `ISSUING`.
     */
    @Transactional
    fun markIssued(id: UUID, now: Instant, qontoInvoiceId: String, number: String, issueDate: LocalDate, dueDate: LocalDate): Boolean {
        val invoice = invoiceRepository.findForUpdate(id)?.takeIf { it.status == BillingInvoiceStatus.ISSUING } ?: return false
        invoice.status = BillingInvoiceStatus.ISSUED
        invoice.issuedAt = now
        invoice.qontoInvoiceId = qontoInvoiceId
        invoice.qontoInvoiceNumber = number
        invoice.issueDate = issueDate
        invoice.dueDate = dueDate
        invoice.claimedAt = null
        invoice.issueProblem = null
        invoice.updatedAt = now
        return true
    }

    /**
     * `ISSUING` → `BLOCKED` for [problem]; Qonto's id and number kept for the record when there is one invoice
     * ([qontoInvoiceId] and [number] null otherwise). Lease cleared.
     *
     * @return false when the invoice is no longer `ISSUING`.
     */
    @Transactional
    fun markBlocked(id: UUID, now: Instant, problem: BillingInvoiceIssueProblem, qontoInvoiceId: String?, number: String?): Boolean {
        val invoice = invoiceRepository.findForUpdate(id)?.takeIf { it.status == BillingInvoiceStatus.ISSUING } ?: return false
        invoice.status = BillingInvoiceStatus.BLOCKED
        invoice.issueProblem = problem
        invoice.qontoInvoiceId = qontoInvoiceId
        invoice.qontoInvoiceNumber = number
        invoice.claimedAt = null
        invoice.updatedAt = now
        return true
    }

    /**
     * `ISSUING` → `CALCULATED` after a refusal of Qonto or a failed condition (nothing exists at Qonto); lease cleared,
     * first attempt kept. [problem] replaces the recorded reason when given; null leaves it as it is (`issue_date_in_future`:
     * not a problem, just too early).
     *
     * @return true when [problem] is given and differs from the reason recorded before (alert once per change).
     */
    @Transactional
    fun backToCalculated(id: UUID, now: Instant, problem: BillingInvoiceIssueProblem?): Boolean {
        val invoice = invoiceRepository.findForUpdate(id)?.takeIf { it.status == BillingInvoiceStatus.ISSUING } ?: return false
        val changed = problem != null && invoice.issueProblem != problem
        invoice.status = BillingInvoiceStatus.CALCULATED
        if (problem != null) invoice.issueProblem = problem
        invoice.claimedAt = null
        invoice.updatedAt = now
        return changed
    }

    /**
     * Records why invoice [id], in status [expected] (`CALCULATED` or `ISSUED`), waits, and clears its lease.
     *
     * @return true when the reason changed (alert once per change); false when it was already recorded or the invoice
     *   is no longer in [expected].
     */
    @Transactional
    fun recordProblem(id: UUID, expected: BillingInvoiceStatus, problem: BillingInvoiceIssueProblem, now: Instant): Boolean {
        val invoice = invoiceRepository.findForUpdate(id)?.takeIf { it.status == expected } ?: return false
        val changed = invoice.issueProblem != problem
        invoice.issueProblem = problem
        invoice.claimedAt = null
        invoice.updatedAt = now
        return changed
    }

    /** Clears the lease of invoice [id] when it is still in [expected] (to be retried at the next pass). */
    @Transactional
    fun releaseClaim(id: UUID, expected: BillingInvoiceStatus, now: Instant) {
        val invoice = invoiceRepository.findForUpdate(id)?.takeIf { it.status == expected && it.claimedAt != null } ?: return
        invoice.claimedAt = null
        invoice.updatedAt = now
    }

    /**
     * `ISSUED` → `SENT`: our e-mail left at [now] (the prior notification), by [channel], announcing [settlement] on
     * [settlementDate] (the date F5 debits at); lease and reason cleared.
     *
     * @return false when the invoice is no longer `ISSUED`.
     */
    @Transactional
    fun markSent(
        id: UUID,
        now: Instant,
        channel: BillingInvoiceSendChannel,
        settlement: BillingInvoiceSettlement,
        settlementDate: LocalDate,
    ): Boolean {
        val invoice = invoiceRepository.findForUpdate(id)?.takeIf { it.status == BillingInvoiceStatus.ISSUED } ?: return false
        invoice.status = BillingInvoiceStatus.SENT
        invoice.sentAt = now
        invoice.sentChannel = channel
        invoice.announcedSettlement = settlement
        invoice.announcedSettlementDate = settlementDate
        invoice.claimedAt = null
        invoice.issueProblem = null
        invoice.updatedAt = now
        return true
    }

    /**
     * Stores the PDF of invoice [id] unless it is already stored (`ON CONFLICT DO NOTHING`).
     *
     * @return true when stored by this call.
     */
    @Transactional
    fun storePdf(id: UUID, fileName: String, pdfBytes: ByteArray, now: Instant): Boolean =
        documentRepository.insertIfAbsent(id, fileName, pdfBytes, now) == 1
}
