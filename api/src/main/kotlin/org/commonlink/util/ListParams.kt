package org.commonlink.util

import org.springframework.data.domain.Sort
import java.util.Locale

/**
 * A sortable column of a list endpoint. Implemented by the sort enums that are part of an API contract
 * ([org.commonlink.dto.DonorDonationSort], [org.commonlink.dto.HelloAssoLinkAttemptSort],
 * [org.commonlink.dto.CampaignDonorSort], [org.commonlink.service.accounting.AccountingSortKey]) so that
 * [SortParams.key] parses all of them the same way.
 *
 * @property param Value of the `sort` query parameter naming the column (lower case on the wire).
 */
interface SortKey {
    val param: String
}

/**
 * The one parser of the sort query parameters of every sorted list endpoint (post-sprint EXP, D1). Convention of the
 * whole API: `sort` names the column ([SortKey.param]), `direction` is `asc` or `desc`; both case-insensitive, surrounding
 * blanks ignored. Anything else is refused with [IllegalArgumentException], which
 * [org.commonlink.exception.GlobalExceptionHandler] answers with 400 (and logs with CR/LF neutralised, the message
 * echoing the raw value).
 */
object SortParams {

    /**
     * The column of [E] whose [SortKey.param] equals [value], case-insensitively.
     *
     * @param value Raw `sort` query parameter.
     * @throws IllegalArgumentException (400) when no column of [E] has this name.
     */
    inline fun <reified E> key(value: String): E where E : Enum<E>, E : SortKey =
        enumValues<E>().firstOrNull { it.param.equals(value.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("Invalid sort: $value")

    /**
     * The direction named by [value]: `asc` or `desc`, case-insensitively.
     *
     * @param value Raw `direction` query parameter.
     * @throws IllegalArgumentException (400) for any other value.
     */
    fun direction(value: String): Sort.Direction = when (value.trim().lowercase(Locale.ROOT)) {
        "asc" -> Sort.Direction.ASC
        "desc" -> Sort.Direction.DESC
        else -> throw IllegalArgumentException("Invalid direction: $value")
    }
}

/**
 * The one validator of the paging query parameters of the sorted list endpoints (post-sprint EXP, D1). Like the sort
 * parameters, an out-of-range value is a malformed request: [IllegalArgumentException], answered with 400 by
 * [org.commonlink.exception.GlobalExceptionHandler]. The front never sends one; only a forged request can.
 */
object PageParams {

    /**
     * Checks a `page` / `size` pair: page ≥ 0, size in 1..[maxSize], and `page * size` within an `Int` (the query
     * offset is an `Int`: refused here rather than overflowing, or failing with a 500, in the repository).
     *
     * @throws IllegalArgumentException (400) when a bound is not met.
     */
    fun requirePage(page: Int, size: Int, maxSize: Int) {
        require(page >= 0) { "page must be zero or greater" }
        require(size in 1..maxSize) { "size must be between 1 and $maxSize" }
        require(page.toLong() * size <= Int.MAX_VALUE) { "page is out of range" }
    }

    /**
     * Checks an `offset` / `limit` pair (endpoints sliced by offset rather than by page): offset ≥ 0, limit in
     * 1..[maxLimit].
     *
     * @throws IllegalArgumentException (400) when a bound is not met.
     */
    fun requireSlice(offset: Int, limit: Int, maxLimit: Int) {
        require(offset >= 0) { "offset must be zero or greater" }
        require(limit in 1..maxLimit) { "limit must be between 1 and $maxLimit" }
    }
}
