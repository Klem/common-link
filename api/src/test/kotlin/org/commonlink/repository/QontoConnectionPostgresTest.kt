package org.commonlink.repository

import org.commonlink.entity.QontoConnection
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.QontoOAuthStateInvalidException
import org.commonlink.service.QontoOAuthStateStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * V107 and V113 on a real PostgreSQL (real Flyway, `ddl-auto: validate`): the single-row index, the state CHECK, the
 * encrypted round trip, the organization columns, the `FOR UPDATE` read, and the CSRF state queries (single use,
 * expiry, purge).
 */
class QontoConnectionPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var connectionRepository: QontoConnectionRepository
    @Autowired private lateinit var stateRepository: QontoOAuthStateRepository
    @Autowired private lateinit var stateStore: QontoOAuthStateStore
    @Autowired private lateinit var transactionTemplate: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM qonto_connections")
        jdbc.update("DELETE FROM qonto_oauth_states")
        stateStore.clock = Clock.systemUTC()
    }

    private fun connection() = QontoConnection(
        accessToken = "access-1",
        accessTokenExpiresAt = now.plusSeconds(3600),
        refreshToken = "refresh-1",
        grantedScopes = "webhook offline_access",
        connectedBy = UUID.randomUUID(),
        connectedAt = now,
        webhookSecret = "secret-1",
        createdAt = now,
        updatedAt = now,
    )

    @Test
    fun `round trip - tokens and secret read back, defaults applied`() {
        val id = connectionRepository.saveAndFlush(connection()).id!!

        val reloaded = transactionTemplate.execute { connectionRepository.findForUpdate() }!!

        assertEquals(id, reloaded.id)
        assertEquals(QontoConnectionState.ACTIVE, reloaded.state)
        assertEquals("access-1", reloaded.accessToken)
        assertEquals("refresh-1", reloaded.refreshToken)
        assertEquals("secret-1", reloaded.webhookSecret)
        assertEquals("webhook offline_access", reloaded.grantedScopes)
        assertEquals(now, reloaded.connectedAt)
        assertNull(reloaded.webhookSubscriptionId)
        assertNull(reloaded.organizationId)
        assertNull(reloaded.organizationLegalName)
        assertNotNull(connectionRepository.findSingle())
    }

    @Test
    fun `round trip - organization id and legal name (V113) read back`() {
        val legalName = "É".repeat(QontoConnection.ORGANIZATION_LEGAL_NAME_LENGTH)
        connectionRepository.saveAndFlush(
            connection().apply {
                organizationId = "cb47875a-9b12-416e-aa9a-265b9dfaeee7"
                organizationLegalName = legalName
            },
        )

        val reloaded = connectionRepository.findSingle()!!

        assertEquals("cb47875a-9b12-416e-aa9a-265b9dfaeee7", reloaded.organizationId)
        assertEquals(legalName, reloaded.organizationLegalName)
    }

    @Test
    fun `a second connection row is refused`() {
        connectionRepository.saveAndFlush(connection())

        assertThrows(DataIntegrityViolationException::class.java) { connectionRepository.saveAndFlush(connection()) }
    }

    @Test
    fun `a state outside the enum is refused by the CHECK`() {
        assertThrows(DataIntegrityViolationException::class.java) {
            jdbc.update(
                "INSERT INTO qonto_connections (id, state, granted_scopes, connected_at, created_at, updated_at) " +
                    "VALUES (?, 'DISCONNECTED', '', now(), now(), now())",
                UUID.randomUUID(),
            )
        }
    }

    @Test
    fun `no connection - findForUpdate and findSingle return null`() {
        assertNull(transactionTemplate.execute { connectionRepository.findForUpdate() })
        assertNull(connectionRepository.findSingle())
    }

    @Test
    fun `state - consumed once for the curator who asked, then refused`() {
        val curator = UUID.randomUUID()
        val state = stateStore.issue(curator)

        assertEquals(curator, stateStore.consume(state))
        assertThrows(QontoOAuthStateInvalidException::class.java) { stateStore.consume(state) }
        assertThrows(QontoOAuthStateInvalidException::class.java) { stateStore.consume("never-issued") }
    }

    @Test
    fun `state - refused once expired, and purged by the next issue`() {
        stateStore.clock = Clock.fixed(now.minus(Duration.ofMinutes(11)), ZoneOffset.UTC)
        val old = stateStore.issue(UUID.randomUUID())
        stateStore.clock = Clock.systemUTC()

        assertThrows(QontoOAuthStateInvalidException::class.java) { stateStore.consume(old) }
        assertNotNull(stateRepository.findById(old).orElse(null), "a refused consume rolls its delete back")

        stateStore.issue(UUID.randomUUID())
        assertNull(stateRepository.findById(old).orElse(null))
        assertEquals(1, stateRepository.count())
    }
}
