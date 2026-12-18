package org.commonlink.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * [BillingDebitFailureClassifier] (billing sprint F6, C3): every row of Julian's table of 10/12/2026, keyed on the ISO
 * code, the Qonto group as fallback, and the request for another account of e-mail 3.
 */
class BillingDebitFailureClassifierTest {

    private fun classify(status: String, code: String? = null, group: String? = null) =
        BillingDebitFailureClassifier.classify(status, code, group)

    @Test
    fun `rejected or returned - revocation codes, our side groups, anything else refused`() {
        assertEquals(BillingDebitFailure.REVOCATION, classify("rejected", "MD01", "no_mandate"))
        assertEquals(BillingDebitFailure.REVOCATION, classify("rejected", "AC06"))
        assertEquals(BillingDebitFailure.REVOCATION, classify("returned", " md01 "))
        assertEquals(BillingDebitFailure.REVOCATION, classify("rejected", null, "no_mandate"))
        for (group in listOf("configuration_error", "eligibility_lost", "dd_not_enabled_on_account", "amount_limit_reached")) {
            assertEquals(BillingDebitFailure.OUR_SIDE, classify("rejected", null, group), group)
        }
        for (code in listOf("AM04", "MS02", "MS03", "AC01", "AC04", "AG01", "XX99")) {
            assertEquals(BillingDebitFailure.REFUSED, classify("rejected", code), code)
        }
        assertEquals(BillingDebitFailure.REFUSED, classify("rejected"))
        assertEquals(BillingDebitFailure.REFUSED, classify("returned", null, "insufficient_funds"))
        // A code given wins over the group: MS02 with group no_mandate is a refusal, not a revocation.
        assertEquals(BillingDebitFailure.REFUSED, classify("rejected", "MS02", "no_mandate"))
    }

    @Test
    fun `refunded - MD01 unauthorized, anything else a refund`() {
        assertEquals(BillingDebitFailure.UNAUTHORIZED_REFUND, classify("refunded", "MD01"))
        assertEquals(BillingDebitFailure.UNAUTHORIZED_REFUND, classify("refunded", null, "no_mandate"))
        assertEquals(BillingDebitFailure.REFUNDED, classify("refunded", "MD06", "refund"))
        assertEquals(BillingDebitFailure.REFUNDED, classify("refunded"))
    }

    @Test
    fun `declined or canceled by Qonto - by hand, a success status is refused`() {
        assertEquals(BillingDebitFailure.QONTO_DECLINED, classify("declined", null, "eligibility_lost"))
        assertEquals(BillingDebitFailure.QONTO_DECLINED, classify("canceled", null, "undisclosed"))
        assertThrows<IllegalArgumentException> { classify("completed") }
    }

    @Test
    fun `another account asked for AC01, AC04, AG01 or their groups without a code`() {
        for (code in listOf("AC01", "AC04", "AG01")) assertTrue(BillingDebitFailureClassifier.asksForAnotherAccount(code, null), code)
        assertTrue(BillingDebitFailureClassifier.asksForAnotherAccount(null, "account_closed"))
        assertTrue(BillingDebitFailureClassifier.asksForAnotherAccount(null, "wrong_bank_details"))
        assertFalse(BillingDebitFailureClassifier.asksForAnotherAccount("AM04", "account_closed"))
        assertFalse(BillingDebitFailureClassifier.asksForAnotherAccount(null, "insufficient_funds"))
    }
}
