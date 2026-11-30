package org.commonlink.repository

import jakarta.persistence.EntityManager
import org.commonlink.dto.DonorDonationSort
import org.commonlink.entity.Donation
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.data.support.PageableExecutionUtils
import java.time.Instant
import java.util.UUID

/**
 * Sorted, paged read of a donor's confirmed donations, mixed into [DonationRepository] as a Spring Data fragment
 * (implemented by [DonorDonationHistoryQueryImpl]).
 */
interface DonorDonationHistoryQuery {

    /**
     * Confirmed donations of [donorId], sorted on the whole filtered set **before** the page is cut, then
     * [pageable]'s page. The campaign and its association are JOIN FETCHed (to-one only, so the database pages the
     * rows) because every row of the history renders both; the total comes from a separate count query.
     *
     * [associationId] and [confirmedIn] are optional: a null value disables that filter. [confirmedIn] is a half-open
     * instant range (`start` inclusive, `endExclusive` exclusive) computed by the caller — the donor's calendar year in
     * Europe/Paris, never `extract(year)`, which the database evaluates in its session zone. Ordering per [sort], ties
     * broken by the donation id (stable pages):
     * - [DonorDonationSort.DATE]: confirmation instant.
     * - [DonorDonationSort.PROJECT] / [DonorDonationSort.ASSOCIATION]: campaign / association name, case-insensitive
     *   (accents follow the database collation).
     * - [DonorDonationSort.AMOUNT]: donated amount.
     *
     * @param pageable page and size only; its own sort, if any, is ignored. Its offset must fit in an `Int` (the
     *   caller bounds `page * size`).
     * @throws ArithmeticException if [pageable]'s offset exceeds [Int.MAX_VALUE] — never silently truncated.
     */
    fun findByDonorIdFiltered(
        donorId: UUID,
        associationId: UUID?,
        confirmedIn: OpenEndRange<Instant>?,
        sort: DonorDonationSort,
        direction: Sort.Direction,
        pageable: Pageable,
    ): Page<Donation>
}

/** Implementation of [DonorDonationHistoryQuery]: JPQL whose `ORDER BY` comes from a fixed whitelist. */
class DonorDonationHistoryQueryImpl(private val entityManager: EntityManager) : DonorDonationHistoryQuery {

    /** See [DonorDonationHistoryQuery.findByDonorIdFiltered]. */
    override fun findByDonorIdFiltered(
        donorId: UUID,
        associationId: UUID?,
        confirmedIn: OpenEndRange<Instant>?,
        sort: DonorDonationSort,
        direction: Sort.Direction,
        pageable: Pageable,
    ): Page<Donation> {
        val where = "WHERE d.donor.id = :donorId AND d.confirmedAt IS NOT NULL" +
            (if (associationId != null) " AND a.id = :associationId" else "") +
            (if (confirmedIn != null) " AND d.confirmedAt >= :confirmedFrom AND d.confirmedAt < :confirmedTo" else "")
        val order = "${orderExpression(sort)} ${if (direction.isAscending) "ASC" else "DESC"}, d.id ASC"

        val rows = entityManager.createQuery(
            "SELECT d FROM Donation d JOIN FETCH d.campaign c JOIN FETCH c.association a $where ORDER BY $order",
            Donation::class.java,
        )
        rows.setParameter("donorId", donorId)
        if (associationId != null) rows.setParameter("associationId", associationId)
        if (confirmedIn != null) rows.setParameter("confirmedFrom", confirmedIn.start).setParameter("confirmedTo", confirmedIn.endExclusive)
        rows.firstResult = Math.toIntExact(pageable.offset)
        rows.maxResults = pageable.pageSize

        return PageableExecutionUtils.getPage(rows.resultList, pageable) {
            val count = entityManager.createQuery(
                "SELECT COUNT(d) FROM Donation d JOIN d.campaign c JOIN c.association a $where",
                Long::class.javaObjectType,
            )
            count.setParameter("donorId", donorId)
            if (associationId != null) count.setParameter("associationId", associationId)
            if (confirmedIn != null) count.setParameter("confirmedFrom", confirmedIn.start).setParameter("confirmedTo", confirmedIn.endExclusive)
            count.singleResult
        }
    }

    private fun orderExpression(sort: DonorDonationSort): String = when (sort) {
        DonorDonationSort.DATE -> "d.confirmedAt"
        DonorDonationSort.PROJECT -> "LOWER(c.name)"
        DonorDonationSort.ASSOCIATION -> "LOWER(a.name)"
        DonorDonationSort.AMOUNT -> "d.amount"
    }
}
