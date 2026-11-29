package org.commonlink.repository

import jakarta.persistence.EntityManager
import org.commonlink.dto.HelloAssoLinkAttemptRow
import org.commonlink.entity.HelloAssoLinkAttemptOutcome
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.data.support.PageableExecutionUtils
import java.time.Instant

/**
 * Sortable columns of the curator attempts table (`sort` query parameter of `GET /api/admin/helloasso/link-attempts`).
 * The enum is the whitelist: only these columns reach the `ORDER BY`.
 *
 * @property param Value of the `sort` query parameter (lowercase, like the other sortable endpoints).
 */
enum class HelloAssoLinkAttemptSort(val param: String) {
    DATE("date"),
    ASSOCIATION("association"),
    OUTCOME("outcome"),
    ORGANIZATION("organization"),
    ORGANIZATION_RNA("organization_rna"),
    ASSOCIATION_RNA("association_rna");

    companion object {
        /** Parses the `sort` query parameter, case-insensitively; anything else → [IllegalArgumentException] (HTTP 400). */
        fun fromParam(value: String): HelloAssoLinkAttemptSort =
            entries.firstOrNull { it.param.equals(value.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("Invalid sort: $value")
    }
}

/**
 * Sorted, paged read of the HelloAsso key-check journal, mixed into [HelloAssoLinkAttemptRepository] as a Spring Data
 * fragment (implemented by [HelloAssoLinkAttemptRowQueryImpl]).
 */
interface HelloAssoLinkAttemptRowQuery {

    /**
     * Attempts in `[from, to)` with the association's name, sorted on the whole filtered set **before** the page is
     * cut, then [pageable]'s page; [outcome] null = every outcome.
     *
     * Ordering per [sort], ties broken by the attempt id (stable pages):
     * - [HelloAssoLinkAttemptSort.DATE]: attempt instant.
     * - [HelloAssoLinkAttemptSort.OUTCOME]: declaration order of [HelloAssoLinkAttemptOutcome] (the order of the
     *   curator statistics), not the stored code's alphabetical order nor the translated label.
     * - Text columns (association name, HelloAsso organization name, both RNAs): case-insensitive, a missing value
     *   sorts as an empty string — first ascending, last descending, as the former client-side sort did. Accents
     *   follow the database collation.
     *
     * @param pageable page and size only; its own sort, if any, is ignored.
     */
    fun findRows(
        from: Instant,
        to: Instant,
        outcome: HelloAssoLinkAttemptOutcome?,
        sort: HelloAssoLinkAttemptSort,
        direction: Sort.Direction,
        pageable: Pageable,
    ): Page<HelloAssoLinkAttemptRow>
}

/** Implementation of [HelloAssoLinkAttemptRowQuery]: JPQL whose `ORDER BY` comes from a fixed whitelist. */
class HelloAssoLinkAttemptRowQueryImpl(private val entityManager: EntityManager) : HelloAssoLinkAttemptRowQuery {

    private companion object {
        /** Outcome rank in declaration order, generated from the enum so a new outcome is never left unsorted. */
        val OUTCOME_RANK: String = HelloAssoLinkAttemptOutcome.entries.joinToString(
            separator = " ",
            prefix = "CASE t.outcome ",
            postfix = " END",
        ) { "WHEN ${HelloAssoLinkAttemptOutcome::class.java.name}.${it.name} THEN ${it.ordinal}" }

        fun text(path: String) = "LOWER(COALESCE($path, ''))"
    }

    /** See [HelloAssoLinkAttemptRowQuery.findRows]. */
    override fun findRows(
        from: Instant,
        to: Instant,
        outcome: HelloAssoLinkAttemptOutcome?,
        sort: HelloAssoLinkAttemptSort,
        direction: Sort.Direction,
        pageable: Pageable,
    ): Page<HelloAssoLinkAttemptRow> {
        val where = "WHERE t.attemptedAt >= :from AND t.attemptedAt < :to" +
            (if (outcome != null) " AND t.outcome = :outcome" else "")
        val order = "${orderExpression(sort)} ${if (direction.isAscending) "ASC" else "DESC"}, t.id ASC"

        val rows = entityManager.createQuery(
            "SELECT new org.commonlink.dto.HelloAssoLinkAttemptRow(" +
                "t.id, t.attemptedAt, t.associationId, a.name, t.outcome, t.clientIdMasked, t.organizationsCount, " +
                "t.organizationSlug, t.organizationName, t.organizationType, t.organizationRna, t.associationRna) " +
                "FROM HelloAssoLinkAttempt t JOIN AssociationProfile a ON a.id = t.associationId " +
                "$where ORDER BY $order",
            HelloAssoLinkAttemptRow::class.java,
        )
        rows.setParameter("from", from).setParameter("to", to)
        if (outcome != null) rows.setParameter("outcome", outcome)
        rows.firstResult = pageable.offset.toInt()
        rows.maxResults = pageable.pageSize

        return PageableExecutionUtils.getPage(rows.resultList, pageable) {
            val count = entityManager.createQuery("SELECT COUNT(t) FROM HelloAssoLinkAttempt t $where", Long::class.javaObjectType)
            count.setParameter("from", from).setParameter("to", to)
            if (outcome != null) count.setParameter("outcome", outcome)
            count.singleResult
        }
    }

    private fun orderExpression(sort: HelloAssoLinkAttemptSort): String = when (sort) {
        HelloAssoLinkAttemptSort.DATE -> "t.attemptedAt"
        HelloAssoLinkAttemptSort.ASSOCIATION -> text("a.name")
        HelloAssoLinkAttemptSort.OUTCOME -> OUTCOME_RANK
        HelloAssoLinkAttemptSort.ORGANIZATION -> text("t.organizationName")
        HelloAssoLinkAttemptSort.ORGANIZATION_RNA -> text("t.organizationRna")
        HelloAssoLinkAttemptSort.ASSOCIATION_RNA -> text("t.associationRna")
    }
}
