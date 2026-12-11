package org.commonlink.dto

/**
 * Format of a French SIREN on the association profile and where services recognise one: exactly 9 digits (billing
 * sprint F2).
 * A compile-time constant so that validation annotations can use it; services build their [Regex] from it.
 */
const val SIREN_REGEX = "^[0-9]{9}$"

/** Validation message of [SIREN_REGEX]; never echoes the value. */
const val SIREN_FORMAT_MESSAGE = "SIREN must be exactly 9 digits"

/** True when [identifier] (trimmed) is a SIREN rather than a RNA. */
fun isSiren(identifier: String?): Boolean = identifier != null && Regex(SIREN_REGEX).matches(identifier.trim())
