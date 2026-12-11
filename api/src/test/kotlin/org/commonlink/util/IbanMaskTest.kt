package org.commonlink.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** [IbanMask]: first and last 4 real characters (decision 22, 04/12), never a hard-coded country prefix. */
class IbanMaskTest {

    @Test
    fun `the sandbox IBAN keeps FR92 and its last 4 characters, a letter included`() {
        assertEquals("FR92 •••• •••• •••• •••• 6L29", IbanMask.mask("FR9230003000402432986236L29"))
    }

    @Test
    fun `spaces ignored, letters upper-cased`() {
        assertEquals("DE89 •••• •••• •••• •••• 3000", IbanMask.mask("de89 3704 0044 0532 0130 00"))
    }

    @Test
    fun `too short shows nothing, null or blank gives null`() {
        assertEquals("••••", IbanMask.mask("FR7612"))
        assertNull(IbanMask.mask(null))
        assertNull(IbanMask.mask("  "))
    }
}
