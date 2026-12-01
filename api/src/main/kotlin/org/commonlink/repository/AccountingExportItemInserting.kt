package org.commonlink.repository

import org.commonlink.entity.AccountingOperationKind
import org.springframework.jdbc.core.JdbcTemplate
import java.util.UUID

/**
 * Bulk insert of the items of an accounting export, mixed into [AccountingExportItemRepository] as a Spring Data
 * fragment (implemented by [AccountingExportItemInsertingImpl]).
 */
interface AccountingExportItemInserting {

    /**
     * Inserts one `accounting_export_items` row per operation of [operations] for export [exportId], in JDBC batches.
     * The export row must already be flushed (foreign key). Must run in the export's transaction.
     *
     * Not `saveAll`: the item's key is assigned, so Spring Data would `merge` each item — one `SELECT` per operation —
     * and no JDBC batching is configured for Hibernate.
     */
    fun insertItems(exportId: UUID, operations: Collection<Pair<AccountingOperationKind, UUID>>)
}

/**
 * Implementation of [AccountingExportItemInserting]: [JdbcTemplate] batches, which run on the connection of the
 * surrounding JPA transaction (the JPA transaction manager exposes it to JDBC access code).
 */
class AccountingExportItemInsertingImpl(private val jdbcTemplate: JdbcTemplate) : AccountingExportItemInserting {

    companion object {
        /** Rows per JDBC batch. */
        const val BATCH_SIZE = 500
    }

    /** See [AccountingExportItemInserting.insertItems]. */
    override fun insertItems(exportId: UUID, operations: Collection<Pair<AccountingOperationKind, UUID>>) {
        if (operations.isEmpty()) return
        jdbcTemplate.batchUpdate(
            "INSERT INTO accounting_export_items (export_id, operation_kind, operation_id) VALUES (?, ?, ?)",
            operations,
            BATCH_SIZE,
        ) { statement, (kind, id) ->
            statement.setObject(1, exportId)
            statement.setString(2, kind.name)
            statement.setObject(3, id)
        }
    }
}
