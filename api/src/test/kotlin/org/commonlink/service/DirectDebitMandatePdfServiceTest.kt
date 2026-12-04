package org.commonlink.service

import com.lowagie.text.pdf.PdfReader
import com.lowagie.text.pdf.parser.PdfTextExtractor
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.TestFixtures
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.core.io.ClassPathResource
import java.time.Instant
import java.util.UUID

/**
 * [DirectDebitMandatePdfService]: the mandatory mentions of a SEPA mandate present (title, RUM, creditor name, address
 * and ICS, debtor name, address and account, recurrent type, date and place), the IBAN masked and never in full, the
 * request IP absent, missing values shown as such, the trade register in the footer, and the creditor block of
 * `application.yml`.
 */
class DirectDebitMandatePdfServiceTest {

    private val creditor = SepaCreditorProperties(
        name = "CommonLink SAS",
        address = "1047 Chemin des Impiniers, 06220 Vallauris",
        ics = "FR77ZZZ8B4614",
        registration = "RCS Antibes 105 153 928",
    )
    private val service = DirectDebitMandatePdfService(creditor)
    private val iban = "FR9230003000402432986236L29"

    private fun mandate(signaturePlace: String? = "Poitiers") = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = UUID.randomUUID(), status = DirectDebitMandateStatus.APPROVED,
        qontoMandateId = "01a2408c-7797-7b66-bcdc-a1a18a59f251", qontoClientId = "01a2408c-766e-7eed-9b87-93805455224c",
        uniqueMandateReference = "01M908RXWQY8Z6F7X5V9H5W0SC", signedAt = Instant.parse("2026-12-04T00:00:00Z"), iban = iban,
        requestedBy = UUID.randomUUID(), requestedByEmail = "compte@asso.example", signerName = "Marie Dupont",
        signerRole = "Trésorière", signaturePlace = signaturePlace, authorised = true,
        requestedAt = Instant.parse("2026-12-04T09:14:00Z"), requestedIp = "203.0.113.7",
        createdAt = Instant.parse("2026-12-04T09:14:00Z"), updatedAt = Instant.parse("2026-12-04T09:20:00Z"),
    )

    private fun profile(addressLine1: String? = "12 rue des Lilas 86000 Poitiers", postalCode: String? = "86000", city: String? = "Poitiers"): AssociationProfile =
        TestFixtures.associationProfile(TestFixtures.associationUser(), name = "Les Restos", postalCode = postalCode, city = city)
            .also { it.addressLine1 = addressLine1 }

    private fun text(bytes: ByteArray): String {
        val reader = PdfReader(bytes)
        val text = (1..reader.numberOfPages).joinToString(" ") { PdfTextExtractor(reader).getTextFromPage(it) }
        reader.close()
        return text
    }

    @Test
    fun `the mandatory mentions are present`() {
        val text = text(service.generate(mandate(), profile()))

        listOf(
            "Mandat de prélèvement SEPA",
            "Référence unique de mandat (RUM) : 01M908RXWQY8Z6F7X5V9H5W0SC",
            "Type de paiement : récurrent",
            "Date de signature : 04/12/2026",
            "Lieu de signature : Poitiers",
            "Nom : CommonLink SAS",
            "Adresse : 1047 Chemin des Impiniers, 06220 Vallauris",
            "Identifiant créancier SEPA (ICS) : FR77ZZZ8B4614",
            "Nom : Les Restos",
            "Adresse : 12 rue des Lilas 86000 Poitiers",
            "Identifiant client chez Qonto : 01a2408c-766e-7eed-9b87-93805455224c",
            "Signataire : Marie Dupont",
            "Fonction : Trésorière",
            "Habilitation à signer au nom de l'association : déclarée",
            "Demande faite le : 04/12/2026 à 10:14",
            "RCS Antibes 105 153 928",
        ).forEach { assertTrue(text.contains(it), "missing: $it\n$text") }
    }

    @Test
    fun `the IBAN is masked, never in full, and the request IP is not printed`() {
        val text = text(service.generate(mandate(), profile()))

        assertTrue(text.contains("FR92 •••• •••• •••• •••• 6L29"), text)
        assertFalse(text.replace(" ", "").contains(iban), "full IBAN printed")
        assertFalse(text.contains("203.0.113.7"), "IP printed")
    }

    @Test
    fun `missing address falls back to postal code and city, then to not provided, a missing place too`() {
        assertTrue(text(service.generate(mandate(), profile(addressLine1 = null))).contains("Adresse : 86000 Poitiers"))

        val bare = text(service.generate(mandate(signaturePlace = null), profile(addressLine1 = " ", postalCode = null, city = null)))
        assertTrue(bare.contains("Adresse : non renseigné"), bare)
        assertTrue(bare.contains("Lieu de signature : non renseigné"), bare)
    }

    @Test
    fun `the signature date is read in UTC, as Qonto gives it`() {
        assertEquals("04/12/2026", DirectDebitMandatePdfService.signatureDate(Instant.parse("2026-12-04T00:00:00Z")))
        assertEquals("non renseigné", DirectDebitMandatePdfService.signatureDate(null))
    }

    @Test
    fun `the creditor block of application yml holds the legal notice values`() {
        val yml = YamlPropertiesFactoryBean().apply { setResources(ClassPathResource("application.yml")) }.getObject()!!

        assertEquals("CommonLink SAS", yml.getProperty("app.sepa-creditor.name"))
        assertEquals("1047 Chemin des Impiniers, 06220 Vallauris", yml.getProperty("app.sepa-creditor.address"))
        assertEquals("FR77ZZZ8B4614", yml.getProperty("app.sepa-creditor.ics"))
        assertEquals("RCS Antibes 105 153 928", yml.getProperty("app.sepa-creditor.registration"))
    }
}
