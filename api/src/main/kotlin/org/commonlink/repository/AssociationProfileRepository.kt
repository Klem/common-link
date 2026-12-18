package org.commonlink.repository

import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.VerificationStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.util.Optional
import java.util.UUID

interface AssociationProfileRepository : JpaRepository<AssociationProfile, UUID> {
    fun findByUserId(userId: UUID): Optional<AssociationProfile>
    fun findByIdentifier(identifier: String): Optional<AssociationProfile>

    /**
     * Whether any profile already carries this identifier.
     *
     * `association_profiles.identifier` has no unique constraint (plain index since V4), so
     * duplicates are possible in existing data and an `Optional` finder would raise
     * `IncorrectResultSizeDataAccessException`. A boolean projection cannot.
     */
    fun existsByIdentifier(identifier: String): Boolean

    /**
     * Whether any profile already carries this SIREN in the secondary [AssociationProfile.siren] column. Backed by the
     * partial index `association_profiles_siren_not_null_idx` (V115).
     */
    fun existsBySiren(siren: String): Boolean

    /**
     * Whether a profile other than [id] carries this SIREN in [AssociationProfile.siren]: the duplicate SIREN refusal of
     * the profile screen (billing sprint F2, `AssociationSirenRules`), which must not count the profile itself.
     */
    fun existsBySirenAndIdNot(siren: String, id: UUID): Boolean

    /** Whether a profile other than [id] has [identifier] as its primary identifier (same refusal, identifier side). */
    fun existsByIdentifierAndIdNot(identifier: String, id: UUID): Boolean
    fun findByVerificationStatus(status: VerificationStatus, pageable: Pageable): Page<AssociationProfile>
    fun findByWidgetToken(widgetToken: String): Optional<AssociationProfile>

    /**
     * Sets the Qonto client id of profile [id] when it has none yet ([AssociationProfile.qontoClientId], V109). A bulk
     * update touching that column only, so that it never overwrites a concurrent edit of the profile; the persistence
     * context is cleared afterwards, so that no stale copy of the profile is flushed back over it.
     *
     * @return 1 when set, 0 when the profile already had a client id (or does not exist).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE AssociationProfile p SET p.qontoClientId = :clientId WHERE p.id = :id AND p.qontoClientId IS NULL")
    fun setQontoClientIdIfAbsent(@Param("id") id: UUID, @Param("clientId") clientId: String): Int

    /**
     * Replaces the Qonto client id of profile [id] by [clientId] when it is still [deletedClientId], a client deleted at
     * Qonto. Same bulk update as [setQontoClientIdIfAbsent]: a concurrent replacement is never overwritten.
     *
     * @return 1 when replaced, 0 when the profile no longer had [deletedClientId] (or does not exist).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE AssociationProfile p SET p.qontoClientId = :clientId WHERE p.id = :id AND p.qontoClientId = :deletedClientId")
    fun replaceQontoClientId(
        @Param("id") id: UUID,
        @Param("deletedClientId") deletedClientId: String,
        @Param("clientId") clientId: String,
    ): Int
}
