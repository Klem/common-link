package org.commonlink.service

import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateErrorCode
import org.commonlink.exception.DirectDebitMandateInvalidException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The signer of a SEPA direct debit mandate as declared in the form, trimmed and checked
 * ([DirectDebitMandateTraceService.normaliseSigner]).
 *
 * @param name Full name of the signer.
 * @param role Role of the signer in the association.
 * @param place Place of signature (decision 19: Qonto's signing page does not ask for it).
 */
class SignerDeclaration(val name: String, val role: String, val place: String) {
    /** Never prints the name (personal data). */
    override fun toString(): String =
        "SignerDeclaration(nameLength=${name.length}, roleLength=${role.length}, placeLength=${place.length})"
}

/**
 * Writes the trace of a SEPA direct debit mandate signature request (S2 of the SEPA mandate sprint), before Qonto is
 * called: who asked, under which signer name and role, at which declared place, with the "Je suis habilité(e)…" box
 * ticked, when and from which IP. The row it writes ([DirectDebitMandateStatus.REQUESTED]) claims the association's single in-flight slot (partial
 * unique index `uq_direct_debit_mandates_in_flight`, V108), so two concurrent requests cannot both reach Qonto.
 *
 * The Qonto call itself, and what it fills in, belong to S3; this service makes no HTTP call.
 */
@Service
class DirectDebitMandateTraceService(
    private val associationProfileRepository: AssociationProfileRepository,
    private val mandateRepository: DirectDebitMandateRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the trace instants; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Maximum length of the trimmed signer name (`signer_name VARCHAR(255)`). */
        const val SIGNER_NAME_MAX_LENGTH = 255

        /** Maximum length of the trimmed signer role (`signer_role VARCHAR(100)`). */
        const val SIGNER_ROLE_MAX_LENGTH = 100

        /** Maximum length of the trimmed place of signature (`signature_place VARCHAR(100)`, V110). */
        const val SIGNATURE_PLACE_MAX_LENGTH = 100

        /** Partial unique index allowing one requested or pending-signature mandate per association (V108). */
        const val IN_FLIGHT_INDEX = "uq_direct_debit_mandates_in_flight"

        /**
         * True when [ex] was raised by [IN_FLIGHT_INDEX], found by constraint name or, failing that, in the message of
         * its cause chain (PostgreSQL names the index in « duplicate key value violates unique constraint »).
         */
        fun violatesInFlightIndex(ex: DataIntegrityViolationException): Boolean =
            generateSequence<Throwable>(ex) { it.cause }.take(10).any { cause ->
                (cause as? org.hibernate.exception.ConstraintViolationException)
                    ?.constraintName?.equals(IN_FLIGHT_INDEX, ignoreCase = true) == true ||
                    cause.message?.contains(IN_FLIGHT_INDEX, ignoreCase = true) == true
            }
    }

    /**
     * Records a signature request of the association of [userId] and claims its in-flight slot.
     *
     * The name, role and place are trimmed, then checked in the order of the form (name, role, place, box); the first
     * failing rule answers 422 with its code. On success the association profile remembers the signer (pre-filled next time) and a
     * [DirectDebitMandateStatus.REQUESTED] mandate is written with the trace and the requesting user's current e-mail.
     *
     * @param userId The association user (`principal.username`).
     * @param signerName Full name of the signer, as typed.
     * @param signerRole Role of the signer in the association, as typed.
     * @param signaturePlace Place of signature, as typed (the front, S6.2, is to prefill it with the head office's city).
     * @param authorised Whether the "Je suis habilité(e)…" box is ticked.
     * @param ip Client IP of the request, as resolved by `ClientIpResolver`.
     * @return The saved mandate, with its id.
     * @throws DirectDebitMandateInvalidException on a signer rule (422, `code` = the rule).
     * @throws UserNotFoundException when [userId] has no association profile (404).
     * @throws DirectDebitMandateConflictException when another request of the association is in flight (409,
     *   `SIGNATURE_ALREADY_IN_PROGRESS`).
     */
    @Transactional
    fun recordSignatureRequest(
        userId: UUID,
        signerName: String?,
        signerRole: String?,
        signaturePlace: String?,
        authorised: Boolean,
        ip: String,
    ): DirectDebitMandate {
        val signer = normaliseSigner(signerName, signerRole, signaturePlace, authorised)
        val name = signer.name
        val role = signer.role

        val profile = associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
        profile.debitMandateSignerName = name
        profile.debitMandateSignerRole = role

        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val mandate = DirectDebitMandate(
            associationId = profile.id!!,
            status = DirectDebitMandateStatus.REQUESTED,
            requestedBy = userId,
            requestedByEmail = profile.user.email,
            signerName = name,
            signerRole = role,
            signaturePlace = signer.place,
            authorised = true,
            requestedAt = now,
            requestedIp = ip,
            createdAt = now,
            updatedAt = now,
        )
        val saved = try {
            mandateRepository.saveAndFlush(mandate)
        } catch (ex: DataIntegrityViolationException) {
            if (!violatesInFlightIndex(ex)) throw ex
            log.info("Direct debit mandate request refused for association {}: one already in flight", profile.id)
            throw DirectDebitMandateConflictException(
                DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS,
                "A direct debit mandate signature is already in progress",
            )
        }
        log.info("Direct debit mandate {} requested for association {}", saved.id, profile.id)
        return saved
    }

    /**
     * The signer's name, role and place of signature trimmed, once the signer rules pass in the order of the form
     * (name, role, place, box); the first failing rule answers 422 with its code. Called before any call to Qonto (S3), and again by
     * [recordSignatureRequest]. Makes no database access.
     *
     * @throws DirectDebitMandateInvalidException on a signer rule (422, `code` = the rule).
     */
    fun normaliseSigner(
        signerName: String?,
        signerRole: String?,
        signaturePlace: String?,
        authorised: Boolean,
    ): SignerDeclaration {
        val name = signerName?.trim().orEmpty()
        val role = signerRole?.trim().orEmpty()
        val place = signaturePlace?.trim().orEmpty()
        validate(name, role, place, authorised)
        return SignerDeclaration(name, role, place)
    }

    /** Applies the signer rules in the order of the form; the first failing one is thrown (422). */
    private fun validate(name: String, role: String, place: String, authorised: Boolean) {
        when {
            name.isEmpty() -> invalid(DirectDebitMandateErrorCode.SIGNER_NAME_REQUIRED, "Signer name is required")
            name.length > SIGNER_NAME_MAX_LENGTH ->
                invalid(DirectDebitMandateErrorCode.SIGNER_NAME_TOO_LONG, "Signer name is too long")
            role.isEmpty() -> invalid(DirectDebitMandateErrorCode.SIGNER_ROLE_REQUIRED, "Signer role is required")
            role.length > SIGNER_ROLE_MAX_LENGTH ->
                invalid(DirectDebitMandateErrorCode.SIGNER_ROLE_TOO_LONG, "Signer role is too long")
            place.isEmpty() ->
                invalid(DirectDebitMandateErrorCode.SIGNATURE_PLACE_REQUIRED, "Place of signature is required")
            place.length > SIGNATURE_PLACE_MAX_LENGTH ->
                invalid(DirectDebitMandateErrorCode.SIGNATURE_PLACE_TOO_LONG, "Place of signature is too long")
            !authorised ->
                invalid(DirectDebitMandateErrorCode.AUTHORISATION_REQUIRED, "The signer must confirm their authority")
        }
    }

    /** Throws the 422 of [code]; the message never echoes the submitted value. */
    private fun invalid(code: DirectDebitMandateErrorCode, message: String): Nothing =
        throw DirectDebitMandateInvalidException(code, message)
}
