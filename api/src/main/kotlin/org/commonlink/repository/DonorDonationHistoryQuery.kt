package org.commonlink.repository

import jakarta.persistence.EntityManager
import org.commonlink.entity.Donation
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.data.support.PageableExecutionUtils
import java.util.UUID

/**
 * Sortable columns of the donor's « Mes dons » history (`sort` query parameter of `GET /api/donor/me/donations`).
 * The enum is the whitelist: only these columns reach the `ORDER BY`. The « % utilisé » column is computed in memory
 * (FIFO allocation per page) and is deliberately not sortable.
 *
 * @property param Value of the `sort` query parameter (lowercase, like the other sortable endpoints).
 */
enum class DonorDonationSort(val param: String) {
    DATE("date"),
    PROJECT("project"),
    ASSOCIATION("association"),
    AMOUNT("amount");

    companion object {
        /** Parses the `sort` query parameter, case-insensitively; anything else → [IllegalArgumentException] (HTTP 400). */
        fun fromParam(value: String): DonorDonationSort =
            entries.firstOrNull { it.param.equals(value.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("Invalid sort: $value")
    }
}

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
     * [associationId] and [year] are optional: a null value disables that filter. Ordering per [sort], ties broken by
     * the donation id (stable pages):
     * - [DonorDonationSort.DATE]: confirmation instant.
     * - [DonorDonationSort.PROJECT] / [DonorDonationSort.ASSOCIATION]: campaign / association name, case-insensitive
     *   (accents follow the database collation).
     * - [DonorDonationSort.AMOUNT]: donated amount.
     *
     * @param pageable page and size only; its own sort, if any, is ignored.
     */
    fun findByDonorIdFiltered(
        donorId: UUID,
        associationId: UUID?,
        year: Int?,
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
        year: Int?,
        sort: DonorDonationSort,
        direction: Sort.Direction,
        pageable: Pageable,
    ): Page<Donation> {
        val where = "WHERE d.donor.id = :donorId AND d.confirmedAt IS NOT NULL" +
            (if (associationId != null) " AND a.id = :associationId" else "") +
            (if (year != null) " AND extract(year from d.confirmedAt) = :year" else "")
        val order = "${orderExpression(sort)} ${if (direction.isAscending) "ASC" else "DESC"}, d.id ASC"

        val rows = entityManager.createQuery(
            "SELECT d FROM Donation d JOIN FETCH d.campaign c JOIN FETCH c.association a $where ORDER BY $order",
            Donation::class.java,
        )
        rows.setParameter("donorId", donorId)
        if (associationId != null) rows.setParameter("associationId", associationId)
        if (year != null) rows.setParameter("year", year)
        rows.firstResult = pageable.offset.toInt()
        rows.maxResults = pageable.pageSize

        return PageableExecutionUtils.getPage(rows.resultList, pageable) {
            val count = entityManager.createQuery(
                "SELECT COUNT(d) FROM Donation d JOIN d.campaign c JOIN c.association a $where",
                Long::class.javaObjectType,
            )
            count.setParameter("donorId", donorId)
            if (associationId != null) count.setParameter("associationId", associationId)
            if (year != null) count.setParameter("year", year)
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
