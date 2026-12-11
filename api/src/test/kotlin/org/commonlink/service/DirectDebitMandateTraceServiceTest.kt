package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateErrorCode
import org.commonlink.exception.DirectDebitMandateInvalidException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.repository.TestFixtures
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.test.util.ReflectionTestUtils
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [DirectDebitMandateTraceService] on mocked repositories: each signer rule with its 422 code and their order,
 * trimming, the trace written (status, e-mail snapshot, truncated instants, IP), the signer remembered on the profile,
 * the unknown user (404) and the in-flight index race (409). The index itself, the CHECK constraints and the round trip
 * are covered on PostgreSQL by `DirectDebitMandatePostgresTest`.
 */
class DirectDebitMandateTraceServiceTest {

    private val profileRepository = mockk<AssociationProfileRepository>()
    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val service = DirectDebitMandateTraceService(profileRepository, mandateRepository)

    private val userId = UUID.randomUUID()
    private val associationId = UUID.randomUUID()
    private val instant = Instant.parse("2026-12-03T10:15:30.123456789Z")
    private val profile = TestFixtures.associationProfile(TestFixtures.associationUser(email = "tresorier@asso.example"))
        .also { ReflectionTestUtils.setField(it, "id", associationId) }

    @BeforeEach
    fun setUp() {
        service.clock = Clock.fixed(instant, ZoneOffset.UTC)
        every { profileRepository.findByUserId(userId) } returns Optional.of(profile)
        every { mandateRepository.saveAndFlush(any()) } answers { firstArg() }
    }

    private fun request(
        name: String? = "Marie Dupont",
        role: String? = "Trésorière",
        place: String? = "Poitiers",
        authorised: Boolean = true,
    ) = service.recordSignatureRequest(userId, name, role, place, authorised, "203.0.113.7")

    private fun codeOf(block: () -> Unit): DirectDebitMandateErrorCode =
        assertThrows<DirectDebitMandateInvalidException> { block() }.also {
            assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, it.httpStatus)
            assertEquals(it.code.name, it.errorCode)
        }.code

    @Test
    fun `a valid request writes the REQUESTED trace and remembers the signer`() {
        val saved = slot<DirectDebitMandate>()
        every { mandateRepository.saveAndFlush(capture(saved)) } answers { firstArg() }

        request(name = "  Marie Dupont ", role = " Trésorière  ", place = "  Poitiers ")

        assertEquals(associationId, saved.captured.associationId)
        with(saved.captured) {
            assertEquals(DirectDebitMandateStatus.REQUESTED, status)
            assertEquals(userId, requestedBy)
            assertEquals("tresorier@asso.example", requestedByEmail)
            assertEquals("Marie Dupont", signerName)
            assertEquals("Trésorière", signerRole)
            assertEquals("Poitiers", signaturePlace)
            assertTrue(authorised)
            assertEquals("203.0.113.7", requestedIp)
            assertEquals(Instant.parse("2026-12-03T10:15:30.123456Z"), requestedAt)
            assertEquals(requestedAt, createdAt)
            assertEquals(requestedAt, updatedAt)
            assertNull(qontoMandateId)
            assertNull(iban)
        }
        assertEquals("Marie Dupont", profile.debitMandateSignerName)
        assertEquals("Trésorière", profile.debitMandateSignerRole)
    }

    @Test
    fun `the signer rules answer 422 with their code`() {
        assertEquals(DirectDebitMandateErrorCode.SIGNER_NAME_REQUIRED, codeOf { request(name = null) })
        assertEquals(DirectDebitMandateErrorCode.SIGNER_NAME_REQUIRED, codeOf { request(name = "   ") })
        assertEquals(DirectDebitMandateErrorCode.SIGNER_NAME_TOO_LONG, codeOf { request(name = "a".repeat(256)) })
        assertEquals(DirectDebitMandateErrorCode.SIGNER_ROLE_REQUIRED, codeOf { request(role = null) })
        assertEquals(DirectDebitMandateErrorCode.SIGNER_ROLE_REQUIRED, codeOf { request(role = " ") })
        assertEquals(DirectDebitMandateErrorCode.SIGNER_ROLE_TOO_LONG, codeOf { request(role = "r".repeat(101)) })
        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_PLACE_REQUIRED, codeOf { request(place = null) })
        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_PLACE_REQUIRED, codeOf { request(place = "  ") })
        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_PLACE_TOO_LONG, codeOf { request(place = "p".repeat(101)) })
        assertEquals(DirectDebitMandateErrorCode.AUTHORISATION_REQUIRED, codeOf { request(authorised = false) })
        verify(exactly = 0) { mandateRepository.saveAndFlush(any()) }
        verify(exactly = 0) { profileRepository.findByUserId(any()) }
        assertNull(profile.debitMandateSignerName)
    }

    @Test
    fun `the maximum lengths are accepted once trimmed`() {
        val saved = slot<DirectDebitMandate>()
        every { mandateRepository.saveAndFlush(capture(saved)) } answers { firstArg() }

        request(name = " " + "a".repeat(255) + " ", role = "r".repeat(100) + "  ", place = "  " + "p".repeat(100))

        assertEquals(255, profile.debitMandateSignerName!!.length)
        assertEquals(100, profile.debitMandateSignerRole!!.length)
        assertEquals(100, saved.captured.signaturePlace!!.length)
    }

    @Test
    fun `the rules apply in the order of the form`() {
        assertEquals(
            DirectDebitMandateErrorCode.SIGNER_NAME_REQUIRED,
            codeOf { request(name = "", role = "", authorised = false) },
        )
        assertEquals(
            DirectDebitMandateErrorCode.SIGNER_ROLE_REQUIRED,
            codeOf { request(role = "", place = "", authorised = false) },
        )
        assertEquals(
            DirectDebitMandateErrorCode.SIGNATURE_PLACE_REQUIRED,
            codeOf { request(place = "", authorised = false) },
        )
    }

    @Test
    fun `normaliseSigner trims the place and makes no database access`() {
        val signer = service.normaliseSigner(" Marie Dupont ", "Trésorière", "  Poitiers  ", true)

        assertEquals("Poitiers", signer.place)
        assertFalse(signer.toString().contains("Poitiers"))
        verify(exactly = 0) { profileRepository.findByUserId(any()) }
    }

    @Test
    fun `a user without association profile gets 404`() {
        every { profileRepository.findByUserId(userId) } returns Optional.empty()

        assertThrows<UserNotFoundException> { request() }
        verify(exactly = 0) { mandateRepository.saveAndFlush(any()) }
    }

    @Test
    fun `losing the in-flight index race answers 409 SIGNATURE_ALREADY_IN_PROGRESS`() {
        every { mandateRepository.saveAndFlush(any()) } throws DataIntegrityViolationException(
            "could not execute statement",
            ConstraintViolationException(
                "duplicate key", SQLException("duplicate key"), DirectDebitMandateTraceService.IN_FLIGHT_INDEX,
            ),
        )

        val ex = assertThrows<DirectDebitMandateConflictException> { request() }

        assertEquals(HttpStatus.CONFLICT, ex.httpStatus)
        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS.name, ex.errorCode)
    }

    @Test
    fun `another integrity violation is not relabelled`() {
        val other = DataIntegrityViolationException(
            "could not execute statement",
            ConstraintViolationException("check", SQLException("check"), "direct_debit_mandates_status_check"),
        )
        every { mandateRepository.saveAndFlush(any()) } throws other

        assertSame(other, assertThrows<DataIntegrityViolationException> { request() })
    }

    @Test
    fun `the index is also recognised from the PostgreSQL message alone`() {
        val fromMessage = DataIntegrityViolationException(
            "could not execute statement",
            SQLException("duplicate key value violates unique constraint \"uq_direct_debit_mandates_in_flight\""),
        )
        val unrelated = DataIntegrityViolationException("x", SQLException("violates unique constraint \"other\""))

        assertTrue(DirectDebitMandateTraceService.violatesInFlightIndex(fromMessage))
        assertFalse(DirectDebitMandateTraceService.violatesInFlightIndex(unrelated))
    }
}
