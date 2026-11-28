package org.commonlink.service

/**
 * Attaches an accounting operation to the budget section it is reported under.
 *
 * An operation's account is the part of its `typeCode` before `-` (`"606-mat"` → `"606"`, `"7541"` →
 * `"7541"`). A budget section code is the account prefix the association typed when it built its
 * budget (« Code (ex: 63) »), so the section of an operation is the section whose code the account
 * **starts with**; when several match (`"62"` and `"625"`), the longest wins. Preset types carry a
 * detailed 3-digit account since the accounting-export sprint, which is why an exact match on the
 * 2-digit prefix no longer holds.
 *
 * Single source of the rule for [ReportingService] (budget variance) and [DonorCampaignReportService]
 * (payouts listed under a section), so the two never disagree.
 */
object BudgetSectionMatcher {

    /** Account of [typeCode]: everything before the first `-`, or the whole code when it has none. */
    fun accountOf(typeCode: String): String = typeCode.trim().substringBefore('-')

    /**
     * Code of the section [typeCode] belongs to among [sectionCodes], or null when none matches.
     *
     * Blank section codes never match (they would otherwise swallow every operation).
     */
    fun sectionFor(typeCode: String, sectionCodes: Collection<String>): String? {
        val account = accountOf(typeCode)
        return sectionCodes
            .filter { it.isNotBlank() && account.startsWith(it.trim()) }
            .maxByOrNull { it.trim().length }
    }
}
