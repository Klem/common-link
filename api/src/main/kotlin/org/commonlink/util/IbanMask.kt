package org.commonlink.util

/**
 * Masks an IBAN for display (SEPA mandate sprint, decision 22 as specified on 04/12): its first 4 and last 4 real
 * characters, the rest replaced by four fixed groups of bullets, e.g. `FR92 •••• •••• •••• •••• 6L29`. Never a
 * hard-coded country prefix: an IBAN may end with a letter. The full IBAN never leaves the database.
 */
object IbanMask {

    private const val MIN_LENGTH = 8
    private const val HIDDEN = "•••• •••• •••• ••••"

    /**
     * [iban] masked; spaces ignored, letters upper-cased. Shorter than 8 characters (not an IBAN): `••••` only, nothing
     * shown. Null or blank: null.
     */
    fun mask(iban: String?): String? {
        val compact = iban?.filterNot { it.isWhitespace() }?.uppercase()
        if (compact.isNullOrEmpty()) return null
        if (compact.length < MIN_LENGTH) return "••••"
        return "${compact.take(4)} $HIDDEN ${compact.takeLast(4)}"
    }
}
