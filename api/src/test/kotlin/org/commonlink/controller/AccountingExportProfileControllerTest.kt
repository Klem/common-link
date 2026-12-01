package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.AccountingExportProfile
import org.commonlink.entity.ExportField
import org.commonlink.entity.ExportFileType
import org.commonlink.entity.ExportProfileColumn
import org.commonlink.exception.ExportProfileConflictException
import org.commonlink.exception.ExportProfileErrorCode
import org.commonlink.exception.ExportProfileInvalidException
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.accounting.AccountingExportProfileService
import org.commonlink.service.accounting.ExportProfileDraft
import org.commonlink.service.accounting.ExportProfileDraftColumn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.UUID

@WebMvcTest(AccountingExportProfileController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!",
])
class AccountingExportProfileControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var service: AccountingExportProfileService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val base = "/api/association/accounting/export-profiles"
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val profileId = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private fun asAssociation() = user(userId.toString()).roles("ASSOCIATION")

    private val profile = AccountingExportProfile(
        id = profileId,
        associationId = UUID.fromString("00000000-0000-0000-0000-000000000003"),
        name = "Cabinet Morel",
        fileType = ExportFileType.CSV,
        separator = ";",
        columns = listOf(ExportProfileColumn(ExportField.date, "Date"), ExportProfileColumn(ExportField.accountLabel, "Libellé du compte")),
        createdAt = Instant.parse("2026-11-20T08:00:00Z"),
        updatedAt = Instant.parse("2026-11-21T09:30:00Z"),
    ).apply { version = 4 }

    private val body = """
        {"name":"Cabinet Morel","fileType":"CSV","separator":";",
         "columns":[{"field":"date","header":"Date"},{"field":"accountLabel","header":"Libellé du compte"}]}
    """.trimIndent()

    /** [body] as a PUT sends it: with the version read. */
    private val putBody = body.removeSuffix("}") + ""","version":4}"""

    // ── Role gating ──────────────────────────────────────────────────────

    @Test
    fun `401 without JWT`() {
        mockMvc.perform(get(base)).andExpect(status().isUnauthorized)
        mockMvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(delete("$base/$profileId")).andExpect(status().isUnauthorized)
    }

    @Test
    fun `403 for a donor or a curator`() {
        mockMvc.perform(get(base).with(user("d").roles("DONOR"))).andExpect(status().isForbidden)
        mockMvc.perform(
            put("$base/$profileId").with(user("c").roles("CURATOR")).contentType(MediaType.APPLICATION_JSON).content(body),
        ).andExpect(status().isForbidden)
        mockMvc.perform(delete("$base/$profileId").with(user("d").roles("DONOR"))).andExpect(status().isForbidden)
    }

    // ── CRUD ─────────────────────────────────────────────────────────────

    @Test
    fun `list returns the profiles with camelCase field keys`() {
        every { service.list(userId) } returns listOf(profile)

        mockMvc.perform(get(base).with(asAssociation()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].id").value(profileId.toString()))
            .andExpect(jsonPath("$[0].name").value("Cabinet Morel"))
            .andExpect(jsonPath("$[0].fileType").value("CSV"))
            .andExpect(jsonPath("$[0].separator").value(";"))
            .andExpect(jsonPath("$[0].columns[1].field").value("accountLabel"))
            .andExpect(jsonPath("$[0].columns[1].header").value("Libellé du compte"))
            .andExpect(jsonPath("$[0].createdAt").value("2026-11-20T08:00:00Z"))
            .andExpect(jsonPath("$[0].updatedAt").value("2026-11-21T09:30:00Z"))
            .andExpect(jsonPath("$[0].version").value(4))
    }

    @Test
    fun `create returns 201 and passes the parsed draft`() {
        val draft = slot<ExportProfileDraft>()
        every { service.create(userId, capture(draft)) } returns profile

        mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.id").value(profileId.toString()))

        assertEquals(
            ExportProfileDraft(
                "Cabinet Morel", ExportFileType.CSV, ";",
                listOf(ExportProfileDraftColumn(ExportField.date, "Date"), ExportProfileDraftColumn(ExportField.accountLabel, "Libellé du compte")),
            ),
            draft.captured,
        )
    }

    @Test
    fun `missing name, separator and header reach the service as null (422 there, not 400)`() {
        val draft = slot<ExportProfileDraft>()
        every { service.create(userId, capture(draft)) } throws
            ExportProfileInvalidException(ExportProfileErrorCode.EXPORT_PROFILE_NAME_REQUIRED, "Name is required")

        mockMvc.perform(
            post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON)
                .content("""{"fileType":"XLSX","columns":[{"field":"who"}]}"""),
        )
            .andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.code").value("EXPORT_PROFILE_NAME_REQUIRED"))

        assertEquals(ExportProfileDraft(null, ExportFileType.XLSX, null, listOf(ExportProfileDraftColumn(ExportField.who, null))), draft.captured)
    }

    @Test
    fun `update passes the version read and returns 200 with the new one`() {
        every { service.update(userId, profileId, 4, any()) } returns profile

        mockMvc.perform(put("$base/$profileId").with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(putBody))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value("Cabinet Morel"))
            .andExpect(jsonPath("$.version").value(4))
    }

    @Test
    fun `update without version is 400 and never reaches the service`() {
        mockMvc.perform(put("$base/$profileId").with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest)
        verify(exactly = 0) { service.update(any(), any(), any(), any()) }
    }

    @Test
    fun `a format modified elsewhere is 409 EXPORT_PROFILE_CONFLICT`() {
        every { service.update(userId, profileId, 4, any()) } throws ExportProfileConflictException("stale")

        mockMvc.perform(put("$base/$profileId").with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(putBody))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("EXPORT_PROFILE_CONFLICT"))
    }

    @Test
    fun `delete returns 204`() {
        every { service.delete(userId, profileId) } returns Unit

        mockMvc.perform(delete("$base/$profileId").with(asAssociation())).andExpect(status().isNoContent)

        verify { service.delete(userId, profileId) }
    }

    // ── Errors ───────────────────────────────────────────────────────────

    @Test
    fun `another association's profile is 404 on update and delete`() {
        every { service.update(userId, profileId, 4, any()) } throws NotFoundException("Export profile not found")
        every { service.delete(userId, profileId) } throws NotFoundException("Export profile not found")

        mockMvc.perform(put("$base/$profileId").with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(putBody))
            .andExpect(status().isNotFound)
        mockMvc.perform(delete("$base/$profileId").with(asAssociation())).andExpect(status().isNotFound)
    }

    @Test
    fun `each validation rule answers 422 with its own code`() {
        ExportProfileErrorCode.entries.forEach { code ->
            every { service.create(userId, any()) } throws ExportProfileInvalidException(code, "refused")
            every { service.update(userId, profileId, 4, any()) } throws ExportProfileInvalidException(code, "refused")

            mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableContent)
                .andExpect(jsonPath("$.code").value(code.name))
            mockMvc.perform(put("$base/$profileId").with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(putBody))
                .andExpect(status().isUnprocessableContent)
                .andExpect(jsonPath("$.code").value(code.name))
        }
    }

    @Test
    fun `unparseable bodies are 400 and never reach the service`() {
        listOf(
            "{not json",
            """{"name":"A","fileType":"PDF","columns":[{"field":"date","header":"Date"}]}""",
            """{"name":"A","fileType":"xlsx","columns":[{"field":"date","header":"Date"}]}""",
            """{"name":"A","fileType":"XLSX","columns":[{"field":"unknown","header":"Date"}]}""",
            """{"name":"A","fileType":"XLSX","columns":[{"field":"DATE","header":"Date"}]}""",
            """{"name":"A","columns":[{"field":"date","header":"Date"}]}""",
            """{"name":"A","fileType":"XLSX","columns":[{"header":"Date"}]}""",
            """{"name":"A","fileType":"XLSX","columns":[null]}""",
        ).forEach { json ->
            mockMvc.perform(post(base).with(asAssociation()).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest)
        }
        mockMvc.perform(delete("$base/not-a-uuid").with(asAssociation())).andExpect(status().isBadRequest)
        verify(exactly = 0) { service.create(any(), any()) }
    }
}
