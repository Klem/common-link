package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.AuthProvider
import org.commonlink.entity.User
import org.commonlink.entity.UserRole
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.ObjectProvider
import java.util.Optional
import java.util.UUID

/** Plain MockK test of [QontoBillingClientService] (billing sprint F2): what is sent to Qonto, and when nothing is. */
class QontoBillingClientServiceTest {

    private val repository: AssociationProfileRepository = mockk()
    private val tokenManager: QontoTokenManager = mockk()
    private val gateway: QontoGateway = mockk()
    private val alerts: TechnicalAlertService = mockk(relaxed = true)
    private val alertProvider: ObjectProvider<TechnicalAlertService> = mockk()
    private val service = QontoBillingClientService(repository, tokenManager, gateway, alertProvider)

    private val user = User(
        id = UUID.randomUUID(), email = "asso@example.com", role = UserRole.ASSOCIATION,
        provider = AuthProvider.EMAIL, passwordHash = "hashed", emailVerified = true,
    )

    /** Every update sent, in order. */
    private val sent = mutableListOf<QontoClientUpdate>()

    init {
        every { tokenManager.getValidAccessToken() } returns "token"
        every { alertProvider.ifAvailable } returns alerts
        every { gateway.updateClient("token", "client-1", capture(sent)) } answers {
            QontoClientInfo("client-1", thirdArg<QontoClientUpdate>().eInvoicingAddress != null)
        }
    }

    private fun profile(
        siren: String? = null,
        identifier: String = "W751234567",
        addressLine1: String? = "42 RUE DE CLICHY",
        postalCode: String? = "75009",
        city: String? = "PARIS",
        contactEmail: String? = "contact@asso.fr",
        qontoClientId: String? = "client-1",
    ): UUID {
        val id = UUID.randomUUID()
        val p = AssociationProfile(
            id = id, user = user, name = "Asso Test", identifier = identifier, siren = siren,
            addressLine1 = addressLine1, postalCode = postalCode, city = city, contactEmail = contactEmail,
            qontoClientId = qontoClientId,
        )
        every { repository.findById(id) } returns Optional.of(p)
        return id
    }

    // ── what is sent ─────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `without SIREN - one PATCH, the RNA as identifier, e-invoicing address erased, no VAT number`() {
        val result = service.complete(profile())

        assertEquals(QontoBillingClientResult.Completed(reachable = false), result)
        assertEquals(1, sent.size)
        val update = sent.single()
        assertEquals("Asso Test", update.name)
        assertEquals("contact@asso.fr", update.email)
        assertEquals("fr", update.locale)
        assertEquals("EUR", update.currency)
        assertEquals("42 RUE DE CLICHY", update.billingAddress!!.streetAddress)
        assertEquals("PARIS", update.billingAddress!!.city)
        assertEquals("75009", update.billingAddress!!.zipCode)
        assertEquals("FR", update.billingAddress!!.countryCode)
        assertEquals("W751234567", update.taxIdentificationNumber)
        assertNull(update.vatNumber)
        assertNull(update.eInvoicingAddress)
        assertEquals(setOf("e_invoicing_address"), update.clear)
    }

    @Test
    fun `with SIREN - two PATCH, the SIREN as identifier then as e-invoicing address, no VAT number`() {
        val result = service.complete(profile(siren = "404833048"))

        assertEquals(QontoBillingClientResult.Completed(reachable = true), result)
        assertEquals(2, sent.size)
        val first = sent[0]
        assertEquals("404833048", first.taxIdentificationNumber)
        assertNull(first.vatNumber)
        assertNull(first.eInvoicingAddress)
        assertTrue(first.clear.isEmpty())
        val second = sent[1]
        assertEquals(listOf("e_invoicing_address"), second.fields())
        assertEquals("404833048", second.eInvoicingAddress)
    }

    @Test
    fun `a blank contact e-mail is not sent`() {
        service.complete(profile(contactEmail = "  "))

        assertNull(sent.single().email)
    }

    // ── address split ────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `streetAddress - removes a trailing postal code and city, case and spacing ignored, comma tolerated`() {
        assertEquals("42 RUE DE CLICHY", QontoBillingClientService.streetAddress("42 RUE DE CLICHY 75009 PARIS", "75009", "PARIS"))
        assertEquals("42 rue de Clichy", QontoBillingClientService.streetAddress("42 rue de Clichy,  75009   paris ", "75009", "Paris"))
        assertEquals("1 place X", QontoBillingClientService.streetAddress("1 place X 93200 SAINT DENIS", "93200", "Saint  Denis"))
    }

    @Test
    fun `streetAddress - keeps a street alone, and an address whose suffix is another city`() {
        assertEquals("42 RUE DE CLICHY", QontoBillingClientService.streetAddress("42 RUE DE CLICHY", "75009", "PARIS"))
        assertEquals(
            "42 RUE DE CLICHY 69001 LYON",
            QontoBillingClientService.streetAddress("42 RUE DE CLICHY 69001 LYON", "75009", "PARIS"),
        )
    }

    @Test
    fun `the full address form is split before being sent`() {
        service.complete(profile(addressLine1 = "42 RUE DE CLICHY 75009 PARIS"))

        assertEquals("42 RUE DE CLICHY", sent.single().billingAddress!!.streetAddress)
    }

    // ── nothing sent ─────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a city over 50 characters - IncompleteProfile, no call`() {
        val result = service.complete(profile(city = "C".repeat(51)))

        assertEquals(QontoBillingClientResult.IncompleteProfile(listOf("city")), result)
        verify(exactly = 0) { tokenManager.getValidAccessToken() }
        verify(exactly = 0) { gateway.updateClient(any(), any(), any()) }
    }

    @Test
    fun `a missing address - IncompleteProfile naming every missing field, no call`() {
        val result = service.complete(profile(addressLine1 = null, postalCode = null, city = " "))

        assertEquals(QontoBillingClientResult.IncompleteProfile(listOf("postalCode", "city", "addressLine1")), result)
        verify(exactly = 0) { gateway.updateClient(any(), any(), any()) }
    }

    @Test
    fun `a street over 250 characters - IncompleteProfile, no call`() {
        val result = service.complete(profile(addressLine1 = "A".repeat(251)))

        assertEquals(QontoBillingClientResult.IncompleteProfile(listOf("addressLine1")), result)
        verify(exactly = 0) { gateway.updateClient(any(), any(), any()) }
    }

    @Test
    fun `no Qonto client - NoClient, no call`() {
        assertEquals(QontoBillingClientResult.NoClient, service.complete(profile(qontoClientId = null)))
        verify(exactly = 0) { tokenManager.getValidAccessToken() }
    }

    // ── Qonto refuses or does not answer ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `refusal of the second PATCH - completed, unreachable, refused flag and technical alert`() {
        var calls = 0
        every { gateway.updateClient("token", "client-1", any()) } answers {
            calls++
            if (calls == 2) throw QontoRequestRefusedException("PATCH /v2/clients/{id}", 422, "invalid", "{}", "/e_invoicing_address")
            QontoClientInfo("client-1", false)
        }
        val id = profile(siren = "404833048")

        val result = service.complete(id)

        assertEquals(QontoBillingClientResult.Completed(reachable = false, eInvoicingRefused = true), result)
        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_E_INVOICING_ADDRESS_REFUSED, "association $id", any()) }
    }

    @Test
    fun `refusal of the first PATCH - rethrown, no second call`() {
        every { gateway.updateClient("token", "client-1", any()) } throws
            QontoRequestRefusedException("PATCH /v2/clients/{id}", 400, "invalid", "{}", "/billing_address/city")

        assertThrows<QontoRequestRefusedException> { service.complete(profile(siren = "404833048")) }
        verify(exactly = 1) { gateway.updateClient(any(), any(), any()) }
    }

    @Test
    fun `Qonto unavailable on the first PATCH - rethrown`() {
        every { gateway.updateClient("token", "client-1", any()) } throws QontoUnavailableException("PATCH /v2/clients/{id}", 503)

        assertThrows<QontoUnavailableException> { service.complete(profile()) }
    }

    @Test
    fun `no usable Qonto connection - QontoNotConfiguredException`() {
        every { tokenManager.getValidAccessToken() } throws IllegalStateException("not connected")

        assertThrows<QontoNotConfiguredException> { service.complete(profile()) }
    }

    @Test
    fun `toString of what is sent never prints the e-mail, the address or the identifier`() {
        service.complete(profile(siren = "404833048"))

        val printed = sent.joinToString { it.toString() } + sent[0].billingAddress.toString()
        assertFalse(printed.contains("contact@asso.fr"))
        assertFalse(printed.contains("CLICHY"))
        assertFalse(printed.contains("404833048"))
        assertFalse(printed.contains("75009"))
    }
}
