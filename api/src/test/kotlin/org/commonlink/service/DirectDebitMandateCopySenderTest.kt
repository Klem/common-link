package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateDocument
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateDocumentRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.repository.TestFixtures
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [DirectDebitMandateCopySender] on mocks: recipients deduplicated, the mandate's information masked and formatted, the
 * stored PDF attached, `emailed_at` written after a send only, and a copy never sent twice.
 */
class DirectDebitMandateCopySenderTest {

    private val documents = mockk<DirectDebitMandateDocumentRepository>()
    private val mandates = mockk<DirectDebitMandateRepository>()
    private val profiles = mockk<AssociationProfileRepository>()
    private val email = mockk<EmailService>()
    private val creditor = SepaCreditorProperties("CommonLink SAS", "1047 Chemin des Impiniers, 06220 Vallauris", "FR77ZZZ8B4614", "RCS")
    private val sender = DirectDebitMandateCopySender(documents, mandates, profiles, email, creditor)

    private val now = Instant.parse("2026-12-04T10:00:00.123456789Z")
    private val mandateId = UUID.randomUUID()
    private val associationId = UUID.randomUUID()
    private val pdf = byteArrayOf(1, 2, 3)

    private val mandate = DirectDebitMandate(
        id = mandateId, associationId = associationId, status = DirectDebitMandateStatus.APPROVED,
        uniqueMandateReference = "01M908RXWQY8Z6F7X5V9H5W0SC", signedAt = Instant.parse("2026-12-04T00:00:00Z"),
        iban = "FR9230003000402432986236L29", requestedBy = UUID.randomUUID(), requestedByEmail = "Compte@Asso.example",
        signerName = "Marie Dupont", signerRole = "Trésorière", signaturePlace = "Poitiers", authorised = true,
        requestedAt = now, requestedIp = "203.0.113.7", createdAt = now, updatedAt = now,
    )

    private fun document(emailedAt: Instant? = null) =
        DirectDebitMandateDocument(mandateId = mandateId, pdfBytes = pdf, generatedAt = now, emailedAt = emailedAt)

    @BeforeEach
    fun setUp() {
        sender.clock = Clock.fixed(now, ZoneOffset.UTC)
        every { mandates.findById(mandateId) } returns Optional.of(mandate)
        every { profiles.findById(associationId) } returns
            Optional.of(TestFixtures.associationProfile(TestFixtures.associationUser(), name = "Les Restos", contactEmail = "contact@asso.example"))
        every { documents.save(any()) } answers { firstArg() }
    }

    @Test
    fun `recipients - the signer, then the contact if different, case and spaces ignored`() {
        assertEquals(listOf("a@x.org", "b@x.org"), DirectDebitMandateCopySender.recipients("a@x.org", " b@x.org "))
        assertEquals(listOf("a@x.org"), DirectDebitMandateCopySender.recipients("a@x.org", " A@X.ORG"))
        assertEquals(listOf("a@x.org"), DirectDebitMandateCopySender.recipients("a@x.org", null))
        assertEquals(listOf("a@x.org"), DirectDebitMandateCopySender.recipients("a@x.org", "  "))
    }

    @Test
    fun `file name - the RUM, anything else replaced`() {
        assertEquals("mandat-prelevement-01M908RXWQY8Z6F7X5V9H5W0SC.pdf", DirectDebitMandateCopySender.fileName("01M908RXWQY8Z6F7X5V9H5W0SC"))
        assertEquals("mandat-prelevement-a-b-c.pdf", DirectDebitMandateCopySender.fileName("a/b\"c"))
    }

    @Test
    fun `send - the copy goes with the stored PDF and masked IBAN, then emailed_at is written`() {
        val document = document()
        every { documents.findByMandateId(mandateId) } returns document
        val sent = slot<DirectDebitMandateCopyEmail>()
        every { email.sendDirectDebitMandateCopy(capture(sent)) } returns Unit

        assertTrue(sender.send(mandateId))

        with(sent.captured) {
            assertEquals(listOf("Compte@Asso.example", "contact@asso.example"), recipients)
            assertEquals("Les Restos", associationName)
            assertEquals("01M908RXWQY8Z6F7X5V9H5W0SC", uniqueMandateReference)
            assertEquals("FR92 •••• •••• •••• •••• 6L29", maskedIban)
            assertEquals("04/12/2026", signedOn)
            assertEquals("Marie Dupont", signerName)
            assertEquals("Trésorière", signerRole)
            assertEquals("CommonLink SAS", creditorName)
            assertEquals("FR77ZZZ8B4614", creditorIcs)
            assertEquals("mandat-prelevement-01M908RXWQY8Z6F7X5V9H5W0SC.pdf", fileName)
            assertArrayEquals(pdf, pdfBytes)
        }
        assertEquals(Instant.parse("2026-12-04T10:00:00.123456Z"), document.emailedAt)
        verify { documents.save(document) }
    }

    @Test
    fun `send - already sent or no document, nothing sent`() {
        every { documents.findByMandateId(mandateId) } returns document(emailedAt = now)
        assertFalse(sender.send(mandateId))
        every { documents.findByMandateId(mandateId) } returns null
        assertFalse(sender.send(mandateId))

        verify(exactly = 0) { email.sendDirectDebitMandateCopy(any()) }
    }

    @Test
    fun `send - a failed send throws and records nothing`() {
        val document = document()
        every { documents.findByMandateId(mandateId) } returns document
        every { email.sendDirectDebitMandateCopy(any()) } throws IllegalStateException("smtp down")

        assertThrows<IllegalStateException> { sender.send(mandateId) }

        assertNull(document.emailedAt)
        verify(exactly = 0) { documents.save(any()) }
    }
}
