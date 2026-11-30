package org.commonlink.dto

import org.commonlink.entity.HelloAssoLinkAttemptOutcome
import java.time.Instant
import java.util.UUID

/** Number of HelloAsso key checks that ended with [outcome]. */
data class HelloAssoLinkAttemptOutcomeCount(val outcome: HelloAssoLinkAttemptOutcome, val count: Long)

/**
 * Statistics of the HelloAsso key checks over `[from, to)` (curator screen).
 *
 * @property total every attempt of the period.
 * @property associations distinct associations that made at least one attempt.
 * @property byOutcome attempts per outcome; outcomes with no attempt are listed with 0, in enum order.
 */
data class HelloAssoLinkAttemptStatsResponse(
    val from: Instant,
    val to: Instant,
    val total: Long,
    val associations: Long,
    val byOutcome: List<HelloAssoLinkAttemptOutcomeCount>,
)

/**
 * One HelloAsso key check, as shown to curators. No secret: the client id is masked.
 *
 * @property organizationRna HelloAsso `rnaNumber` (null when blank); [associationRna] CommonLink's RNA at that moment.
 */
data class HelloAssoLinkAttemptRow(
    val id: UUID,
    val attemptedAt: Instant,
    val associationId: UUID,
    val associationName: String,
    val outcome: HelloAssoLinkAttemptOutcome,
    val clientIdMasked: String?,
    val organizationsCount: Int?,
    val organizationSlug: String?,
    val organizationName: String?,
    val organizationType: String?,
    val organizationRna: String?,
    val associationRna: String?,
)

/** A page of [HelloAssoLinkAttemptRow], newest first. */
data class HelloAssoLinkAttemptPageResponse(
    val content: List<HelloAssoLinkAttemptRow>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
)

/**
 * Sortable columns of the curator attempts table (`sort` query parameter of `GET /api/admin/helloasso/link-attempts`).
 * The enum is the whitelist: only these columns reach the `ORDER BY`.
 *
 * API contract (parsed by the controller); the repository fragment maps each entry to its `ORDER BY` expression.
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
