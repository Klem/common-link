package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.commonlink.dto.DirectDebitMandatePdfDownload
import org.commonlink.exception.ConflictException
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateErrorCode
import org.commonlink.exception.DirectDebitMandateInvalidException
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
import org.commonlink.service.DirectDebitMandateSignatureService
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
import java.util.UUID

/**
 * [DirectDebitMandateController]: ASSOCIATION only, the connected user's id and the client IP passed on, the body
 * forwarded as typed (rules checked by the service), and each refusal answered with its status and `code`; the stored
 * PDF of the signed mandate served as an attachment, 404 `NO_ACTIVE_MANDATE` without one.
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
        verify(exactly = 0) { documentService.activePdf(any()) }
    }

    @Test
    fun `pdf - the stored PDF of the connected user's association, as an attachment`() {
        val bytes = byteArrayOf(37, 80, 68, 70)
        every { documentService.activePdf(userId) } returns DirectDebitMandatePdfDownload("mandat-prelevement-RUM-1.pdf", bytes)

        mockMvc.perform(get(pdfPath).with(user(userId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isOk)
            .andExpect(content().contentType(MediaType.APPLICATION_PDF))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"mandat-prelevement-RUM-1.pdf\""))
            .andExpect(content().bytes(bytes))
    }

    @Test
    fun `pdf - no signed mandate is 404 NO_ACTIVE_MANDATE, no profile a plain 404`() {
        every { documentService.activePdf(userId) } throws DirectDebitMandateNotFoundException("No signed direct debit mandate")
        mockMvc.perform(get(pdfPath).with(user(userId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("NO_ACTIVE_MANDATE"))

        every { documentService.activePdf(userId) } throws NotFoundException("Association profile not found")
        mockMvc.perform(get(pdfPath).with(user(userId.toString()).roles("ASSOCIATION"))).andExpect(status().isNotFound)
    }
}
