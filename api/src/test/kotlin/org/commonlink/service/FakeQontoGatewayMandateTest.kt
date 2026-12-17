package org.commonlink.service

import com.fasterxml.jackson.databind.ObjectMapper
import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoRequestRefusedException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Demo mode of the mandate calls ([FakeQontoGateway]): the same shapes and statuses as Qonto's documentation, a
 * signing link pointing to the dev endpoint of this API, a demo signature, and the 404 / 422 refusals Qonto answers.
 */
class FakeQontoGatewayMandateTest {

    private val mapper = ObjectMapper().findAndRegisterModules()
    private val gateway = FakeQontoGateway(
        QontoProperties(mock = true, redirectUri = "https://localhost:8080/api/public/qonto/callback"),
        mapper,
    ).also { it.clock = Clock.fixed(Instant.parse("2026-12-03T15:00:00.789Z"), ZoneOffset.UTC) }

    private val clientId by lazy { newClient() }

    private fun newClient() = gateway.createClient("at", QontoClientDraft("Les Restos", "contact@asso.example", null)).id

    @Test
    fun `demo organization - the expected one when configured, the fixed demo id otherwise`() {
        val expected = "cb47875a-9b12-416e-aa9a-265b9dfaeee7"
        val configured = FakeQontoGateway(QontoProperties(mock = true, expectedOrganizationId = expected), mapper)

        assertEquals(expected, configured.getOrganization("at").id)
        assertEquals(FakeQontoGateway.DEMO_ORGANIZATION_ID, gateway.getOrganization("at").id)
        assertEquals(FakeQontoGateway.DEMO_ORGANIZATION_LEGAL_NAME, gateway.getOrganization("at").legalName)
    }

    @Test
    fun `client created with the documented wrapper`() {
        val created = gateway.createClient("at", QontoClientDraft("Les Restos", "contact@asso.example", null))

        assertEquals(200, created.response.httpStatus)
        assertEquals(created.id, mapper.readTree(created.response.body).path("client").path("id").asText())
    }

    @Test
    fun `created mandate awaits its signature on the dev endpoint, 201, CLDEMO reference`() {
        val expectedClientId = clientId
        val result = gateway.createMandate("at", expectedClientId)

        assertEquals(201, result.response.httpStatus)
        with(result.mandate) {
            assertEquals("pending_signature", status)
            assertEquals(expectedClientId, clientId)
            assertTrue(uniqueMandateReference!!.matches(Regex("CLDEMO[0-9]{8}")))
            assertEquals("https://localhost:8080/api/public/dev/qonto/mandates/$id/sign", signUrl)
            assertNull(iban)
        }
        val json = mapper.readTree(result.response.body).path("direct_debit_mandate")
        assertEquals(result.mandate.id, json.path("id").asText())
        assertEquals(result.mandate.signUrl, json.path("sign_url").asText())
    }

    @Test
    fun `demo signature - approved with date and FR76 IBAN, no more signing link, then refused`() {
        val id = gateway.createMandate("at", clientId).mandate.id

        assertTrue(gateway.sign(id))
        val read = gateway.getMandate("at", id).mandate

        assertEquals("approved", read.status)
        assertEquals("2026-12-03T15:00:00Z", read.signatureDate)
        assertEquals(FakeQontoGateway.DEMO_IBAN, read.iban)
        assertTrue(read.iban!!.startsWith("FR76"))
        assertNull(read.signUrl)
        assertFalse(gateway.sign(id), "already signed")
        assertFalse(gateway.sign("unknown"))
    }

    @Test
    fun `list - the client's mandates on one page, none for another client`() {
        val first = gateway.createMandate("at", clientId).mandate.id
        val second = gateway.createMandate("at", clientId).mandate.id
        gateway.createMandate("at", newClient())

        val page = gateway.listMandates("at", clientId, 1)

        assertEquals(setOf(first, second), page.mandates.map { it.id }.toSet())
        assertNull(page.nextPage)
        assertEquals(2, mapper.readTree(page.response.body).path("direct_debit_mandates").size())
        assertTrue(gateway.listMandates("at", clientId, 2).mandates.isEmpty())
    }

    @Test
    fun `cancel - pending or signed canceled, a final one 422 mandate_not_cancelable with its body`() {
        val id = gateway.createMandate("at", clientId).mandate.id

        assertEquals(200, gateway.cancelMandate("at", id).httpStatus)
        assertEquals("canceled", gateway.getMandate("at", id).mandate.status)

        val ex = assertThrows<QontoRequestRefusedException> { gateway.cancelMandate("at", id) }
        assertEquals(422, ex.status)
        assertEquals("mandate_not_cancelable", ex.errorCode)
        assertTrue(ex.responseBody!!.contains("mandate_not_cancelable"))
    }

    @Test
    fun `mandate for an unknown client - 422 not_found and the client 404, as the sandbox for a deleted client`() {
        val mandate = assertThrows<QontoRequestRefusedException> { gateway.createMandate("at", "cl-deleted") }
        assertEquals(422, mandate.status)
        assertEquals("not_found", mandate.errorCode)

        val client = assertThrows<QontoRequestRefusedException> { gateway.getClient("at", "cl-deleted") }
        assertEquals(404, client.status)
        assertEquals("client_not_found", client.errorCode)
        assertTrue(gateway.listMandates("at", "cl-deleted", 1).mandates.isEmpty(), "the list still answers 200")
    }

    @Test
    fun `unknown mandate - 404 not_found, as at Qonto`() {
        val ex = assertThrows<QontoRequestRefusedException> { gateway.getMandate("at", "unknown") }

        assertEquals(404, ex.status)
        assertEquals("not_found", ex.errorCode)
    }
}
