package org.commonlink.config

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [BillingProperties.Transfer]: CommonLink's bank details of the Billing screen (billing sprint F8), checked at startup. */
class BillingPropertiesTest {

    @Test
    fun `an IBAN without spaces and a BIC of 8 or 11 characters are accepted`() {
        assertTrue(BillingProperties.Transfer("FR7616958000010000000000140", "QNTOFRP1XXX").configured)
        assertTrue(BillingProperties.Transfer("FR7616958000010000000000140", "QNTOFRP1").configured)
    }

    @Test
    fun `blank details are allowed but not configured`() {
        assertFalse(BillingProperties.Transfer().configured)
        assertFalse(BillingProperties.Transfer("FR7616958000010000000000140", "").configured)
    }

    @Test
    fun `a malformed IBAN or BIC refuses to start`() {
        assertThrows(IllegalArgumentException::class.java) { BillingProperties.Transfer("FR76 1695 8000 0100 0000 0000 140", "QNTOFRP1XXX") }
        assertThrows(IllegalArgumentException::class.java) { BillingProperties.Transfer("fr7616958000010000000000140", "QNTOFRP1XXX") }
        assertThrows(IllegalArgumentException::class.java) { BillingProperties.Transfer("FR7616958000010000000000140", "QNTO") }
    }
}
