package org.commonlink.repository

import org.commonlink.entity.AccountingExportProfile
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.Optional
import java.util.UUID

/**
 * Repository of [AccountingExportProfile]. Every lookup is scoped by association and backed by the unique index
 * `(association_id, lower(name))` (V105) through its leading column.
 */
interface AccountingExportProfileRepository : JpaRepository<AccountingExportProfile, UUID> {

    /** [associationId]'s profiles sorted by name, case-insensitively, then by id (stable order). */
    @Query(
        "SELECT p FROM AccountingExportProfile p WHERE p.associationId = :associationId " +
            "ORDER BY LOWER(p.name), p.id",
    )
    fun findAllOfAssociation(@Param("associationId") associationId: UUID): List<AccountingExportProfile>

    /** Profile [id] if it belongs to [associationId]; empty for another association's profile or an unknown id. */
    fun findByIdAndAssociationId(id: UUID, associationId: UUID): Optional<AccountingExportProfile>

    /**
     * Whether a profile of [associationId] other than [profileId] is named [lowerName] case-insensitively.
     * [profileId] is the profile being validated: its existing id on an update, the id about to be inserted on a
     * creation (never null, so PostgreSQL always knows the parameter's type). [lowerName] must already be trimmed and
     * lower-cased.
     */
    @Query(
        "SELECT COUNT(p) > 0 FROM AccountingExportProfile p WHERE p.associationId = :associationId " +
            "AND LOWER(p.name) = :lowerName AND p.id <> :profileId",
    )
    fun existsOtherWithName(
        @Param("associationId") associationId: UUID,
        @Param("lowerName") lowerName: String,
        @Param("profileId") profileId: UUID,
    ): Boolean
}
