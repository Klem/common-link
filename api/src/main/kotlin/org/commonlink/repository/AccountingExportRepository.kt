package org.commonlink.repository

import org.commonlink.entity.AccountingExport
import org.commonlink.entity.AccountingExportItem
import org.commonlink.entity.AccountingExportItemId
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/**
 * Metadata of an [AccountingExport], without its stored file.
 *
 * @property id The export.
 * @property createdAt When it was run.
 * @property operationCount Number of operations it contained.
 * @property formatName Name of its format at export time.
 */
data class AccountingExportSummary(
    val id: UUID,
    val createdAt: Instant,
    val operationCount: Int,
    val formatName: String,
)

/**
 * Repository of [AccountingExport]. Loading the entity loads its file (see [AccountingExport]): read paths use the
 * projections below; lookups by association use the `(association_id, created_at)` index (V104).
 */
interface AccountingExportRepository : JpaRepository<AccountingExport, UUID> {

    /** Whether [associationId] ever exported (selects no file). */
    fun existsByAssociationId(associationId: UUID): Boolean

    /**
     * Metadata of [associationId]'s baseline exports, newest first, never selecting the file. Pass a one-row
     * [pageable] for the latest one (« dernier export »).
     */
    @Query(
        """
        SELECT new org.commonlink.repository.AccountingExportSummary(e.id, e.createdAt, e.operationCount, e.formatName)
        FROM AccountingExport e
        WHERE e.associationId = :associationId
          AND e.baseline = true
        ORDER BY e.createdAt DESC, e.id DESC
        """
    )
    fun findBaselineSummaries(
        @Param("associationId") associationId: UUID,
        pageable: Pageable,
    ): List<AccountingExportSummary>
}

/** Repository of [AccountingExportItem]; written by the export engine (EXP-5). */
interface AccountingExportItemRepository : JpaRepository<AccountingExportItem, AccountingExportItemId>
