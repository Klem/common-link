package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * Machine-readable reasons a SIREN typed on the association profile is refused (billing sprint F2), returned as the
 * `code` property of a 422 Problem Detail. Codes are a contract with the front: never rename one. A SIREN already
 * carried by another profile is a 409 [SirenAlreadyRegisteredException] instead.
 */
enum class AssociationSirenErrorCode {
    /**
     * The SIREN added by an association identified by its RNA belongs, according to the Recherche d'entreprises
     * registry, to another RNA. Best effort: a registry with no answer accepts the SIREN.
     */
    SIREN_RNA_MISMATCH,
}

/**
 * A SIREN typed on the association profile breaks one of the [AssociationSirenErrorCode] rules (HTTP 422 with the
 * [code] property). Its message never echoes the SIREN.
 */
class AssociationSirenException(val code: AssociationSirenErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.UNPROCESSABLE_CONTENT)
