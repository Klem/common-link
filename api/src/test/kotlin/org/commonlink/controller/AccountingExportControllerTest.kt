package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.slot
import org.commonlink.entity.AccountingExportOperationType
import org.commonlink.entity.AccountingExportPeriod
import org.commonlink.entity.ExportFileType
import org.commonlink.exception.AccountingExportErrorCode
import org.commonlink.exception.AccountingExportException
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AccountingExportHistoryRow
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.accounting.AccountingExportFile
import org.commonlink.service.accounting.AccountingExportPreview
import org.commonlink.service.accounting.AccountingExportRequest
import org.commonlink.service.accounting.AccountingExportService
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@WebMvcTest(AccountingExportController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!",
])
class AccountingExportControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var service: AccountingExportService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val base = "/api/association/accounting/exports"
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val exportId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val profileId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val campaignId = UUID.fromString("00000000-0000-0000-0000-000000000004")

    private fun asAssociation() = user(userId.toString()).roles("ASSOCIATION")

    private val body = """
        {"format":"$profileId","type":"BOTH","period":"CUSTOM","from":"2026-09-01","to":"2026-11-25",
         "campaignId":"$campaignId","withProofs":true,"baseline":false}
    """.trimIndent()

    private val file = AccountingExportFile(exportId, 12, "école-2026-11.csv", "text/csv;charset=UTF-8", byteArrayOf(1, 2, 3))

    // ── Role gating ──────────────────────────────────────────────────────

    @Test
    fun `401 without JWT`() {
        mockMvc.perform(get(base)).andExpect(status().isUnauthorized)
        mockMvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized)
        mockMvc.perform(get("$base/$exportId/file")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("$base/preview?format=basicompta&type=BOTH&period=ALL")).andExpect(status().isUnauthorized)
    }

    @Test
    fun `403 for a donor or a curator`() {
        mockMvc.perform(get(base).with(user("d").roles("DONOR"))).andExpect(status().isForbidden)
        mockMvc.perform(post(base).with(user("c").roles("CURATOR")).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden)
        mockMvc.perform(get("$base/$exportId/file").with(user("d").roles("DONOR"))).andExpect(status().isForbidden)
    }

    // ── Export ───────────────────────────────────────────────────────────

    @Test
    fun `export returns the file as an attachment with its UTF-8 name, id and count headers`() {
        val request = slot<AccountingExportRequest>()
        every { service.export(userId, capture(request)) } returns file

        mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk)
            .andExpect(content().bytes(byteArrayOf(1, 2, 3)))
            .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
            .andExpect(header().string("Content-Disposition", containsString("attachment")))
            .andExpect(header().string("Content-Disposition", containsString("filename*=UTF-8''%C3%A9cole-2026-11.csv")))
            .andExpect(header().string("X-Export-Id", exportId.toString()))
            .andExpect(header().string("X-Operation-Count", "12"))

        assertEquals(
            AccountingExportRequest(
                profileId.toString(), AccountingExportOperationType.BOTH, campaignId, AccountingExportPeriod.CUSTOM,
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 25), withProofs = true, baseline = false,
            ),
            request.captured,
        )
    }

    @Test
    fun `optional body fields default to no campaign, no proofs, no baseline`() {
        val request = slot<AccountingExportRequest>()
        every { service.export(userId, capture(request)) } returns file

        mockMvc.perform(
            post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON)
                .content("""{"format":"basicompta","type":"IN","period":"SINCE"}"""),
        ).andExpect(status().isOk)

        assertNull(request.captured.campaignId)
        assertEquals(false, request.captured.withProofs)
        assertEquals(false, request.captured.baseline)
    }

    @Test
    fun `malformed body is a 400`() {
        listOf(
            """{"type":"BOTH","period":"ALL"}""",
            """{"format":"basicompta","type":"SOME","period":"ALL"}""",
            """{"format":"basicompta","type":"BOTH","period":"LAST_YEAR"}""",
            """{"format":"basicompta","type":"BOTH","period":"CUSTOM","from":"01/09/2026","to":"2026-11-25"}""",
            """{"format":"basicompta","type":"BOTH","period":"ALL","campaignId":"nope"}""",
        ).forEach { json ->
            mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest)
        }
    }

    @Test
    fun `refusals carry their status and code`() {
        every { service.export(userId, any()) } throws
            AccountingExportException(AccountingExportErrorCode.EXPORT_BASELINE_NOT_ALLOWED, "refused")
        mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.code").value("EXPORT_BASELINE_NOT_ALLOWED"))

        every { service.export(userId, any()) } throws
            AccountingExportException(AccountingExportErrorCode.EXPORT_NO_OPERATIONS, "none")
        mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.code").value("EXPORT_NO_OPERATIONS"))

        every { service.export(userId, any()) } throws
            AccountingExportException(AccountingExportErrorCode.EXPORT_FORMAT_NOT_IMPLEMENTED, "later")
        mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isNotImplemented)
            .andExpect(jsonPath("$.code").value("EXPORT_FORMAT_NOT_IMPLEMENTED"))

        every { service.export(userId, any()) } throws NotFoundException("Export profile not found")
        mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isNotFound)

        every { service.export(userId, any()) } throws IllegalArgumentException("Invalid UUID string: excel")
        mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest)
    }

    // ── Preview ──────────────────────────────────────────────────────────

    @Test
    fun `preview parses the same settings from the query`() {
        val request = slot<AccountingExportRequest>()
        every { service.preview(userId, capture(request)) } returns AccountingExportPreview(899, 2)

        mockMvc.perform(
            get("$base/preview").with(asAssociation())
                .param("format", "basicompta").param("type", "OUT").param("period", "SINCE").param("baseline", "true"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.count").value(899))
            .andExpect(jsonPath("$.fileCount").value(2))

        assertEquals(
            AccountingExportRequest("basicompta", AccountingExportOperationType.OUT, null, AccountingExportPeriod.SINCE, null, null, false, true),
            request.captured,
        )
    }

    @Test
    fun `preview without a required parameter or with an unknown value is a 400`() {
        mockMvc.perform(get("$base/preview").with(asAssociation()).param("type", "BOTH").param("period", "ALL"))
            .andExpect(status().isBadRequest)
        mockMvc.perform(get("$base/preview").with(asAssociation()).param("format", "basicompta").param("type", "x").param("period", "ALL"))
            .andExpect(status().isBadRequest)
        mockMvc.perform(
            get("$base/preview").with(asAssociation()).param("format", "basicompta").param("type", "BOTH")
                .param("period", "CUSTOM").param("from", "2026-13-01"),
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `preview refusal carries its code`() {
        every { service.preview(userId, any()) } throws
            AccountingExportException(AccountingExportErrorCode.EXPORT_PERIOD_DATES_REQUIRED, "dates")
        mockMvc.perform(get("$base/preview").with(asAssociation()).param("format", "basicompta").param("type", "BOTH").param("period", "CUSTOM"))
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.code").value("EXPORT_PERIOD_DATES_REQUIRED"))
    }

    // ── History and re-download ──────────────────────────────────────────

    @Test
    fun `history lists the exports without content`() {
        every { service.history(userId) } returns listOf(
            AccountingExportHistoryRow(
                exportId, Instant.parse("2026-11-04T08:12:00Z"), "Cabinet Morel", ExportFileType.CSV,
                AccountingExportOperationType.OUT, campaignId, "Classe verte", AccountingExportPeriod.LAST_MONTH,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), true, false, 21, "cabinet-morel-2026-11.zip", 2048,
            ),
        )

        mockMvc.perform(get(base).with(asAssociation()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].id").value(exportId.toString()))
            .andExpect(jsonPath("$[0].createdAt").value("2026-11-04T08:12:00Z"))
            .andExpect(jsonPath("$[0].formatName").value("Cabinet Morel"))
            .andExpect(jsonPath("$[0].fileType").value("CSV"))
            .andExpect(jsonPath("$[0].operationType").value("OUT"))
            .andExpect(jsonPath("$[0].campaignId").value(campaignId.toString()))
            .andExpect(jsonPath("$[0].campaignName").value("Classe verte"))
            .andExpect(jsonPath("$[0].period").value("LAST_MONTH"))
            .andExpect(jsonPath("$[0].from").value("2026-10-01"))
            .andExpect(jsonPath("$[0].to").value("2026-10-31"))
            .andExpect(jsonPath("$[0].withProofs").value(true))
            .andExpect(jsonPath("$[0].baseline").value(false))
            .andExpect(jsonPath("$[0].operationCount").value(21))
            .andExpect(jsonPath("$[0].fileName").value("cabinet-morel-2026-11.zip"))
            .andExpect(jsonPath("$[0].sizeBytes").value(2048))
            .andExpect(jsonPath("$[0].content").doesNotExist())
    }

    @Test
    fun `re-download returns the stored bytes with the same headers, 404 for another association`() {
        every { service.file(userId, exportId) } returns file
        mockMvc.perform(get("$base/$exportId/file").with(asAssociation()))
            .andExpect(status().isOk)
            .andExpect(content().bytes(byteArrayOf(1, 2, 3)))
            .andExpect(header().string("Content-Disposition", containsString("attachment")))
            .andExpect(header().string("X-Export-Id", exportId.toString()))
            .andExpect(header().string("X-Operation-Count", "12"))

        val other = UUID.randomUUID()
        every { service.file(userId, other) } throws NotFoundException("Accounting export not found")
        mockMvc.perform(get("$base/$other/file").with(asAssociation())).andExpect(status().isNotFound)
        mockMvc.perform(get("$base/not-a-uuid/file").with(asAssociation())).andExpect(status().isBadRequest)
    }
}
