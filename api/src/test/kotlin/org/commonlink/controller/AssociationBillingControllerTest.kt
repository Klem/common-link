package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.commonlink.dto.AssociationBillingSummaryDto
import org.commonlink.dto.AssociationInvoiceDetailDto
import org.commonlink.dto.AssociationInvoiceSort
import org.commonlink.dto.AssociationInvoiceSummaryDto
import org.commonlink.dto.AssociationInvoiceTransferDto
import org.commonlink.dto.BillingInvoiceDisplayStatus
import org.commonlink.dto.BillingInvoicePdfDownload
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.AssociationBillingService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * [AssociationBillingController]: ASSOCIATION only on every endpoint, the connected user's id passed on, the sort
 * whitelist (400 for anything else, defaults period desc), 404 for an invoice not seen or without PDF, the PDF as an
 * attachment under its stored name, and the JSON field names the front reads.
 */
@WebMvcTest(AssociationBillingController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!",
])
class AssociationBillingControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var billingService: AssociationBillingService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val userId = UUID.fromString("00000000-0000-0000-0000-00000000b111")
    private val invoiceId = UUID.fromString("00000000-0000-0000-0000-00000000b222")
    private val base = "/api/association/billing"

    private fun MockHttpServletRequestBuilder.asRole(role: String = "ASSOCIATION") = with(user(userId.toString()).roles(role))

    private val row = AssociationInvoiceSummaryDto(
        id = invoiceId, number = "F-2027-001", periodMonth = "2026-12", totalAmount = BigDecimal("9.60"),
        displayStatus = BillingInvoiceDisplayStatus.DEBIT_SCHEDULED, displayDate = LocalDate.of(2027, 1, 15), pdfAvailable = true,
    )

    @Test
    fun `401 without JWT, 403 for every other role, on every endpoint`() {
        listOf("$base/invoices", "$base/invoices/$invoiceId", "$base/invoices/$invoiceId/pdf", "$base/summary").forEach { path ->
            mockMvc.perform(get(path)).andExpect(status().isUnauthorized)
            listOf("DONOR", "CURATOR", "ADMIN", "COMPLIANCE_OFFICER").forEach { role ->
                mockMvc.perform(get(path).asRole(role)).andExpect(status().isForbidden)
            }
        }
        verify(exactly = 0) { billingService.listInvoices(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { billingService.invoice(any(), any()) }
        verify(exactly = 0) { billingService.invoicePdf(any(), any()) }
        verify(exactly = 0) { billingService.summary(any()) }
    }

    @Test
    fun `list - defaults period desc page 0 size 20, page fields and row fields`() {
        every { billingService.listInvoices(userId, AssociationInvoiceSort.PERIOD, Sort.Direction.DESC, 0, 20) } returns
            PageImpl(listOf(row), PageRequest.of(0, 20), 1)

        mockMvc.perform(get("$base/invoices").asRole())
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.number").value(0))
            .andExpect(jsonPath("$.content[0].id").value(invoiceId.toString()))
            .andExpect(jsonPath("$.content[0].number").value("F-2027-001"))
            .andExpect(jsonPath("$.content[0].periodMonth").value("2026-12"))
            .andExpect(jsonPath("$.content[0].totalAmount").value(9.6))
            .andExpect(jsonPath("$.content[0].displayStatus").value("DEBIT_SCHEDULED"))
            .andExpect(jsonPath("$.content[0].displayDate").value("2027-01-15"))
            .andExpect(jsonPath("$.content[0].pdfAvailable").value(true))
    }

    @Test
    fun `list - sort and direction parsed case-insensitively`() {
        every { billingService.listInvoices(userId, AssociationInvoiceSort.AMOUNT, Sort.Direction.ASC, 2, 10) } returns
            PageImpl(emptyList(), PageRequest.of(2, 10), 0)

        mockMvc.perform(get("$base/invoices?sort=Amount&direction=ASC&page=2&size=10").asRole()).andExpect(status().isOk)
        verify { billingService.listInvoices(userId, AssociationInvoiceSort.AMOUNT, Sort.Direction.ASC, 2, 10) }
    }

    @Test
    fun `list - 400 for an unknown sort or direction, or a page out of range`() {
        mockMvc.perform(get("$base/invoices?sort=status").asRole()).andExpect(status().isBadRequest)
        mockMvc.perform(get("$base/invoices?direction=up").asRole()).andExpect(status().isBadRequest)
        verify(exactly = 0) { billingService.listInvoices(any(), any(), any(), any(), any()) }
        every { billingService.listInvoices(userId, any(), any(), 0, 500) } throws IllegalArgumentException("size must be between 1 and 100")
        mockMvc.perform(get("$base/invoices?size=500").asRole()).andExpect(status().isBadRequest)
    }

    @Test
    fun `detail - 200 with lines and transfer, 404 for an invoice not seen, 400 for a malformed id`() {
        every { billingService.invoice(userId, invoiceId) } returns AssociationInvoiceDetailDto(
            id = invoiceId, number = "F-2027-001", periodMonth = "2026-12",
            displayStatus = BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER, displayDate = null, pdfAvailable = true,
            feeRate = BigDecimal("0.0800"), vatRate = BigDecimal("0.2000"), baseAmount = BigDecimal("100.00"),
            netAmount = BigDecimal("8.00"), vatAmount = BigDecimal("1.60"), totalAmount = BigDecimal("9.60"),
            lines = emptyList(),
            transfer = AssociationInvoiceTransferDto("CommonLink", "FR7616958000010000000000000", "QNTOFRP1XXX", "F-2027-001"),
        )
        mockMvc.perform(get("$base/invoices/$invoiceId").asRole())
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.displayStatus").value("TO_PAY_BY_TRANSFER"))
            .andExpect(jsonPath("$.transfer.beneficiary").value("CommonLink"))
            .andExpect(jsonPath("$.transfer.reference").value("F-2027-001"))
            .andExpect(jsonPath("$.lines").isArray)

        val other = UUID.randomUUID()
        every { billingService.invoice(userId, other) } throws NotFoundException("Invoice not found")
        mockMvc.perform(get("$base/invoices/$other").asRole()).andExpect(status().isNotFound)
        mockMvc.perform(get("$base/invoices/not-a-uuid").asRole()).andExpect(status().isBadRequest)
    }

    @Test
    fun `pdf - stored PDF as an attachment under its stored name, 404 without one`() {
        val bytes = byteArrayOf(37, 80, 68, 70)
        every { billingService.invoicePdf(userId, invoiceId) } returns BillingInvoicePdfDownload("facture-F-2027-001.pdf", bytes)

        mockMvc.perform(get("$base/invoices/$invoiceId/pdf").asRole())
            .andExpect(status().isOk)
            .andExpect(content().contentType(MediaType.APPLICATION_PDF))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"facture-F-2027-001.pdf\""))
            .andExpect(content().bytes(bytes))

        val other = UUID.randomUUID()
        every { billingService.invoicePdf(userId, other) } throws NotFoundException("Invoice PDF not found")
        mockMvc.perform(get("$base/invoices/$other/pdf").asRole()).andExpect(status().isNotFound)
    }

    @Test
    fun `summary - 200 with its fields, null estimate and debit date kept`() {
        every { billingService.summary(userId) } returns AssociationBillingSummaryDto(
            estimate = null, period = "2027-01", nextInvoiceDate = LocalDate.of(2027, 2, 1), nextDebitDate = null,
            hasInvoiceToPayByTransfer = true,
        )
        mockMvc.perform(get("$base/summary").asRole())
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.period").value("2027-01"))
            .andExpect(jsonPath("$.nextInvoiceDate").value("2027-02-01"))
            .andExpect(jsonPath("$.hasInvoiceToPayByTransfer").value(true))

        every { billingService.summary(userId) } throws NotFoundException("Association profile not found")
        mockMvc.perform(get("$base/summary").asRole()).andExpect(status().isNotFound)
    }
}
