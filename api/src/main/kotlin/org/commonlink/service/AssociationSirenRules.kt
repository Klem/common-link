package org.commonlink.service

import org.commonlink.dto.isSiren
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.VerificationStatus
import org.commonlink.exception.AssociationSirenErrorCode
import org.commonlink.exception.AssociationSirenException
import org.commonlink.exception.ConflictException
import org.commonlink.exception.SirenAlreadyRegisteredException
import org.commonlink.repository.AssociationProfileRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * How an association's SIREN changes on the profile screen (`PATCH /api/association/me`, billing sprint F2): the
 * « SIREN, si votre association en a un » field, through which an association signed up with its RNA gives the SIREN
 * that Qonto uses as `tax_identification_number` and e-invoicing address.
 *
 * Rules, checked in this order before anything is written:
 * - blank or absent = no change: a SIREN is never erased;
 * - a verified association that already has a SIREN cannot change it → 409; one without a SIREN may add one;
 * - an association identified by a SIREN (the registry knew no RNA for it at sign-up) may only record that SIREN:
 *   any other → 409 (billing sprint F2 bis, Klem's decision of 09/12: Qonto would otherwise receive a SIREN that is
 *   not the association's as `tax_identification_number` and e-invoicing address);
 * - the new SIREN is not already carried by another profile, as SIREN or as identifier → 409 `SIREN_ALREADY_REGISTERED`;
 * - for an association identified by its RNA, consistency with that RNA, best effort: if the Recherche d'entreprises
 *   registry ties the SIREN to **another** RNA → 422 `SIREN_RNA_MISMATCH`; no RNA found or registry unavailable →
 *   accepted, the curator's registry check reviews it afterwards.
 *
 * Runs inside the caller's transaction. The registry call ([RnaBySirenResolver], 2-second timeouts) happens only when a
 * new SIREN passes the other checks, which is rare (the same trade-off as the sign-up's resolution).
 */
@Component
class AssociationSirenRules(
    private val associationProfileRepository: AssociationProfileRepository,
    private val rnaBySirenResolver: RnaBySirenResolver,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Applies [siren] to [profile] (not saved: the caller saves it).
     *
     * @param profile The persisted profile being updated.
     * @param siren New SIREN (9 digits or blank, already validated by the DTO); null or blank keeps the stored one.
     * @throws ConflictException if the association is verified and already has a different SIREN, or if it is
     *   identified by a SIREN and the new one differs from it.
     * @throws SirenAlreadyRegisteredException if another profile already carries the new SIREN.
     * @throws AssociationSirenException `SIREN_RNA_MISMATCH` if the registry ties the new SIREN to another RNA.
     */
    fun apply(profile: AssociationProfile, siren: String?) {
        val newSiren = siren?.trim()?.ifBlank { null } ?: return
        if (newSiren == profile.siren) return

        if (profile.siren != null && profile.verificationStatus == VerificationStatus.VERIFIED) {
            throw ConflictException("SIREN cannot be modified once the association is verified")
        }
        val identifier = profile.identifier.trim().uppercase()
        if (isSiren(identifier) && newSiren != identifier) {
            log.info("SIREN refused for association {}: it differs from the SIREN that identifies it", profile.id)
            throw ConflictException("An association identified by its SIREN can only record that SIREN")
        }
        val id = requireNotNull(profile.id) { "profile must be persisted" }
        if (associationProfileRepository.existsBySirenAndIdNot(newSiren, id) ||
            associationProfileRepository.existsByIdentifierAndIdNot(newSiren, id)
        ) {
            log.info("Duplicate SIREN refused for association {}", id)
            throw SirenAlreadyRegisteredException()
        }
        if (!isSiren(identifier)) {
            val registryRna = rnaBySirenResolver.resolve(newSiren)
            if (registryRna != null && registryRna != identifier) {
                log.info("SIREN refused for association {}: the registry ties it to another RNA", id)
                throw AssociationSirenException(
                    AssociationSirenErrorCode.SIREN_RNA_MISMATCH,
                    "The SIREN does not belong to this association according to the registry",
                )
            }
        }
        profile.siren = newSiren
        log.info("SIREN set for association {}", id)
    }
}
