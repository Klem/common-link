package org.commonlink.repository

import jakarta.persistence.EntityManager
import org.commonlink.entity.QontoConnection
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.UUID

/**
 * Persistence of the single [QontoConnection] row (V107: at most one).
 *
 * The entity is saved whole: only save a row read under the lock ([QontoConnectionLocking.findForUpdate]), otherwise a
 * refresh token rotated meanwhile can be written back.
 */
interface QontoConnectionRepository : JpaRepository<QontoConnection, UUID>, QontoConnectionLocking {

    /** The connection, or null when Qonto was never connected. Read only: never save it back without the lock. */
    @Query("SELECT c FROM QontoConnection c")
    fun findSingle(): QontoConnection?
}

/** Row lock on the Qonto connection (implemented by [QontoConnectionLockingImpl]). */
interface QontoConnectionLocking {

    /**
     * The connection read `FOR UPDATE`, or null when there is none. The state is always the one read under the lock:
     * an instance already managed in the persistence context (open-in-view) is refreshed, so a refresh token rotated
     * meanwhile is never read stale nor written back. Must run inside a transaction.
     */
    fun findForUpdate(): QontoConnection?
}

/** Implementation of [QontoConnectionLocking]: native `FOR UPDATE`, then a refresh of the managed instance. */
class QontoConnectionLockingImpl(private val entityManager: EntityManager) : QontoConnectionLocking {

    /** See [QontoConnectionLocking.findForUpdate]. */
    override fun findForUpdate(): QontoConnection? {
        val connection = entityManager
            .createNativeQuery("SELECT * FROM qonto_connections FOR UPDATE", QontoConnection::class.java)
            .resultList
            .firstOrNull() as? QontoConnection
            ?: return null
        entityManager.refresh(connection)
        return connection
    }
}
