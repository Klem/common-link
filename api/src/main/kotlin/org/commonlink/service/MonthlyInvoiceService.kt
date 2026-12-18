package org.commonlink.service

import org.commonlink.config.BillingProperties
import org.commonlink.repository.BillableDonationDetailRow
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.BillingRunRepository
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * What the current month would be billed if it ended now (block « Ce mois-ci », billing sprint F3, objective 4): the
 * totals of the invoice the next pass would write, lines included (F3 bis). Calculated on read, never stored, by the
 * same [BillingPeriod.bySourceMonth] and [BillingCalculator.computeInvoice] as the pass of the 1st.
 *
 * @property base          Sum of the donations the next pass would take.
 * @property net           Amount excluding VAT, sum of the lines'.
 * @property vat           VAT, sum of the lines'.
 * @property total         Amount including VAT.
 * @property donationCount Number of donations taken.
 */
data class BillingEstimate(
    val base: BigDecimal,
    val net: BigDecimal,
    val vat: BigDecimal,
    val total: BigDecimal,
    val donationCount: Int,
)

/**
 * [estimate] with the donations it counts, as read once ([MonthlyInvoiceService.estimateWithDonations]): the totals and
 * the list of the « Ce mois-ci » block of the Billing screen (billing sprint F8) can never disagree.
 *
 * @property estimate  The totals.
 * @property donations The donations taken, oldest first, with their campaign name.
 */
data class BillingEstimateDetails(
    val estimate: BillingEstimate,
    val donations: List<BillableDonationDetailRow>,
)

/**
 * Outcome of one pass of the 1st over [month].
 *
 * @property month               Billed month.
 * @property created             Invoices written by this pass.
 * @property skipped             Associations already invoiced for [month] or with nothing left to bill.
 * @property failed              Associations whose invoice failed (the month stays open, retried at the next sweep).
 * @property belowFloorDonations Collected, unbilled donations older than the floor (alerted, never billed automatically).
 * @property lateLines           Late lines written on the invoices created by this pass (F3 bis).
 * @property unreferencedLateLines Among [lateLines], those whose month had no invoice to cite.
 */
data class MonthlyInvoiceRunReport(
    val month: YearMonth,
    val created: Int,
    val skipped: Int,
    val failed: Int,
    val belowFloorDonations: Long,
    val lateLines: Int,
    val unreferencedLateLines: Int,
)

/**
 * CommonLink's monthly invoices (billing sprint F3, decisions 5 to 7): the pass of the 1st and the current-month
 * estimate. Calls no external service: F4 issues the invoices at Qonto.
 *
 * The pass of month M ([run]) bills the month before the Paris month of `now − grace` ([BillingPeriod.monthToBill]):
 * - nothing when the row of M in `billing_runs` is completed (one primary-key read per interval);
 * - otherwise the row is inserted (`ON CONFLICT DO NOTHING`), then each association with eligible donations and no
 *   invoice for M is invoiced in a transaction of its own ([MonthlyInvoiceWriter]); a failure is logged, alerted, and
 *   leaves M open for the next pass while the other associations go on;
 * - unbilled donations older than the floor (start of M − 1) are reported, never billed (decision Q2);
 * - M is closed once no association failed: a donation of M found later goes to the association's next invoice, on a
 *   late line of its own (F3 bis).
 *
 * Replaying the pass creates nothing (unique `(association, month)` and key on the donation); two instances may run it
 * at once, the database decides. A start on the 2nd catches up the 1st; after an outage of more than a month, M − 1 is
 * never redone and its unbilled donations go to the invoice of M through the floor.
 */
@Service
class MonthlyInvoiceService(
    private val invoiceRepository: BillingInvoiceRepository,
    private val runRepository: BillingRunRepository,
    private val writer: MonthlyInvoiceWriter,
    private val alerts: TechnicalAlertService,
    private val properties: BillingProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the billed month and of the instants written; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Association ids listed at most in the below-floor alert. */
        private const val MAX_ALERT_ASSOCIATIONS = 20
    }

    /**
     * One pass of the 1st: bills the month [BillingPeriod.monthToBill] gives now, unless it is already closed.
     *
     * @return the pass outcome, or null when the month was already closed.
     */
    fun run(): MonthlyInvoiceRunReport? {
        val month = BillingPeriod.monthToBill(clock.instant(), properties.invoiceSweep.grace)
        return runMonth(month)
    }

    /**
     * Pass over [month] (see the class documentation).
     *
     * @return the pass outcome, or null when [month] was already closed.
     */
    internal fun runMonth(month: YearMonth): MonthlyInvoiceRunReport? {
        val key = month.atDay(1)
        if (runRepository.findByIdOrNull(key)?.completedAt != null) return null

        val startedAt = now()
        runRepository.insertIfMissing(key, startedAt)
        val floor = BillingPeriod.floorOf(month)
        val associations = invoiceRepository.findAssociationsToBill(month, floor, BillingPeriod.endOf(month))

        var created = 0
        var skipped = 0
        var failed = 0
        var lateLines = 0
        var unreferencedLateLines = 0
        associations.forEach { associationId ->
            runCatching { writer.writeFor(associationId, month, startedAt) }
                .onSuccess {
                    if (it.outcome == MonthlyInvoiceOutcome.CREATED) created++ else skipped++
                    lateLines += it.lateLines
                    unreferencedLateLines += it.unreferencedLateLines
                }
                .onFailure {
                    failed++
                    log.warn("Monthly invoice of association {} for {} failed: {}", associationId, month, it.javaClass.simpleName)
                    alerts.reportForSubject(
                        TechnicalAlertKind.BILLING_INVOICE_CALCULATION_FAILED,
                        "association $associationId, mois $month",
                        it.javaClass.simpleName,
                    )
                }
        }

        val belowFloor = reportBelowFloor(month, floor)
        if (failed == 0) runRepository.markCompleted(key, now())
        log.info(
            "Monthly invoices for {}: {} created ({} late lines, {} without an invoice to cite), {} skipped, {} failed, " +
                "{} unbilled donations below the floor{}",
            month, created, lateLines, unreferencedLateLines, skipped, failed, belowFloor,
            if (failed == 0) "" else " (month left open)",
        )
        return MonthlyInvoiceRunReport(month, created, skipped, failed, belowFloor, lateLines, unreferencedLateLines)
    }

    /**
     * Whether a coming pass of the 1st will bill a donation of [associationId] at [now]: a donation collected, unbilled,
     * on or after the floor of the first month still open (the current month when the previous one is closed, else the
     * previous one). Older unbilled donations are never billed automatically (decision Q2) and do not count.
     */
    fun hasDonationsToBill(associationId: UUID): Boolean = hasDonationsToBill(associationId, clock.instant())

    /** [hasDonationsToBill] at [now]. */
    internal fun hasDonationsToBill(associationId: UUID, now: Instant): Boolean {
        val current = BillingPeriod.monthOf(now)
        val previousClosed = runRepository.findByIdOrNull(current.minusMonths(1).atDay(1))?.completedAt != null
        val firstOpen = if (previousClosed) current else current.minusMonths(1)
        return invoiceRepository.existsBillableDonationSince(associationId, BillingPeriod.floorOf(firstOpen))
    }

    /**
     * Estimate of the current Paris month for [associationId] at [now]: the donations the next pass would take for it,
     * i.e. collected, unbilled, in the current month, plus those of the previous month when that month is already
     * closed (late donations, plan F3.5); otherwise they still wait for the previous month's invoice. Grouped into
     * lines and totalled exactly as the pass does ([BillingPeriod.bySourceMonth], [BillingCalculator.computeInvoice]):
     * a late donation is rounded on its own line.
     *
     * @return the estimate, or null when no donation would be billed.
     */
    fun estimate(associationId: UUID, now: Instant = clock.instant()): BillingEstimate? =
        estimateWithDonations(associationId, now)?.estimate

    /**
     * [estimate] with the donations it takes and their campaign name (Billing screen, billing sprint F8): one read
     * ([BillingInvoiceRepository.findBillableDonationDetails], the same selection as the pass's
     * [BillingInvoiceRepository.findBillableDonations]) gives both the totals and the list.
     *
     * @return the estimate and its donations, or null when no donation would be billed.
     */
    fun estimateWithDonations(associationId: UUID, now: Instant = clock.instant()): BillingEstimateDetails? {
        val current = BillingPeriod.monthOf(now)
        val previousClosed = runRepository.findByIdOrNull(current.minusMonths(1).atDay(1))?.completedAt != null
        val from = if (previousClosed) BillingPeriod.floorOf(current) else BillingPeriod.startOf(current)
        val donations = invoiceRepository.findBillableDonationDetails(associationId, from, BillingPeriod.endOf(current))
        if (donations.isEmpty()) return null
        val totals = BillingCalculator.computeInvoice(BillingPeriod.bySourceMonth(donations)).totals
        return BillingEstimateDetails(
            BillingEstimate(totals.base, totals.net, totals.vat, totals.total, donations.size),
            donations,
        )
    }

    /**
     * Counts the unbilled donations older than [floor] and raises one alert for [month] when there are any. The read
     * has no lower bound, so it scans the whole collected history; it runs only while [month] is open (once a month,
     * plus each 15-minute retry while an association's invoice keeps failing), which is accepted without a new index.
     */
    private fun reportBelowFloor(month: YearMonth, floor: Instant): Long {
        val rows = invoiceRepository.findUnbilledBelowFloor(floor)
        if (rows.isEmpty()) return 0
        val count = rows.sumOf { it.getDonationCount() }
        val ids = rows.map { it.getAssociationId() }
        val listed = ids.take(MAX_ALERT_ASSOCIATIONS).joinToString(", ") +
            if (ids.size > MAX_ALERT_ASSOCIATIONS) " (+${ids.size - MAX_ALERT_ASSOCIATIONS})" else ""
        log.warn("{} unbilled donations collected before {} ({} associations), not billed", count, floor, ids.size)
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_DONATION_BELOW_FLOOR,
            "facturation du mois $month",
            "$count dons encaissés non facturés antérieurs au ${BillingPeriod.monthOf(floor).atDay(1)} ; associations : $listed",
        )
        return count
    }

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
