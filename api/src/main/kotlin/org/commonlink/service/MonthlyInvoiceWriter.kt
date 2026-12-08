package org.commonlink.service

import org.commonlink.repository.BillingInvoiceDonationRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.YearMonth
import java.util.UUID

/** What [MonthlyInvoiceWriter.writeFor] did for one association and one month. */
enum class MonthlyInvoiceOutcome {
    /** The invoice was written with its donation links. */
    CREATED,

    /** The association already had an invoice for the month (another instance made it): nothing written. */
    ALREADY_INVOICED,

    /** No eligible donation left (taken meanwhile): nothing written, no invoice for a month without donations. */
    NOTHING_TO_BILL,
}

/**
 * Writes the monthly invoice of one association (billing sprint F3), in a transaction of its own: a separate bean from
 * [MonthlyInvoiceService] so that the transaction is not lost to self-invocation, and so that one association's failure
 * rolls back that association only.
 */
@Service
class MonthlyInvoiceWriter(
    private val invoiceRepository: BillingInvoiceRepository,
    private val linkRepository: BillingInvoiceDonationRepository,
) {

    companion object {
        /** Donation ids per link insert, well under PostgreSQL's bind parameter limit. */
        const val LINK_CHUNK = 1000
    }

    /**
     * Reads the eligible donations of [associationId] for [month] (`[floor, end)` of [BillingPeriod]), calculates the
     * invoice ([BillingCalculator]) and inserts it with `ON CONFLICT DO NOTHING`; when inserted, links exactly the
     * donations read, so the invoice's base is always the sum of its links (a donation collected meanwhile stays
     * unbilled and goes to the next invoice).
     *
     * @param now Creation instant of the invoice, truncated to the microsecond by the caller.
     * @throws IllegalStateException when fewer links than donations read were inserted (a donation vanished): the
     *   transaction rolls back, the association is retried at the next pass.
     */
    @Transactional
    fun writeFor(associationId: UUID, month: YearMonth, now: Instant): MonthlyInvoiceOutcome {
        val donations = invoiceRepository.findBillableDonations(
            associationId, BillingPeriod.floorOf(month), BillingPeriod.endOf(month),
        )
        if (donations.isEmpty()) return MonthlyInvoiceOutcome.NOTHING_TO_BILL

        val amounts = BillingCalculator.compute(donations.map { it.getAmount() })
        val invoiceId = UUID.randomUUID()
        val inserted = invoiceRepository.insertIfAbsent(
            id = invoiceId,
            associationId = associationId,
            periodMonth = month.atDay(1),
            base = amounts.base,
            feeRate = amounts.feeRate,
            net = amounts.net,
            vatRate = amounts.vatRate,
            vat = amounts.vat,
            total = amounts.total,
            now = now,
        )
        if (inserted == 0) return MonthlyInvoiceOutcome.ALREADY_INVOICED

        val linked = donations.map { it.getId() }.chunked(LINK_CHUNK).sumOf { linkRepository.link(invoiceId, it) }
        check(linked == donations.size) { "Linked $linked donations out of ${donations.size}" }
        return MonthlyInvoiceOutcome.CREATED
    }
}
