package org.commonlink.service

import org.commonlink.dto.AssociationProfileDto
import org.commonlink.dto.UpdateAssociationProfileRequest
import org.commonlink.dto.toDto
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.VerificationStatus
import org.commonlink.exception.ConflictException
import org.commonlink.exception.NotFoundException
import java.time.Instant
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * Business logic for managing association profiles.
 *
 * An association profile is created during registration and holds the public-facing
 * identity of a non-profit organisation (name, SIREN identifier, location, description).
 * This service is used by the association dashboard endpoints and curator moderation.
 */
@Service
class AssociationService(
    private val associationProfileRepository: AssociationProfileRepository,
    private val campaignRepository: CampaignRepository,
    private val onboardingGate: OnboardingGateService,
    private val sirenRules: AssociationSirenRules,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /** Returns true if an association profile with the given id exists. */
    fun existsById(id: UUID): Boolean = associationProfileRepository.existsById(id)

    /**
     * Returns the SIREN/RNA identifier for the association profile with the given id.
     *
     * @throws org.commonlink.exception.NotFoundException if the profile does not exist.
     */
    fun getIdentifier(id: UUID): String =
        associationProfileRepository.findById(id)
            .orElseThrow { NotFoundException("Association not found: $id") }
            .identifier

    /**
     * Retrieves the association profile for the given user.
     *
     * @param userId UUID of the authenticated association user.
     * @return [AssociationProfileDto] with the profile data.
     * @throws UserNotFoundException if no profile exists for this user.
     */
    fun getProfile(userId: UUID): AssociationProfileDto =
        associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
            .toDto()

    /**
     * Partially updates the association profile with the non-null fields from the request.
     *
     * Only the fields explicitly provided by the caller are updated; null fields in [req]
     * are ignored, preserving the existing values. The authorised receipt signer is never
     * written here — see [SignatoryService.saveSignatory].
     *
     * @param userId UUID of the authenticated association user.
     * @param req Partial update request; null fields are left unchanged.
     * @return Updated [AssociationProfileDto].
     * @throws UserNotFoundException if no profile exists for this user.
     * @throws NotFoundException if the destination campaign does not belong to this association.
     * @throws ConflictException if the destination campaign is not LIVE, if contact fields change
     *   once the payment provider onboarding has started, if the creation year changes once verified, if the SIREN
     *   changes once verified while one is already set, or if it differs from the identifier of an association
     *   identified by its SIREN (see [AssociationSirenRules]).
     * @throws org.commonlink.exception.SirenAlreadyRegisteredException (409) if another profile carries the new SIREN.
     * @throws org.commonlink.exception.AssociationSirenException `SIREN_RNA_MISMATCH` (422) if the registry ties the new
     *   SIREN to another RNA.
     */
    @Transactional
    fun updateProfile(userId: UUID, req: UpdateAssociationProfileRequest): AssociationProfileDto {
        val profile = associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }

        // The creation year is immutable once the association is VERIFIED (the SIREN too, once set: see AssociationSirenRules).
        // Guard triggers only when a *different* value is submitted — resending the stored value is a no-op.
        if (profile.verificationStatus == VerificationStatus.VERIFIED &&
            req.creationYear != null && req.creationYear != profile.creationYear) {
            throw ConflictException("Creation year cannot be modified once the association is verified")
        }
        // Contact name and email are immutable once the payment provider link has been *started* — the
        // provider may capture them before the link completes (Mollie: when the client-link is created,
        // before the OAuth callback), so waiting for completion would leave a window where CommonLink and
        // the provider disagree.
        // Guard triggers only when a *different* value is submitted — resending the stored value is a no-op,
        // which matters because the infos form autosaves and may PATCH unchanged fields.
        if (onboardingGate.isPaymentLinkStarted(userId) &&
            ((req.contactName != null && req.contactName != profile.contactName) ||
             (req.contactEmail != null && req.contactEmail != profile.contactEmail))) {
            throw ConflictException("Contact name and email cannot be modified once the payment provider onboarding has started")
        }
        // SIREN checked before any other field is written: "" or null keeps it (a SIREN is never erased), added freely
        // while none is set, frozen once set on a verified association, equal to the identifier when that is a SIREN, no
        // duplicate, consistent with the RNA.
        sirenRules.apply(profile, req.siren)

        req.contactName?.let { profile.contactName = it }
        req.city?.let { profile.city = it }
        req.postalCode?.let { profile.postalCode = it }
        req.description?.let { profile.description = it }
        req.creationYear?.let { profile.creationYear = it }
        req.contactEmail?.let { profile.contactEmail = it }
        req.phone?.let { profile.phone = it }
        req.widgetDestinationCampaignId?.let { campaignId ->
            // Chain guard: a destination campaign is a widget setting — the bank account (Mollie)
            // must be completed first. Only enforced when a destination is actually being set,
            // so the general profile edit (infos tab) is unaffected.
            onboardingGate.requireBankReady(userId)
            val campaign = campaignRepository.findByIdAndAssociationId(campaignId, profile.id!!)
                .orElseThrow { NotFoundException("Campaign not found: $campaignId") }
            // Mirror of the settings selector, which only offers LIVE campaigns (rule 8): a replayed
            // request must not point every diffusion at a campaign that refuses donations.
            if (campaign.status != CampaignStatus.LIVE) {
                logger.warn("Rejected non-LIVE destination campaign {} ({}) for association {}", campaignId, campaign.status, profile.id)
                throw ConflictException("Destination campaign must be LIVE")
            }
            profile.widgetDestinationCampaign = campaign
        }
        req.addressLine1?.let { profile.addressLine1 = it }
        req.legalObject?.let { profile.legalObject = it }
        // The authorised receipt signer is deliberately not editable here: it only changes through
        // SignatoryService.saveSignatory, under the journaled signatory attestation.
        return associationProfileRepository.save(profile).toDto()
    }

    /**
     * Generates a new widget token for the association, revoking any existing one.
     *
     * The token is a cryptographically random opaque string prefixed with `clk_`.
     * Rotation is implicit — a new call replaces the previous token, immediately
     * invalidating any existing embeds that reference the old token.
     *
     * @param userId UUID of the authenticated association user.
     * @return The newly generated widget token.
     * @throws UserNotFoundException if no profile exists for this user.
     * @throws org.commonlink.exception.ConflictException if the bank account (Mollie) is not completed.
     */
    @Transactional
    fun generateWidgetToken(userId: UUID): String {
        onboardingGate.requireBankReady(userId)
        val profile = associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val token = "clk_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        profile.widgetToken = token
        associationProfileRepository.save(profile)
        logger.info("Widget token rotated for association {}", profile.id)
        return token
    }

    /**
     * Updates widget configuration: stores the URL of the association's campaign page, normalized by
     * [normalizeCampaignPageUrl]. Null, blank or invalid clears the setting, disabling post-payment
     * redirects.
     *
     * @param userId UUID of the authenticated association user.
     * @param widgetAllowedOrigin Raw campaign page URL supplied by the association.
     * @throws UserNotFoundException if no profile exists for this user.
     * @throws org.commonlink.exception.ConflictException if the bank account (Mollie) is not completed.
     */
    @Transactional
    fun updateWidgetConfig(userId: UUID, widgetAllowedOrigin: String?) {
        onboardingGate.requireBankReady(userId)
        val profile = associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
        profile.widgetAllowedOrigin = normalizeCampaignPageUrl(widgetAllowedOrigin)
        associationProfileRepository.save(profile)
        logger.info("Widget config updated for association {}", profile.id)
    }

    /**
     * Keeps scheme, host, port, path and query of [raw] — the donor must come back to the exact
     * campaign page — and drops the fragment. Returns null for anything that is not an absolute
     * http(s) URL with a host, so an invalid value can never become a redirect target.
     */
    private fun normalizeCampaignPageUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return try {
            val uri = java.net.URI(raw.trim())
            val scheme = uri.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
            java.net.URI(scheme, null, host.lowercase(), uri.port, uri.path?.ifEmpty { "/" } ?: "/", uri.query, null)
                .toString()
                .take(2048)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Disables the donation widget for the association by clearing its token.
     *
     * Any existing embed using the old token will return 404 until a new token is generated.
     *
     * @param userId UUID of the authenticated association user.
     * @throws UserNotFoundException if no profile exists for this user.
     */
    @Transactional
    fun deleteWidgetToken(userId: UUID) {
        val profile = associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
        profile.widgetToken = null
        associationProfileRepository.save(profile)
        logger.info("Widget token deleted for association {}", profile.id)
    }

    /**
     * Marks the association as curator-verified.
     *
     * Used to enqueue an on-chain VERIFY_ASSOCIATION job gated on the association's Monerium
     * wallet address. Monerium was removed (V67) with no replacement wallet-provisioning
     * mechanism, so this is now a pure status update with no on-chain side effect.
     *
     * @param associationId UUID of the [org.commonlink.entity.AssociationProfile].
     * @throws IllegalArgumentException if no profile exists for this id.
     */
    @Transactional
    fun markVerified(associationId: UUID) {
        val association = associationProfileRepository.findById(associationId)
            .orElseThrow { IllegalArgumentException("Association not found: $associationId") }
        association.verificationStatus = VerificationStatus.VERIFIED
        association.verifiedAt = Instant.now()
        associationProfileRepository.save(association)
        logger.info("Association {} marked verified", associationId)
    }

    /**
     * Revokes curator verification for the association.
     *
     * Formerly also enqueued an on-chain REVOKE_ASSOCIATION job (removed with Monerium, V67) —
     * see [markVerified].
     *
     * @param associationId UUID of the [org.commonlink.entity.AssociationProfile].
     * @throws IllegalArgumentException if no profile exists for this id.
     */
    @Transactional
    fun revokeAssociation(associationId: UUID) {
        val association = associationProfileRepository.findById(associationId)
            .orElseThrow { IllegalArgumentException("Association not found: $associationId") }
        association.verificationStatus = VerificationStatus.UNVERIFIED
        associationProfileRepository.save(association)
        logger.info("Association {} verification revoked", associationId)
    }

    /**
     * Restores curator verification after a prior revocation.
     *
     * Formerly also enqueued an on-chain RESTORE_ASSOCIATION job (removed with Monerium, V67) —
     * see [markVerified].
     *
     * @param associationId UUID of the [org.commonlink.entity.AssociationProfile].
     * @throws IllegalArgumentException if no profile exists for this id.
     */
    @Transactional
    fun restoreAssociation(associationId: UUID) {
        val association = associationProfileRepository.findById(associationId)
            .orElseThrow { IllegalArgumentException("Association not found: $associationId") }
        association.verificationStatus = VerificationStatus.VERIFIED
        association.verifiedAt = Instant.now()
        associationProfileRepository.save(association)
        logger.info("Association {} verification restored", associationId)
    }
}
