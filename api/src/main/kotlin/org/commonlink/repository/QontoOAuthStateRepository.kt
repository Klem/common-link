package org.commonlink.repository

import org.commonlink.entity.QontoOAuthState
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

/** Persistence of [QontoOAuthState] (CSRF states of "Connecter Qonto"). */
interface QontoOAuthStateRepository : JpaRepository<QontoOAuthState, String> {

    /**
     * Deletes the state [state] and returns how many rows went (0 or 1). The single-use guard: of two callbacks carrying
     * the same state, only the one that deletes the row may exchange the code.
     */
    @Modifying
    @Query("DELETE FROM QontoOAuthState s WHERE s.state = :state")
    fun deleteByStateReturningCount(@Param("state") state: String): Int

    /** Deletes every state expired before [now] (index `idx_qonto_oauth_states_expires_at`). */
    @Modifying
    @Query("DELETE FROM QontoOAuthState s WHERE s.expiresAt < :now")
    fun deleteExpired(@Param("now") now: Instant): Int
}
