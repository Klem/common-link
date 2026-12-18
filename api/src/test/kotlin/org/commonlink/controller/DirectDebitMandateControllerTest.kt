package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.commonlink.dto.DirectDebitMandatePdfDownload
import org.commonlink.dto.DirectDebitMandatePendingRequest
import org.commonlink.dto.DirectDebitMandateRevocationBlocker
import org.commonlink.dto.DirectDebitMandateStateResponse
import org.commonlink.dto.DirectDebitMandateTabState
import org.commonlink.exception.ConflictException
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateErrorCode
import org.commonlink.exception.DirectDebitMandateInvalidException
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateNotFoundException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.UserRepository
import org.commonlink.security.ClientIpResolver
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.DirectDebitMandateDocumentService
import org.commonlink.service.DirectDebitMandateSignatureLink
import org.commonlink.service.DirectDebitMandateService
import org.commonlink.service.DirectDebitMandateSignatureService
import org.commonlink.service.DirectDebitMandateStandingService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultMatcher
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * [DirectDebitMandateController]: ASSOCIATION only, the connected user's id and the client IP passed on, the body
 * forwarded as typed (rules checked by the service), and each refusal answered with its status and `code`; the stored
 * PDF of the signed mandate served as an attachment, 404 `NO_ACTIVE_MANDATE` without one; the state of the tab, the
 * replacement request (passed on as a replacement) and the revocation (S6.1); the resumed signature (S6.2).
 */
@WebMvcTest(DirectDebitMandateController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class, ClientIpResolver::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!",
])
class DirectDebitMandateControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var signatureService: DirectDebitMandateSignatureService
    @MockkBean private lateinit var documentService: DirectDebitMandateDocumentService
    @MockkBean private lateinit var mandateService: DirectDebitMandateService
    @MockkBean private lateinit var standingService: DirectDebitMandateStandingService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val userId = UUID.fromString("00000000-0000-0000-0000-00000000a550")
    private val path = "/api/association/direct-debit-mandate/signature"
    private val body = """{"signerName":"  Marie Dupont ","signerRole":"Trésorière","signaturePlace":" Poitiers","authorised":true}"""

    private fun asAssociation(json: String = body) =
        post(path).with(user(userId.toString()).roles("ASSOCIATION"))
            .contentType(MediaType.APPLICATION_JSON).content(json)

    private fun fails(ex: Exception, expectedStatus: ResultMatcher, code: String?) {
        every { signatureService.requestSignature(any(), any(), any(), any(), any(), any()) } throws ex
        val result = mockMvc.perform(asAssociation()).andExpect(expectedStatus)
        if (code != null) result.andExpect(jsonPath("$.code").value(code))
    }

    @Test
    fun `401 without JWT, 403 for every other role`() {
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized)
        listOf("DONOR", "CURATOR", "ADMIN", "COMPLIANCE_OFFICER").forEach { role ->
            mockMvc.perform(
                post(path).with(user(userId.toString()).roles(role)).contentType(MediaType.APPLICATION_JSON).content(body),
            ).andExpect(status().isForbidden)
        }
        verify(exactly = 0) { signatureService.requestSignature(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `200 with the signing link - user id, body as typed and client IP passed to the service`() {
        val ip = slot<String>()
        every {
            signatureService.requestSignature(userId, "  Marie Dupont ", "Trésorière", " Poitiers", true, capture(ip))
        } returns DirectDebitMandateSignatureLink("https://pay.qonto.com/mandates/m-1")

        mockMvc.perform(asAssociation().with { it.remoteAddr = "203.0.113.7"; it })
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.signUrl").value("https://pay.qonto.com/mandates/m-1"))

        assertEquals("203.0.113.7", ip.captured)
    }

    @Test
    fun `a missing box is passed as not ticked`() {
        every { signatureService.requestSignature(userId, "Marie", "Trésorière", "Poitiers", false, any()) } throws
            DirectDebitMandateInvalidException(DirectDebitMandateErrorCode.AUTHORISATION_REQUIRED, "box")

        mockMvc.perform(asAssociation("""{"signerName":"Marie","signerRole":"Trésorière","signaturePlace":"Poitiers"}"""))
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.code").value("AUTHORISATION_REQUIRED"))
    }

    @Test
    fun `each refusal answers its status and code`() {
        fails(DirectDebitMandateInvalidException(DirectDebitMandateErrorCode.SIGNER_NAME_REQUIRED, "x"), status().isUnprocessableContent, "SIGNER_NAME_REQUIRED")
        fails(DirectDebitMandateInvalidException(DirectDebitMandateErrorCode.SIGNATURE_PLACE_REQUIRED, "x"), status().isUnprocessableContent, "SIGNATURE_PLACE_REQUIRED")
        fails(DirectDebitMandateInvalidException(DirectDebitMandateErrorCode.SIGNATURE_PLACE_TOO_LONG, "x"), status().isUnprocessableContent, "SIGNATURE_PLACE_TOO_LONG")
        fails(ConflictException("collection not set up"), status().isConflict, null)
        fails(DirectDebitMandateConflictException(DirectDebitMandateErrorCode.MANDATE_ALREADY_ACTIVE, "x"), status().isConflict, "MANDATE_ALREADY_ACTIVE")
        fails(DirectDebitMandateConflictException(DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS, "x"), status().isConflict, "SIGNATURE_ALREADY_IN_PROGRESS")
        fails(UserNotFoundException("no profile"), status().isNotFound, null)
        fails(DirectDebitMandateUpstreamException("down"), status().isBadGateway, "QONTO_UNAVAILABLE")
        fails(QontoNotConfiguredException(), status().isServiceUnavailable, "QONTO_NOT_CONFIGURED")
    }

    @Test
    fun `an unreadable body is a 400`() {
        mockMvc.perform(asAssociation("""{"authorised":"maybe"}""")).andExpect(status().isBadRequest)
        verify(exactly = 0) { signatureService.requestSignature(any(), any(), any(), any(), any(), any()) }
    }

    // ── GET /pdf (S4) ────────────────────────────────────────────────────────────────────────────────────────────

    private val pdfPath = "/api/association/direct-debit-mandate/pdf"

    @Test
    fun `pdf - 401 without JWT, 403 for every other role`() {
        mockMvc.perform(get(pdfPath)).andExpect(status().isUnauthorized)
        listOf("DONOR", "CURATOR", "ADMIN", "COMPLIANCE_OFFICER").forEach { role ->
            mockMvc.perform(get(pdfPath).with(user(userId.toString()).roles(role))).andExpect(status().isForbidden)
        }
        verify(exactly = 0) { documentService.currentPdf(any()) }
    }

    @Test
    fun `pdf - the stored PDF of the connected user's association, as an attachment`() {
        val bytes = byteArrayOf(37, 80, 68, 70)
        every { documentService.currentPdf(userId) } returns DirectDebitMandatePdfDownload("mandat-prelevement-RUM-1.pdf", bytes)

        mockMvc.perform(get(pdfPath).with(user(userId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isOk)
            .andExpect(content().contentType(MediaType.APPLICATION_PDF))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"mandat-prelevement-RUM-1.pdf\""))
            .andExpect(content().bytes(bytes))
    }

    @Test
    fun `pdf - no signed mandate is 404 NO_ACTIVE_MANDATE, no profile a plain 404`() {
        every { documentService.currentPdf(userId) } throws DirectDebitMandateNotFoundException("No signed direct debit mandate")
        mockMvc.perform(get(pdfPath).with(user(userId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("NO_ACTIVE_MANDATE"))

        every { documentService.currentPdf(userId) } throws NotFoundException("Association profile not found")
        mockMvc.perform(get(pdfPath).with(user(userId.toString()).roles("ASSOCIATION"))).andExpect(status().isNotFound)
    }

    // ── S6.1: state, replacement, revocation ─────────────────────────────────────────────────────────────────────

    private val basePath = "/api/association/direct-debit-mandate"
    private val replacementPath = "$basePath/replacement"
    private val revocationPath = "$basePath/revocation"

    private val activeState = DirectDebitMandateStateResponse(
        state = DirectDebitMandateTabState.ACTIVE, replacementInProgress = false, uniqueMandateReference = "RUM-1",
        maskedIban = "FR76 •••• •••• •••• •••• 0143", signedOn = LocalDate.parse("2026-12-04"), signerName = "Marie Dupont",
        signerRole = "Trésorière", signaturePlace = "Poitiers", lapsesOn = LocalDate.parse("2029-12-04"),
        lastDebitOn = null, revokedOn = null, pdfAvailable = true, collectSuspended = false,
        pendingRequest = DirectDebitMandatePendingRequest(Instant.parse("2026-12-20T10:00:00Z"), "Marie Dupont", "Trésorière"),
        lastSignerName = "Marie Dupont", lastSignerRole = "Trésorière", creditorName = "CommonLink SAS",
        creditorIdentifier = "FR77ZZZ8B4614", revocable = false,
        revocationBlockedBy = DirectDebitMandateRevocationBlocker.CAMPAIGN, revokedByAssociation = false,
        invoicesToPayByTransfer = true,
    )

    @Test
    fun `S6_1 endpoints - 401 without JWT, 403 for every other role`() {
        mockMvc.perform(get(basePath)).andExpect(status().isUnauthorized)
        mockMvc.perform(post(revocationPath)).andExpect(status().isUnauthorized)
        mockMvc.perform(post(replacementPath).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized)
        listOf("DONOR", "CURATOR", "ADMIN", "COMPLIANCE_OFFICER").forEach { role ->
            mockMvc.perform(get(basePath).with(user(userId.toString()).roles(role))).andExpect(status().isForbidden)
            mockMvc.perform(post(revocationPath).with(user(userId.toString()).roles(role))).andExpect(status().isForbidden)
            mockMvc.perform(
                post(replacementPath).with(user(userId.toString()).roles(role)).contentType(MediaType.APPLICATION_JSON).content(body),
            ).andExpect(status().isForbidden)
        }
        verify(exactly = 0) { standingService.stateFor(any()) }
        verify(exactly = 0) { mandateService.revoke(any()) }
    }

    @Test
    fun `state - 200 with the state of the connected user's association, 404 without profile`() {
        every { standingService.stateFor(userId) } returns activeState

        mockMvc.perform(get(basePath).with(user(userId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.state").value("ACTIVE"))
            .andExpect(jsonPath("$.maskedIban").value("FR76 •••• •••• •••• •••• 0143"))
            .andExpect(jsonPath("$.signedOn").value("2026-12-04"))
            .andExpect(jsonPath("$.lapsesOn").value("2029-12-04"))
            .andExpect(jsonPath("$.collectSuspended").value(false))
            .andExpect(jsonPath("$.pendingRequest.requestedAt").value("2026-12-20T10:00:00Z"))
            .andExpect(jsonPath("$.pendingRequest.signerName").value("Marie Dupont"))
            .andExpect(jsonPath("$.lastSignerRole").value("Trésorière"))
            .andExpect(jsonPath("$.creditorIdentifier").value("FR77ZZZ8B4614"))
            .andExpect(jsonPath("$.revokedByAssociation").value(false))
            .andExpect(jsonPath("$.invoicesToPayByTransfer").value(true))

        every { standingService.stateFor(userId) } throws UserNotFoundException("no profile")
        mockMvc.perform(get(basePath).with(user(userId.toString()).roles("ASSOCIATION"))).andExpect(status().isNotFound)
    }

    @Test
    fun `replacement - passed on as a replacement with the body as typed, 409 NO_ACTIVE_MANDATE without a signed mandate`() {
        every {
            signatureService.requestSignature(userId, "  Marie Dupont ", "Trésorière", " Poitiers", true, any(), true)
        } returns DirectDebitMandateSignatureLink("https://pay.qonto.com/mandates/m-2")

        mockMvc.perform(
            post(replacementPath).with(user(userId.toString()).roles("ASSOCIATION")).contentType(MediaType.APPLICATION_JSON).content(body),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.signUrl").value("https://pay.qonto.com/mandates/m-2"))

        listOf(
            DirectDebitMandateConflictException(DirectDebitMandateErrorCode.NO_ACTIVE_MANDATE, "nothing to replace") to "NO_ACTIVE_MANDATE",
            DirectDebitMandateInvalidException(DirectDebitMandateErrorCode.SIGNER_ROLE_REQUIRED, "x") to "SIGNER_ROLE_REQUIRED",
            UserNotFoundException("no profile") to null,
        ).forEach { (ex, code) ->
            every { signatureService.requestSignature(any(), any(), any(), any(), any(), any(), true) } throws ex
            val result = mockMvc.perform(
                post(replacementPath).with(user(userId.toString()).roles("ASSOCIATION")).contentType(MediaType.APPLICATION_JSON).content(body),
            ).andExpect(status().`is`(ex.httpStatus.value()))
            if (code != null) result.andExpect(jsonPath("$.code").value(code))
        }
    }

    @Test
    fun `revocation - 200 with the new state after the revocation`() {
        every { mandateService.revoke(userId) } returns Unit
        every { standingService.stateFor(userId) } returns activeState.copy(
            state = DirectDebitMandateTabState.REVOKED, lapsesOn = null, revokedOn = LocalDate.parse("2027-02-03"),
            collectSuspended = true, pendingRequest = null,
        )

        mockMvc.perform(post(revocationPath).with(user(userId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.state").value("REVOKED"))
            .andExpect(jsonPath("$.revokedOn").value("2027-02-03"))
            .andExpect(jsonPath("$.collectSuspended").value(true))

        verify(exactly = 1) { mandateService.revoke(userId) }
    }

    @Test
    fun `revocation - each refusal answers its status and code`() {
        listOf(
            DirectDebitMandateNotCancelableException("not now") to "MANDATE_NOT_CANCELABLE",
            DirectDebitMandateConflictException(DirectDebitMandateErrorCode.NO_ACTIVE_MANDATE, "x") to "NO_ACTIVE_MANDATE",
            DirectDebitMandateConflictException(DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS, "x") to "SIGNATURE_ALREADY_IN_PROGRESS",
            DirectDebitMandateConflictException(DirectDebitMandateErrorCode.REVOCATION_BLOCKED_BY_CAMPAIGN, "x") to "REVOCATION_BLOCKED_BY_CAMPAIGN",
            DirectDebitMandateConflictException(DirectDebitMandateErrorCode.REVOCATION_BLOCKED_BY_INVOICE, "x") to "REVOCATION_BLOCKED_BY_INVOICE",
            DirectDebitMandateUpstreamException("down") to "QONTO_UNAVAILABLE",
            QontoNotConfiguredException() to "QONTO_NOT_CONFIGURED",
        ).forEach { (ex, code) ->
            every { mandateService.revoke(userId) } throws ex
            mockMvc.perform(post(revocationPath).with(user(userId.toString()).roles("ASSOCIATION")))
                .andExpect(status().`is`(ex.httpStatus.value()))
                .andExpect(jsonPath("$.code").value(code))
        }
        verify(exactly = 0) { standingService.stateFor(any()) }

        every { mandateService.revoke(userId) } throws UserNotFoundException("no profile")
        mockMvc.perform(post(revocationPath).with(user(userId.toString()).roles("ASSOCIATION"))).andExpect(status().isNotFound)
    }

    // ── Q6: « Annuler cette demande » ─────────────────────────────────────────────────────────────────────────

    private val cancellationPath = "$basePath/signature/cancellation"

    @Test
    fun `cancel request - 401 without JWT, 403 for every other role`() {
        mockMvc.perform(post(cancellationPath)).andExpect(status().isUnauthorized)
        listOf("DONOR", "CURATOR", "ADMIN", "COMPLIANCE_OFFICER").forEach { role ->
            mockMvc.perform(post(cancellationPath).with(user(userId.toString()).roles(role))).andExpect(status().isForbidden)
        }
        verify(exactly = 0) { mandateService.cancelRequest(any()) }
    }

    @Test
    fun `cancel request - 200 with the new state of the connected user's association`() {
        every { mandateService.cancelRequest(userId) } returns Unit
        every { standingService.stateFor(userId) } returns activeState.copy(pendingRequest = null)

        mockMvc.perform(post(cancellationPath).with(user(userId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.state").value("ACTIVE"))
            .andExpect(jsonPath("$.pendingRequest").doesNotExist())

        verify(exactly = 1) { mandateService.cancelRequest(userId) }
    }

    @Test
    fun `cancel request - each refusal answers its status and code`() {
        listOf(
            Triple(DirectDebitMandateConflictException(DirectDebitMandateErrorCode.NO_PENDING_REQUEST, "x"), 409, "NO_PENDING_REQUEST"),
            Triple(DirectDebitMandateConflictException(DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS, "x"), 409, "SIGNATURE_ALREADY_IN_PROGRESS"),
            Triple(DirectDebitMandateNotCancelableException("not now"), 422, "MANDATE_NOT_CANCELABLE"),
            Triple(DirectDebitMandateUpstreamException("down"), 502, "QONTO_UNAVAILABLE"),
            Triple(QontoNotConfiguredException(), 503, "QONTO_NOT_CONFIGURED"),
            Triple(UserNotFoundException("no profile"), 404, null),
        ).forEach { (ex, expected, code) ->
            every { mandateService.cancelRequest(userId) } throws ex
            val result = mockMvc.perform(post(cancellationPath).with(user(userId.toString()).roles("ASSOCIATION")))
                .andExpect(status().`is`(expected))
            if (code != null) result.andExpect(jsonPath("$.code").value(code))
        }
        verify(exactly = 0) { standingService.stateFor(any()) }
    }

    // ── S6.2: resume ─────────────────────────────────────────────────────────────────────────────────────────────

    private val resumePath = "$basePath/signature/resume"

    @Test
    fun `resume - 401 without JWT, 403 for every other role`() {
        mockMvc.perform(post(resumePath)).andExpect(status().isUnauthorized)
        listOf("DONOR", "CURATOR", "ADMIN", "COMPLIANCE_OFFICER").forEach { role ->
            mockMvc.perform(post(resumePath).with(user(userId.toString()).roles(role))).andExpect(status().isForbidden)
        }
        verify(exactly = 0) { signatureService.resumeSignature(any()) }
    }

    @Test
    fun `resume - 200 with the pending link of the connected user's association, no body needed`() {
        every { signatureService.resumeSignature(userId) } returns DirectDebitMandateSignatureLink("https://pay.qonto.com/mandates/m-1")

        mockMvc.perform(post(resumePath).with(user(userId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.signUrl").value("https://pay.qonto.com/mandates/m-1"))
    }

    @Test
    fun `resume - each refusal answers its status and code`() {
        listOf(
            Triple(DirectDebitMandateConflictException(DirectDebitMandateErrorCode.SIGNATURE_LINK_EXPIRED, "x"), 409, "SIGNATURE_LINK_EXPIRED"),
            Triple(DirectDebitMandateConflictException(DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS, "x"), 409, "SIGNATURE_ALREADY_IN_PROGRESS"),
            Triple(DirectDebitMandateConflictException(DirectDebitMandateErrorCode.MANDATE_ALREADY_ACTIVE, "x"), 409, "MANDATE_ALREADY_ACTIVE"),
            Triple(DirectDebitMandateUpstreamException("down"), 502, "QONTO_UNAVAILABLE"),
            Triple(QontoNotConfiguredException(), 503, "QONTO_NOT_CONFIGURED"),
            Triple(UserNotFoundException("no profile"), 404, null),
        ).forEach { (ex, expected, code) ->
            every { signatureService.resumeSignature(userId) } throws ex
            val result = mockMvc.perform(post(resumePath).with(user(userId.toString()).roles("ASSOCIATION")))
                .andExpect(status().`is`(expected))
            if (code != null) result.andExpect(jsonPath("$.code").value(code))
        }
    }
}
