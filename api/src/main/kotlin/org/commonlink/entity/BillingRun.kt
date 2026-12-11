package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalDate

/**
 * One pass of the 1st for one billed month (table `billing_runs`, V114, billing sprint F3). Inserted when the pass of
 * that month starts (native `ON CONFLICT DO NOTHING`, so several instances never fail on the key), completed once every
 * association of the month was invoiced. From then on the month is closed: a donation of that month found later goes to
 * the association's next invoice, whatever the restarts.
 */
@Entity
@Table(name = "billing_runs")
class BillingRun(

    /**
     * First day of the billed month (Europe/Paris). A `LocalDate`, not a `YearMonth`: an attribute converter on an
     * identifier is outside the JPA specification.
     */
    @Id
    @Column(name = "period_month", nullable = false, updatable = false)
    val periodMonth: LocalDate,

    @Column(name = "started_at", nullable = false, updatable = false)
    val startedAt: Instant,

    /** Set once no association failed; null while the month is still to be (re)tried. */
    @Column(name = "completed_at")
    var completedAt: Instant? = null,
)
