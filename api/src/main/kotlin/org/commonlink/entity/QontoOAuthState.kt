package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * CSRF `state` of a Qonto OAuth authorization request ("Connecter Qonto").
 *
 * Created when a curator asks for the authorization URL, consumed (deleted) by the callback that exchanges the code:
 * single use, valid until [expiresAt] (10 minutes, the lifetime of Qonto's authorization code). It binds the callback,
 * which arrives without a JWT, to the curator who started the flow.
 */
@Entity
@Table(name = "qonto_oauth_states")
class QontoOAuthState(

    /** Random value sent to Qonto as `state` and echoed back on the callback. */
    @Id
    @Column(name = "state", nullable = false, updatable = false, length = 64)
    val state: String,

    /** Curator who started the authorization (`users.id`). */
    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: UUID,

    /** After this instant the state is refused. */
    @Column(name = "expires_at", nullable = false, updatable = false)
    val expiresAt: Instant,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
)
