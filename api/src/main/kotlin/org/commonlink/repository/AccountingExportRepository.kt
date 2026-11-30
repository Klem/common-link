package org.commonlink.repository

import org.commonlink.entity.AccountingExport
import org.commonlink.entity.AccountingExportItem
import org.commonlink.entity.AccountingExportItemId
import org.commonlink.entity.AccountingExportOperationType
import org.commonlink.entity.AccountingExportPeriod
import org.commonlink.entity.ExportFileType
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Metadata of an [AccountingExport], without its stored file.
 *
 * @property id The export.
 * @property createdAt When it was run.
 * @property operationCount Number of operations it contained.
 * @property formatName Name of its format at export time.
 * @property fileName Name of its stored file (the one a re-download gets).
 */
data class AccountingExportSummary(
    val id: UUID,
    val createdAt: Instant,
    val operationCount: Int,
    val formatName: String,
    val fileName: String,
)

/**
 * One row of the export history (`GET /api/association/accounting/exports`): every column of [AccountingExport]
 * except the stored file.
 */
data class AccountingExportHistoryRow(
    val id: UUID,
    val createdAt: Instant,
    val formatName: String,
    val fileType: ExportFileType,
    val operationType: AccountingExportOperationType,
    val campaignId: UUID?,
    val campaignName: String?,
    val period: AccountingExportPeriod,
    val periodFrom: LocalDate?,
    val periodTo: LocalDate?,
    val withProofs: Boolean,
    val baseline: Boolean,
    val operationCount: Int,
    val fileName: String,
    val sizeBytes: Long,
)

/**
 * The stored file of an [AccountingExport] and what its download headers need.
 *
 * @property content The bytes downloaded at export time, unchanged.
 */
class StoredExportFile(
    val id: UUID,
    val fileName: String,
    val contentType: String,
    val operationCount: Int,
    val content: ByteArray,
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
        SELECT new org.commonlink.repository.AccountingExportSummary(e.id, e.createdAt, e.operationCount, e.formatName, e.fileName)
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

    /**
     * Export history of [associationId], newest first (then by id, a stable order), every export included, never
     * selecting the file. Not paginated: one row per export the association ran by hand, so the front sorts the whole
     * list (sprint Q1). Uses the `(association_id, created_at)` index.
     */
    @Query(
        """
        SELECT new org.commonlink.repository.AccountingExportHistoryRow(
            e.id, e.createdAt, e.formatName, e.fileType, e.operationType, e.campaignId, e.campaignName, e.period,
            e.periodFrom, e.periodTo, e.withProofs, e.baseline, e.operationCount, e.fileName, e.sizeBytes)
        FROM AccountingExport e
        WHERE e.associationId = :associationId
        ORDER BY e.createdAt DESC, e.id DESC
        """
    )
    fun findHistory(@Param("associationId") associationId: UUID): List<AccountingExportHistoryRow>

    /**
     * Stored file of export [id] if it belongs to [associationId]; null for another association's export or an
     * unknown id (both answer 404).
     */
    @Query(
        """
        SELECT new org.commonlink.repository.StoredExportFile(e.id, e.fileName, e.contentType, e.operationCount, e.content)
        FROM AccountingExport e
        WHERE e.id = :id AND e.associationId = :associationId
        """
    )
    fun findFile(@Param("id") id: UUID, @Param("associationId") associationId: UUID): StoredExportFile?

    /**
     * Serializes the exports of one association: locks the association's `association_profiles` row until the
     * transaction ends and returns its id (null when it does not exist). Must run in a transaction.
     *
     * `FOR NO KEY UPDATE` rather than `FOR UPDATE`: it conflicts with another export's lock (and with updates of the
     * row) but not with the `FOR KEY SHARE` lock PostgreSQL takes on the row when a child row referencing it is
     * inserted, so donations, payouts or campaigns of the association are never blocked while a file is generated.
     * Returns the id only, never the entity: nothing managed can be left stale by the lock. PostgreSQL syntax: only
     * the real-database tests run it.
     */
    @Query(
        value = "SELECT id FROM association_profiles WHERE id = :associationId FOR NO KEY UPDATE",
        nativeQuery = true,
    )
    fun lockAssociationForExport(@Param("associationId") associationId: UUID): UUID?
}

/** Repository of [AccountingExportItem]; written by the export engine (EXP-5) through [AccountingExportItemInserting]. */
interface AccountingExportItemRepository :
    JpaRepository<AccountingExportItem, AccountingExportItemId>,
    AccountingExportItemInserting
