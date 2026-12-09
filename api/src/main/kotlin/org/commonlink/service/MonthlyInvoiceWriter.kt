package org.commonlink.service

import org.commonlink.repository.BillingInvoiceDonationRepository
import org.commonlink.repository.BillingInvoiceLineRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.YearMonth
import java.util.UUID

/** What [MonthlyInvoiceWriter.writeFor] did for one association and one month. */
enum class MonthlyInvoiceOutcome {
    /** The invoice was written with its lines and its donation links. */
    CREATED,

    /** The association already had an invoice for the month (another instance made it): nothing written. */
    ALREADY_INVOICED,

    /** No eligible donation left (taken meanwhile): nothing written, no invoice for a month without donations. */
    NOTHING_TO_BILL,
}

/**
 * Result of [MonthlyInvoiceWriter.writeFor], counted in the summary of the pass of the 1st.
 *
 * @property outcome               What was done.
 * @property lateLines             Late lines written (source month before the billed month); 0 unless [outcome] is
 *   [MonthlyInvoiceOutcome.CREATED].
 * @property unreferencedLateLines Among [lateLines], those whose month had no invoice to cite.
 */
data class MonthlyInvoiceWriteResult(
    val outcome: MonthlyInvoiceOutcome,
    val lateLines: Int = 0,
    val unreferencedLateLines: Int = 0,
)

/**
 * Writes the monthly invoice of one association (billing sprint F3 and F3 bis), in a transaction of its own: a separate
 * bean from [MonthlyInvoiceService] so that the transaction is not lost to self-invocation, and so that one
 * association's failure rolls back that association only.
 */
@Service
class MonthlyInvoiceWriter(
    private val invoiceRepository: BillingInvoiceRepository,
    private val lineRepository: BillingInvoiceLineRepository,
    private val linkRepository: BillingInvoiceDonationRepository,
) {

    companion object {
        /** Donation ids per link insert, well under PostgreSQL's bind parameter limit. */
        const val LINK_CHUNK = 1000
    }

    /**
     * Reads the eligible donations of [associationId] for [month] (`[floor, end)` of [BillingPeriod]), groups them by
     * source month ([BillingPeriod.bySourceMonth]) and calculates the invoice ([BillingCalculator.computeInvoice]): a
     * month line for the donations of [month], a late line per earlier month. Each late line cites the association's
     * invoice of its source month when there is one (read after the donations; null otherwise). Then inserts the invoice
     * with the totals, `ON CONFLICT DO NOTHING`; when inserted, inserts its lines from the same calculation and links
     * exactly the donations read, so the invoice's amounts are always the sums of its lines and its base the sum of its
     * links (a donation collected meanwhile stays unbilled and goes to the next invoice).
     *
     * @param now Creation instant of the invoice and its lines, truncated to the microsecond by the caller.
     * @throws IllegalStateException when a donation read is after [month], when fewer lines than calculated were
     *   inserted, or when fewer links than donations read were inserted (a donation vanished): the transaction rolls
     *   back, the association is retried at the next pass.
     */
    @Transactional
    fun writeFor(associationId: UUID, month: YearMonth, now: Instant): MonthlyInvoiceWriteResult {
        val donations = invoiceRepository.findBillableDonations(
            associationId, BillingPeriod.floorOf(month), BillingPeriod.endOf(month),
        )
        if (donations.isEmpty()) return MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.NOTHING_TO_BILL)

        val amounts = BillingCalculator.computeInvoice(BillingPeriod.bySourceMonth(donations))
        check(amounts.lines.all { it.sourceMonth <= month }) { "A donation billed for $month is dated after it" }
        // Read after the donations, by association: the cited invoice is always this association's. Should another
        // instance write the invoice of a source month meanwhile with the same donations, the link key rolls this back.
        val references = amounts.lines.filter { it.sourceMonth < month }.associate { line ->
            line.sourceMonth to invoiceRepository.findByAssociationIdAndPeriodMonth(associationId, line.sourceMonth)?.id
        }

        val invoiceId = UUID.randomUUID()
        val totals = amounts.totals
        val inserted = invoiceRepository.insertIfAbsent(
            id = invoiceId,
            associationId = associationId,
            periodMonth = month.atDay(1),
            base = totals.base,
            feeRate = totals.feeRate,
            net = totals.net,
            vatRate = totals.vatRate,
            vat = totals.vat,
            total = totals.total,
            now = now,
        )
        if (inserted == 0) return MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.ALREADY_INVOICED)

        val written = amounts.lines.sumOf { line ->
            lineRepository.insertLine(
                id = UUID.randomUUID(),
                invoiceId = invoiceId,
                periodMonth = month.atDay(1),
                sourceMonth = line.sourceMonth.atDay(1),
                base = line.amounts.base,
                feeRate = line.amounts.feeRate,
                net = line.amounts.net,
                vatRate = line.amounts.vatRate,
                vat = line.amounts.vat,
                total = line.amounts.total,
                referencedInvoiceId = references[line.sourceMonth],
                now = now,
            )
        }
        check(written == amounts.lines.size) { "Wrote $written lines out of ${amounts.lines.size}" }

        val linked = donations.map { it.getId() }.chunked(LINK_CHUNK).sumOf { linkRepository.link(invoiceId, it) }
        check(linked == donations.size) { "Linked $linked donations out of ${donations.size}" }
        return MonthlyInvoiceWriteResult(
            MonthlyInvoiceOutcome.CREATED,
            lateLines = references.size,
            unreferencedLateLines = references.values.count { it == null },
        )
    }
}
