package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.AssociationRegistryCheck
import org.commonlink.entity.AuthProvider
import org.commonlink.entity.User
import org.commonlink.entity.UserRole
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.AssociationRegistryCheckRepository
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
    private val registryChecks: AssociationRegistryCheckRepository = mockk()
    private val tokenManager: QontoTokenManager = mockk()
    private val gateway: QontoGateway = mockk()
    private val alerts: TechnicalAlertService = mockk(relaxed = true)
    private val alertProvider: ObjectProvider<TechnicalAlertService> = mockk()
    private val service = QontoBillingClientService(repository, registryChecks, tokenManager, gateway, alertProvider)

    private val user = User(
        id = UUID.randomUUID(), email = "asso@example.com", role = UserRole.ASSOCIATION,
        provider = AuthProvider.EMAIL, passwordHash = "hashed", emailVerified = true,
    )

    /** Every update sent, in order. */
    private val sent = mutableListOf<QontoClientUpdate>()

    /** The entity built by the last [profile] call, to prove nothing is written to it. */
    private lateinit var lastProfile: AssociationProfile

    init {
        // No registry check unless a test says otherwise.
        every { registryChecks.findTopByAssociationIdOrderByCheckedAtDesc(any()) } returns null
        every { registryChecks.findById(any()) } returns Optional.empty()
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
        decisionRegistryCheckId: UUID? = null,
    ): UUID {
        val id = UUID.randomUUID()
        val p = AssociationProfile(
            id = id, user = user, name = "Asso Test", identifier = identifier, siren = siren,
            addressLine1 = addressLine1, postalCode = postalCode, city = city, contactEmail = contactEmail,
            qontoClientId = qontoClientId, decisionRegistryCheckId = decisionRegistryCheckId,
        )
        every { repository.findById(id) } returns Optional.of(p)
        lastProfile = p
        return id
    }

    /** The latest registry check of association [associationId] carries [siren]. */
    private fun latestRegistryCheck(associationId: UUID, siren: String?) {
        every { registryChecks.findTopByAssociationIdOrderByCheckedAtDesc(associationId) } returns
            AssociationRegistryCheck(associationId = associationId, siren = siren, rna = "W751234567")
    }

    /** A stored registry check carrying [siren], to be frozen as a curator's decision check; returns its id. */
    private fun decisionRegistryCheck(siren: String?): UUID {
        val checkId = UUID.randomUUID()
        every { registryChecks.findById(checkId) } returns Optional.of(
            AssociationRegistryCheck(id = checkId, associationId = UUID.randomUUID(), siren = siren, rna = "W751234567"),
        )
        return checkId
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

    // ── SIREN fallback on the curator registry pre-check (decision check, else the latest; F2 bis) ──────────────

    @Test
    fun `a profile with a SIREN - its SIREN is sent, the registry check is not read`() {
        val id = profile(siren = "404833048")
        latestRegistryCheck(id, "775671356")

        service.complete(id)

        assertEquals("404833048", sent[0].taxIdentificationNumber)
        assertEquals("404833048", sent[1].eInvoicingAddress)
        verify(exactly = 0) { registryChecks.findTopByAssociationIdOrderByCheckedAtDesc(any()) }
        verify(exactly = 0) { registryChecks.findById(any()) }
    }

    @Test
    fun `the check frozen at the curator's decision wins over a more recent one`() {
        val id = profile(decisionRegistryCheckId = decisionRegistryCheck("775671356"))
        latestRegistryCheck(id, "552100554")

        service.complete(id)

        assertEquals("775671356", sent[0].taxIdentificationNumber)
        assertEquals("775671356", sent[1].eInvoicingAddress)
        verify(exactly = 0) { registryChecks.findTopByAssociationIdOrderByCheckedAtDesc(any()) }
    }

    @Test
    fun `a decision check without a valid SIREN does not fall through to a more recent one - the RNA is sent`() {
        // Same choice as MollieOnboardingContextService: one KYB check, the decision's when there is one.
        listOf<String?>(null, "12345678A").forEach { decisionSiren ->
            sent.clear()
            val id = profile(decisionRegistryCheckId = decisionRegistryCheck(decisionSiren))
            latestRegistryCheck(id, "552100554")

            service.complete(id)

            val update = sent.single()
            assertEquals("W751234567", update.taxIdentificationNumber, "decision SIREN '$decisionSiren'")
            assertEquals(setOf("e_invoicing_address"), update.clear)
        }
        verify(exactly = 0) { registryChecks.findTopByAssociationIdOrderByCheckedAtDesc(any()) }
    }

    @Test
    fun `a decision check whose row is gone - the most recent check is used`() {
        val id = profile(decisionRegistryCheckId = UUID.randomUUID())
        latestRegistryCheck(id, "552100554")

        service.complete(id)

        assertEquals("552100554", sent[0].taxIdentificationNumber)
        assertEquals("552100554", sent[1].eInvoicingAddress)
    }

    @Test
    fun `a profile without SIREN - the latest registry check's SIREN is the identifier and the e-invoicing address`() {
        val id = profile()
        latestRegistryCheck(id, " 775671356 ")

        val result = service.complete(id)

        assertEquals(QontoBillingClientResult.Completed(reachable = true), result)
        assertEquals(2, sent.size)
        assertEquals("775671356", sent[0].taxIdentificationNumber)
        assertTrue(sent[0].clear.isEmpty())
        assertEquals(listOf("e_invoicing_address"), sent[1].fields())
        assertEquals("775671356", sent[1].eInvoicingAddress)
        verify(exactly = 1) { registryChecks.findTopByAssociationIdOrderByCheckedAtDesc(id) }
        // Read only: the profile keeps no SIREN and is never saved.
        assertNull(lastProfile.siren)
        verify(exactly = 0) { repository.save(any()) }
    }

    @Test
    fun `a malformed profile SIREN - the registry check's SIREN is used`() {
        val id = profile(siren = "12345678A")
        latestRegistryCheck(id, "775671356")

        service.complete(id)

        assertEquals("775671356", sent[0].taxIdentificationNumber)
        assertEquals("775671356", sent[1].eInvoicingAddress)
    }

    @Test
    fun `no registry check, or one without a valid SIREN - the RNA, the e-invoicing address erased`() {
        val neverChecked = profile()
        service.complete(neverChecked)
        assertEquals("W751234567", sent.single().taxIdentificationNumber)
        assertEquals(setOf("e_invoicing_address"), sent.single().clear)
        verify(exactly = 1) { registryChecks.findTopByAssociationIdOrderByCheckedAtDesc(neverChecked) }

        listOf<String?>(null, "", "  ", "12345678", "12345678A", "1234567890").forEach { registrySiren ->
            sent.clear()
            val id = profile()
            latestRegistryCheck(id, registrySiren)

            val result = service.complete(id)

            assertEquals(QontoBillingClientResult.Completed(reachable = false), result, "registry SIREN '$registrySiren'")
            val update = sent.single()
            assertEquals("W751234567", update.taxIdentificationNumber)
            assertNull(update.eInvoicingAddress)
            assertEquals(setOf("e_invoicing_address"), update.clear)
        }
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
