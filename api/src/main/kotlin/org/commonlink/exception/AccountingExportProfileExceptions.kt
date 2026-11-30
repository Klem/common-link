package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * Machine-readable reasons a custom export format (accounting-export sprint §0.6, EXP-4) is refused, returned as the
 * `code` property of a 422 Problem Detail. One code per rule of the format editor, so the front (EXP-10) shows the
 * same message it shows for its own live validation (rule 8). Codes are a contract with the front: never rename one.
 *
 * Checked in the declaration order below, the first failing rule wins — the same order as the editor's
 * `profileErrors()` (mock-up l.1143-1150), followed by the rules the editor enforces through its controls.
 */
enum class ExportProfileErrorCode {
    /** The trimmed name is empty (« Donnez un nom à ce format. »). */
    EXPORT_PROFILE_NAME_REQUIRED,

    /** The trimmed name exceeds the maximum name length. */
    EXPORT_PROFILE_NAME_TOO_LONG,

    /** Another format of the association already has this name, case-insensitively (« Un format porte déjà ce nom. »). */
    EXPORT_PROFILE_NAME_TAKEN,

    /** No column (« Gardez au moins une colonne. »). */
    EXPORT_PROFILE_COLUMNS_REQUIRED,

    /** A column header is empty once trimmed (« Chaque colonne a besoin d'un nom. »). */
    EXPORT_PROFILE_HEADER_REQUIRED,

    /** A trimmed column header exceeds the maximum header length. */
    EXPORT_PROFILE_HEADER_TOO_LONG,

    /** Two trimmed headers are equal case-insensitively (« Deux colonnes portent le même nom. »). */
    EXPORT_PROFILE_HEADER_DUPLICATE,

    /** The same field appears in two columns (the editor's « + » menu only offers unused fields). */
    EXPORT_PROFILE_FIELD_DUPLICATE,

    /** A CSV format without separator. */
    EXPORT_PROFILE_SEPARATOR_REQUIRED,

    /** A separator other than `;` or `,` for a CSV format. */
    EXPORT_PROFILE_SEPARATOR_INVALID,

    /** A separator on an XLSX or TSV format (only CSV has one; send null). */
    EXPORT_PROFILE_SEPARATOR_NOT_ALLOWED,
}

/**
 * A custom export format failed one of the editor's rules (HTTP 422 with the [code] property). Its message never
 * echoes the submitted name or headers.
 */
class ExportProfileInvalidException(val code: ExportProfileErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.UNPROCESSABLE_CONTENT)

/**
 * A custom export format was changed elsewhere since the client read it (HTTP 409 with `code:
 * EXPORT_PROFILE_CONFLICT`): the `version` sent with the update is not the stored one, or a concurrent update won
 * the race between the check and the write. The front tells the user the format was modified elsewhere and reloads
 * the list. Its message never echoes user input.
 */
class ExportProfileConflictException(message: String) :
    CodedAppException(CODE, message, HttpStatus.CONFLICT) {

    companion object {
        /** `code` property of the 409 — a contract with the front: never rename it. */
        const val CODE = "EXPORT_PROFILE_CONFLICT"
    }
}
