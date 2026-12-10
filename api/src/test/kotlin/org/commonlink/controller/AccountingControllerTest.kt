package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.AccountingCategory
import org.commonlink.entity.AccountingOperationKind
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UnprocessableEntityException
import org.commonlink.repository.AccountingExportSummary
import org.commonlink.repository.PayoutProofSummary
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.accounting.AccountingCategoryResolver
import org.commonlink.service.accounting.AccountingChartBar
import org.commonlink.service.accounting.AccountingChartScale
import org.commonlink.service.accounting.AccountingDirectionFilter
import org.commonlink.service.accounting.AccountingEntries
import org.commonlink.service.accounting.AccountingEntriesQuery
import org.commonlink.service.accounting.AccountingOperation
import org.commonlink.service.accounting.AccountingOperationService
import org.commonlink.service.accounting.AccountingSortKey
import org.commonlink.service.accounting.AccountingSummary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@WebMvcTest(AccountingController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!",
])
class AccountingControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var service: AccountingOperationService
    @MockkBean private lateinit var categoryResolver: AccountingCategoryResolver
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val campaignId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val payoutId = UUID.fromString("00000000-0000-0000-0000-000000000003")

    private fun asAssociation() = user(userId.toString()).roles("ASSOCIATION")

    private val operation = AccountingOperation(
        kind = AccountingOperationKind.PAYOUT,
        id = payoutId,
        publicRef = null,
        confirmedAt = Instant.parse("2026-11-03T23:30:00Z"),
        date = LocalDate.of(2026, 11, 4),
        paymentDate = LocalDate.of(2026, 11, 4),
        label = "Fournitures",
        who = "Papeterie",
        receipt = null,
        campaignId = campaignId,
        campaignName = "Classe verte",
        ledgerCode = "606",
        accountLabel = "Achats non stockés de matière et fournitures",
        category = "Matières / fournitures",
        amount = BigDecimal("12.50"),
        proof = PayoutProofSummary(payoutId, null, "FAC-1", "f.pdf"),
        isNew = true,
    )

    // ── Role gating ──────────────────────────────────────────────────────

    @Test
    fun `401 without JWT`() {
        mockMvc.perform(get("/api/association/accounting/summary")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/association/accounting/entries")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/association/accounting/chart")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/association/accounting/categories")).andExpect(status().isUnauthorized)
    }

    // ── Categories ───────────────────────────────────────────────────────

    @Test
    fun `categories are reserved to associations`() {
        mockMvc.perform(get("/api/association/accounting/categories").with(user("d").roles("DONOR")))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `categories expose the accounts in resolver order, category falling back to the official label`() {
        every { categoryResolver.categories() } returns listOf(
            AccountingCategory("60", "Achats (sauf 603)", null, "PCG art. 1121-1"),
            AccountingCategory("606", "Achats non stockés de matière et fournitures", "Matières / fournitures", "PCG art. 1121-1"),
        )

        mockMvc.perform(get("/api/association/accounting/categories").with(asAssociation()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].code").value("60"))
            .andExpect(jsonPath("$[0].officialLabel").value("Achats (sauf 603)"))
            .andExpect(jsonPath("$[0].category").value("Achats (sauf 603)"))
            .andExpect(jsonPath("$[1].code").value("606"))
            .andExpect(jsonPath("$[1].category").value("Matières / fournitures"))
            .andExpect(jsonPath("$[1].source").doesNotExist())
    }

    @Test
    fun `403 for a donor or a curator`() {
        mockMvc.perform(get("/api/association/accounting/summary").with(user("d").roles("DONOR")))
            .andExpect(status().isForbidden)
        mockMvc.perform(get("/api/association/accounting/entries").with(user("c").roles("CURATOR")))
            .andExpect(status().isForbidden)
    }

    // ── Summary ──────────────────────────────────────────────────────────

    @Test
    fun `summary exposes the counters and the BasiCompta file size`() {
        every { service.summary(userId) } returns AccountingSummary(
            newIn = 3, newOut = 2,
            lastBaselineExport = AccountingExportSummary(
                payoutId, Instant.parse("2026-11-20T08:00:00Z"), 12, "BasiCompta", "basicompta-2026-11-20.xlsx",
            ),
            hasExports = true, totalCount = 40, firstOperationDate = LocalDate.of(2026, 1, 5),
            firstOperationDateByCampaign = mapOf(payoutId to LocalDate.of(2026, 3, 2)), basicomptaRowsPerFile = 898,
        )

        mockMvc.perform(get("/api/association/accounting/summary").with(asAssociation()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.newCount").value(5))
            .andExpect(jsonPath("$.newIn").value(3))
            .andExpect(jsonPath("$.newOut").value(2))
            .andExpect(jsonPath("$.lastBaselineExport.operationCount").value(12))
            .andExpect(jsonPath("$.lastBaselineExport.formatName").value("BasiCompta"))
            .andExpect(jsonPath("$.lastBaselineExport.fileName").value("basicompta-2026-11-20.xlsx"))
            .andExpect(jsonPath("$.hasExports").value(true))
            .andExpect(jsonPath("$.totalCount").value(40))
            .andExpect(jsonPath("$.firstOperationDate").value("2026-01-05"))
            .andExpect(jsonPath("$.firstOperationDateByCampaign['$payoutId']").value("2026-03-02"))
            .andExpect(jsonPath("$.basicomptaRowsPerFile").value(898))
    }

    // ── Entries ──────────────────────────────────────────────────────────

    @Test
    fun `entries maps the parameters and the JSON keys`() {
        val query = slot<AccountingEntriesQuery>()
        every { service.entries(userId, capture(query)) } returns AccountingEntries(listOf(operation), 1, 7, 4, 3)

        mockMvc.perform(
            get("/api/association/accounting/entries").with(asAssociation())
                .param("campaignId", campaignId.toString())
                .param("from", "2026-11-01").param("to", "2026-11-30")
                .param("type", "OUT").param("q", "fac")
                .param("sort", "amount").param("direction", "asc")
                .param("offset", "20").param("limit", "100"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.counts.ALL").value(7))
            .andExpect(jsonPath("$.counts.IN").value(4))
            .andExpect(jsonPath("$.counts.OUT").value(3))
            .andExpect(jsonPath("$.counts.all").doesNotExist())
            .andExpect(jsonPath("$.items[0].kind").value("PAYOUT"))
            .andExpect(jsonPath("$.items[0].direction").value("OUT"))
            .andExpect(jsonPath("$.items[0].id").value(payoutId.toString()))
            .andExpect(jsonPath("$.items[0].date").value("2026-11-04"))
            .andExpect(jsonPath("$.items[0].code").value("606"))
            .andExpect(jsonPath("$.items[0].category").value("Matières / fournitures"))
            .andExpect(jsonPath("$.items[0].amount").value(12.5))
            .andExpect(jsonPath("$.items[0].proof.reference").value("FAC-1"))
            .andExpect(jsonPath("$.items[0].proof.hasFile").value(true))
            .andExpect(jsonPath("$.items[0].isNew").value(true))
            .andExpect(jsonPath("$.items[0].new").doesNotExist())

        with(query.captured) {
            assertEquals(this@AccountingControllerTest.campaignId, campaignId)
            assertEquals(LocalDate.of(2026, 11, 1), from)
            assertEquals(LocalDate.of(2026, 11, 30), to)
            assertEquals(AccountingDirectionFilter.OUT, direction)
            assertEquals("fac", this.query)
            assertEquals(AccountingSortKey.AMOUNT, sort)
            assertEquals(false, descending)
            assertEquals(20, offset)
            assertEquals(100, limit)
        }
    }

    @Test
    fun `entries defaults`() {
        val query = slot<AccountingEntriesQuery>()
        every { service.entries(userId, capture(query)) } returns AccountingEntries(emptyList(), 0, 0, 0, 0)

        mockMvc.perform(get("/api/association/accounting/entries").with(asAssociation())).andExpect(status().isOk)

        assertEquals(AccountingEntriesQuery(), query.captured)
        assertNull(query.captured.descending)
    }

    @Test
    fun `unparseable entries parameters are a 400`() {
        listOf(
            "type" to "BOTH", "sort" to "label", "direction" to "up", "direction" to "", "from" to "01/11/2026",
            "campaignId" to "not-a-uuid", "limit" to "ten",
        ).forEach { (name, value) ->
            mockMvc.perform(get("/api/association/accounting/entries").with(asAssociation()).param(name, value))
                .andExpect(status().isBadRequest)
        }
        verify(exactly = 0) { service.entries(any(), any()) }
    }

    @Test
    fun `the sort direction is read from direction, the former dir parameter is ignored`() {
        val query = slot<AccountingEntriesQuery>()
        every { service.entries(userId, capture(query)) } returns AccountingEntries(emptyList(), 0, 0, 0, 0)

        mockMvc.perform(
            get("/api/association/accounting/entries").with(asAssociation()).param("direction", "DESC").param("dir", "asc"),
        ).andExpect(status().isOk)

        assertEquals(true, query.captured.descending)
        assertEquals(AccountingDirectionFilter.ALL, query.captured.direction)
    }

    @Test
    fun `service paging errors are a 400, range errors a 422 and a foreign campaign a 404`() {
        every { service.entries(userId, match { it.limit == 101 }) } throws IllegalArgumentException("limit")
        every { service.entries(userId, match { it.from == LocalDate.of(2026, 12, 1) }) } throws UnprocessableEntityException("from")
        every { service.entries(userId, match { it.campaignId == campaignId }) } throws NotFoundException("Campaign not found")

        mockMvc.perform(get("/api/association/accounting/entries").with(asAssociation()).param("limit", "101"))
            .andExpect(status().isBadRequest)
        mockMvc.perform(
            get("/api/association/accounting/entries").with(asAssociation()).param("from", "2026-12-01").param("to", "2026-11-01"),
        ).andExpect(status().isUnprocessableContent)
        mockMvc.perform(get("/api/association/accounting/entries").with(asAssociation()).param("campaignId", campaignId.toString()))
            .andExpect(status().isNotFound)
    }

    // ── Chart ────────────────────────────────────────────────────────────

    @Test
    fun `chart returns bars with in and out keys`() {
        every {
            service.chart(userId, null, AccountingChartScale.WEEK, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 8))
        } returns listOf(AccountingChartBar(LocalDate.of(2026, 11, 2), BigDecimal("20.00"), BigDecimal("7.50")))

        mockMvc.perform(
            get("/api/association/accounting/chart").with(asAssociation())
                .param("scale", "week").param("from", "2026-11-02").param("to", "2026-11-08"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.bars[0].start").value("2026-11-02"))
            .andExpect(jsonPath("$.bars[0].in").value(20.0))
            .andExpect(jsonPath("$.bars[0].out").value(7.5))
            .andExpect(jsonPath("$.bars[0].inAmount").doesNotExist())
    }

    @Test
    fun `chart requires a known scale and both dates`() {
        mockMvc.perform(
            get("/api/association/accounting/chart").with(asAssociation())
                .param("scale", "day").param("from", "2026-11-02").param("to", "2026-11-08"),
        ).andExpect(status().isBadRequest)
        mockMvc.perform(
            get("/api/association/accounting/chart").with(asAssociation()).param("scale", "week").param("from", "2026-11-02"),
        ).andExpect(status().isBadRequest)
        verify(exactly = 0) { service.chart(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `chart window errors are a 422`() {
        every { service.chart(userId, null, AccountingChartScale.YEAR, any(), any()) } throws
            UnprocessableEntityException("window")

        mockMvc.perform(
            get("/api/association/accounting/chart").with(asAssociation())
                .param("scale", "YEAR").param("from", "2020-01-01").param("to", "2026-12-31"),
        ).andExpect(status().isUnprocessableContent)
    }
}
