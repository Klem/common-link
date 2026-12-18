package org.commonlink.service

/**
 * What a failed debit means for its invoice (billing sprint F6, C3), from Julian's table « Quel traitement pour quel
 * motif de rejet » of 10/12/2026.
 */
enum class BillingDebitFailure {
    /** The bank refused the debit (`rejected`, `returned`), any reason but the ones below: presented again. */
    REFUSED,

    /** The debit was refunded to the association (`refunded`, MD06…): presented again while a mandate is in force. */
    REFUNDED,

    /** Rejected because the mandate is absent, revoked or blocked (MD01, AC06): never presented again. */
    REVOCATION,

    /** Refunded as unauthorized (MD01 on a refund, up to 13 months): never presented again, handled by hand. */
    UNAUTHORIZED_REFUND,

    /**
     * Rejected for a reason on CommonLink's side (Qonto configuration, eligibility, limit): not a refusal; presented
     * again without counting (notice `RETRY`, Julian, 15/12/2026), alerted.
     */
    OUR_SIDE,

    /**
     * Declined or canceled by Qonto, not by the bank (`declined`, `canceled` not asked by CommonLink): presented again
     * without counting (notice `RETRY`, Julian, 15/12/2026), alerted.
     */
    QONTO_DECLINED,
}

/**
 * Classifies a failed collection read at Qonto (billing sprint F6, C3). Julian's table is keyed on the ISO 20022 code
 * Qonto gives in `status_reason_code`; Qonto's `status_reason_group` is the fallback when no code is given. The meaning of
 * the real reasons is to be confirmed at the first real rejection (none observed in sandbox).
 *
 * - `rejected` / `returned`: MD01 or AC06 → [BillingDebitFailure.REVOCATION]; a group on CommonLink's side →
 *   [BillingDebitFailure.OUR_SIDE]; no code and group `no_mandate` → revocation; anything else (AM04, MS02, MS03, AC01,
 *   AC04, AG01, none) → [BillingDebitFailure.REFUSED].
 * - `refunded`: MD01 (or no code and group `no_mandate`) → [BillingDebitFailure.UNAUTHORIZED_REFUND]; else
 *   [BillingDebitFailure.REFUNDED].
 * - `declined`, `canceled` → [BillingDebitFailure.QONTO_DECLINED] (a cancellation asked by CommonLink never reaches here:
 *   its debit is `CANCELED` and no longer followed).
 */
object BillingDebitFailureClassifier {

    /** ISO codes of a mandate absent, revoked or blocked (Julian's table). */
    private val REVOCATION_CODES = setOf("MD01", "AC06")

    /** ISO codes of an account that can no longer be debited: e-mail 3 asks for another account (Julian's table). */
    private val ACCOUNT_UNUSABLE_CODES = setOf("AC01", "AC04", "AG01")

    /** Qonto groups of the same accounts, read when no code is given. */
    private val ACCOUNT_UNUSABLE_GROUPS = setOf("account_closed", "wrong_bank_details")

    /** Qonto groups of a failure on CommonLink's side (decision 8). */
    private val OUR_SIDE_GROUPS = setOf("configuration_error", "eligibility_lost", "dd_not_enabled_on_account", "amount_limit_reached")

    /** Qonto group of a missing mandate, read when no code is given. */
    private const val NO_MANDATE_GROUP = "no_mandate"

    /**
     * The meaning of a collection that ended with Qonto [status], ISO [code] and Qonto [group].
     *
     * @throws IllegalArgumentException when [status] is not a failure (`pending`, `on_hold`, `completed`, unknown).
     */
    fun classify(status: String, code: String?, group: String?): BillingDebitFailure {
        val iso = code?.trim()?.uppercase()?.ifEmpty { null }
        return when (status) {
            "rejected", "returned" -> when {
                iso in REVOCATION_CODES -> BillingDebitFailure.REVOCATION
                group in OUR_SIDE_GROUPS -> BillingDebitFailure.OUR_SIDE
                iso == null && group == NO_MANDATE_GROUP -> BillingDebitFailure.REVOCATION
                else -> BillingDebitFailure.REFUSED
            }
            "refunded" ->
                if (iso == "MD01" || (iso == null && group == NO_MANDATE_GROUP)) BillingDebitFailure.UNAUTHORIZED_REFUND
                else BillingDebitFailure.REFUNDED
            "declined", "canceled" -> BillingDebitFailure.QONTO_DECLINED
            else -> throw IllegalArgumentException("not a failed collection: $status")
        }
    }

    /**
     * Whether the bank says the account can no longer be debited (AC01, AC04, AG01, or their Qonto groups without a
     * code): e-mail 3 then asks the association for another account.
     */
    fun asksForAnotherAccount(code: String?, group: String?): Boolean {
        val iso = code?.trim()?.uppercase()?.ifEmpty { null }
        return iso in ACCOUNT_UNUSABLE_CODES || (iso == null && group in ACCOUNT_UNUSABLE_GROUPS)
    }
}
