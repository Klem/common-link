package org.commonlink.service

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.core.env.Environment
import org.springframework.mail.javamail.JavaMailSender
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.util.Properties
import java.util.UUID

class SmtpEmailServiceTest {

    private val mailSender: JavaMailSender = mockk()
    private val mimeMessage: MimeMessage = mockk(relaxed = true)
    private val from = "noreply@commonlink.org"
    private val env: Environment = mockk()

    private lateinit var service: SmtpEmailService
    private lateinit var listAppender: ListAppender<ILoggingEvent>

    @BeforeEach
    fun setUp() {
        every { mailSender.createMimeMessage() } returns mimeMessage
        every { mailSender.send(mimeMessage) } returns Unit

        val logger = LoggerFactory.getLogger(SmtpEmailService::class.java) as Logger
        logger.level = Level.INFO
        listAppender = ListAppender<ILoggingEvent>().also {
            it.start()
            logger.addAppender(it)
        }
    }

    @AfterEach
    fun tearDown() {
        val logger = LoggerFactory.getLogger(SmtpEmailService::class.java) as Logger
        logger.detachAppender(listAppender)
    }

    @Test
    fun `sendMagicLink sends a mime message to the right recipient`() {
        every { env.activeProfiles } returns arrayOf("staging")
        service = SmtpEmailService(mailSender, from, env)

        service.sendMagicLink("user@example.com", "http://localhost:3000/auth/verify-token?token=abc")

        verify(exactly = 1) { mailSender.send(mimeMessage) }
    }

    @Test
    fun `sendMagicLink calls send for each invocation`() {
        every { env.activeProfiles } returns arrayOf("staging")
        service = SmtpEmailService(mailSender, from, env)

        service.sendMagicLink("a@test.com", "http://localhost:3000/auth/verify-token?token=1")
        service.sendMagicLink("b@test.com", "http://localhost:3000/auth/verify-token?token=2")

        verify(exactly = 2) { mailSender.send(mimeMessage) }
    }

    /**
     * A magic link logs its holder in on its own — logging it in staging is an accepted debugging
     * aid ("I'm in dev, I never got the email, but I need the link"); logging it in prod would make
     * log access equivalent to account access, so it must stay off there (see the `prod` test below).
     */
    @Test
    fun `sendMagicLink logs the raw link on staging`() {
        every { env.activeProfiles } returns arrayOf("staging")
        service = SmtpEmailService(mailSender, from, env)

        service.sendMagicLink("user@example.com", "http://localhost:3000/auth/verify-token?token=abc")

        assertTrue(
            listAppender.list.any { it.formattedMessage.contains("user@example.com") && it.formattedMessage.contains("token=abc") },
            "Expected the magic link to be logged on staging"
        )
    }

    @Test
    fun `sendMagicLink does not log the raw link in prod`() {
        every { env.activeProfiles } returns arrayOf("prod")
        service = SmtpEmailService(mailSender, from, env)

        service.sendMagicLink("user@example.com", "http://localhost:3000/auth/verify-token?token=abc")

        assertFalse(
            listAppender.list.any { it.formattedMessage.contains("token=abc") },
            "The raw magic link must never reach production logs"
        )
    }

    /**
     * Every mail — association, donor, curator, compliance and technical alert — ends with the CommonLink signature,
     * exactly once (no leftover per-mail closing doubling it). Built on real [MimeMessage]s so the body can be read back.
     */
    @Test
    fun `every mail carries the CommonLink signature exactly once`() {
        every { env.activeProfiles } returns arrayOf("prod")
        val sent = mutableListOf<MimeMessage>()
        val realSender: JavaMailSender = mockk()
        every { realSender.createMimeMessage() } answers { MimeMessage(Session.getInstance(Properties())).also { sent += it } }
        every { realSender.send(any<MimeMessage>()) } returns Unit
        val smtp = SmtpEmailService(realSender, from, env)
        val to = "to@example.com"
        val url = "https://app.example.org/x"
        val sends: List<Pair<String, () -> Unit>> = listOf(
            "sendEmailVerification" to { smtp.sendEmailVerification(to, url) },
            "sendPasswordChanged" to { smtp.sendPasswordChanged(to) },
            "sendVerificationSubmittedToAdmin" to { smtp.sendVerificationSubmittedToAdmin("Asso", to) },
            "sendVerificationApprovedToAssociation" to { smtp.sendVerificationApprovedToAssociation("Asso", to) },
            "sendVerificationRejectedToAssociation" to { smtp.sendVerificationRejectedToAssociation("Asso", to, "motif") },
            "sendMagicLink" to { smtp.sendMagicLink(to, url) },
            "sendMollieOnboardingNeedsData" to { smtp.sendMollieOnboardingNeedsData("Asso", to) },
            "sendMollieOnboardingInReview" to { smtp.sendMollieOnboardingInReview("Asso", to) },
            "sendMollieConnectionBroken" to { smtp.sendMollieConnectionBroken("Asso", to, url) },
            "sendPaymentProviderChanged" to { smtp.sendPaymentProviderChanged("Asso", to, "HelloAsso", url) },
            "sendHelloAssoOnboardingReminder" to { smtp.sendHelloAssoOnboardingReminder("Asso", to, url, true) },
            "sendHelloAssoConnectionBroken" to { smtp.sendHelloAssoConnectionBroken("Asso", to, url) },
            "sendMollieOnboardingCompleted" to { smtp.sendMollieOnboardingCompleted("Asso", to) },
            "sendDonationReceipt" to { smtp.sendDonationReceipt(to, "Donor", "Asso", "2026-0001", byteArrayOf(1, 2, 3), null) },
            "sendCampaignReportAlertOpened" to { smtp.sendCampaignReportAlertOpened(to, UUID.randomUUID(), url) },
            "sendDonorFreezeAlertOpened" to { smtp.sendDonorFreezeAlertOpened(to, UUID.randomUUID(), "HIGH", url) },
            "sendTechnicalAlert" to { smtp.sendTechnicalAlert(to, "ERROR", "Titre", mapOf("k" to "v"), null) },
            "sendDirectDebitMandateCopy" to { smtp.sendDirectDebitMandateCopy(mandateCopy(listOf(to))) },
            "sendMonthlyInvoice" to { smtp.sendMonthlyInvoice(invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.TRANSFER)) },
            "sendDirectDebitReminder" to { smtp.sendDirectDebitReminder(reminder("96.00")) },
            "sendDebitNotice" to { smtp.sendDebitNotice(notice(BillingInvoiceNoticeKind.REFUSED)) },
            "sendTransferDue" to { smtp.sendTransferDue(transferDue()) },
            "sendMandateRevoked" to { smtp.sendMandateRevoked(mandateRevoked(suspended = true, rejected = false, invoices = 1)) },
            "sendMandateSigned" to { smtp.sendMandateSigned(mandateSigned(invoices = 1)) },
            "sendCollectionSuspended" to { smtp.sendCollectionSuspended(collectionSuspended(listOf("F-2026-011"))) },
            "sendCollectionResumed" to { smtp.sendCollectionResumed(CollectionResumedEmail("contact@asso.example")) },
        )
        assertEquals(
            EmailService::class.java.declaredMethods.size,
            sends.size,
            "A mail was added to EmailService: add it to this test",
        )

        // The billing e-mails close on « L'équipe CommonLink » alone (Julian's rules of 10/12/2026: never « Merci de… »).
        val billing = setOf(
            "sendMonthlyInvoice", "sendDirectDebitReminder", "sendDebitNotice", "sendTransferDue", "sendMandateRevoked", "sendMandateSigned",
            "sendCollectionSuspended", "sendCollectionResumed",
        )
        sends.forEach { (name, send) ->
            send()
            val html = htmlOf(sent.last().apply { saveChanges() })
            val signature = if (name in billing) SmtpEmailService.BILLING_SIGNATURE_HTML else SmtpEmailService.SIGNATURE_HTML
            assertEquals(1, html.split(signature).size - 1, "$name: signature count")
            assertEquals(1, html.split("L'équipe CommonLink</p>").size - 1, "$name: closing formula count")
            assertTrue(html.contains("Immatriculation ORIAS : 26010395"), name)
        }
    }

    /** Sends a receipt mail on a real [MimeMessage] and returns its HTML body. */
    private fun receiptHtml(signupUrl: String?): String {
        every { env.activeProfiles } returns arrayOf("prod")
        val sent = mutableListOf<MimeMessage>()
        val realSender: JavaMailSender = mockk()
        every { realSender.createMimeMessage() } answers { MimeMessage(Session.getInstance(Properties())).also { sent += it } }
        every { realSender.send(any<MimeMessage>()) } returns Unit
        SmtpEmailService(realSender, from, env)
            .sendDonationReceipt("donor@example.com", "Donor", "Asso", "2026-0001", byteArrayOf(1, 2, 3), signupUrl)
        return htmlOf(sent.single().apply { saveChanges() })
    }

    /** A guest donor is invited to create an account with the same address; the link never carries the e-mail. */
    @Test
    fun `receipt mail invites a guest donor to create an account`() {
        val url = "https://app.example.org/login?view=signup&role=donor"

        val html = receiptHtml(url)

        assertTrue(html.contains("<a href=\"$url\">créer mon compte</a>"), html)
        assertTrue(html.contains("cette même adresse e-mail"), html)
        assertFalse(html.contains("donor@example.com"), "The donor address must not appear in the body")
    }

    @Test
    fun `receipt mail carries no invitation for a registered donor`() {
        val html = receiptHtml(null)

        assertFalse(html.contains("créer mon compte"), html)
        assertTrue(html.contains("Merci pour votre générosité."), html)
    }

    /** Individual donors only: article 200 (income tax), never 238 bis (companies) nor 978 (IFI). */
    @Test
    fun `receipt mail cites the income tax reduction of article 200 only`() {
        val html = receiptHtml(null)

        assertTrue(
            html.contains("Ce reçu vous permet de bénéficier d'une réduction d'impôt sur le revenu, selon votre situation (article 200 du CGI)."),
            html,
        )
        assertFalse(html.contains("238 bis"), html)
        assertFalse(html.contains("978"), html)
    }

    private fun mandateCopy(recipients: List<String>, signerName: String = "Marie Dupont") = DirectDebitMandateCopyEmail(
        recipients = recipients, associationName = "Les Restos", uniqueMandateReference = "01M908RXWQY8Z6F7X5V9H5W0SC",
        maskedIban = "FR92 •••• •••• •••• •••• 6L29", signedOn = "04/12/2026", signerName = signerName,
        signerRole = "Trésorière", creditorName = "CommonLink SAS", creditorIcs = "FR77ZZZ8B4614",
        fileName = "mandat-prelevement-01M908RXWQY8Z6F7X5V9H5W0SC.pdf", pdfBytes = byteArrayOf(1, 2, 3),
    )

    /** The direct debit mandate copy: every recipient, the subject, the agreed text, values escaped, the PDF attached. */
    @Test
    fun `mandate copy mail goes to every recipient with its text and the PDF attached`() {
        every { env.activeProfiles } returns arrayOf("prod")
        val sent = mutableListOf<MimeMessage>()
        val realSender: JavaMailSender = mockk()
        every { realSender.createMimeMessage() } answers { MimeMessage(Session.getInstance(Properties())).also { sent += it } }
        every { realSender.send(any<MimeMessage>()) } returns Unit

        SmtpEmailService(realSender, from, env)
            .sendDirectDebitMandateCopy(mandateCopy(listOf("signer@asso.example", "contact@asso.example"), signerName = "Marie <b>Dupont</b>"))

        val message = sent.single().apply { saveChanges() }
        assertEquals(listOf("signer@asso.example", "contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("Votre mandat de prélèvement SEPA — Les Restos", message.subject)
        val html = htmlOf(message)
        listOf(
            "Le mandat de prélèvement SEPA de <strong>Les Restos</strong> au profit de CommonLink est signé.",
            "Référence unique de mandat (RUM) : 01M908RXWQY8Z6F7X5V9H5W0SC",
            "Compte débité : FR92 •••• •••• •••• •••• 6L29",
            "Signé le 04/12/2026, par Marie &lt;b&gt;Dupont&lt;/b&gt; (Trésorière)",
            "Créancier : CommonLink SAS, identifiant créancier SEPA (ICS) FR77ZZZ8B4614",
            "Vous retrouverez ce mandat de prélèvement dans vos Paramètres, onglet « Mandat de prélèvement ».",
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        val multipart = message.content as Multipart
        val attachment = (0 until multipart.count).map { multipart.getBodyPart(it) }.single { Part.ATTACHMENT.equals(it.disposition, true) }
        assertEquals("mandat-prelevement-01M908RXWQY8Z6F7X5V9H5W0SC.pdf", attachment.fileName)
        assertTrue(attachment.isMimeType("application/pdf"))
    }

    // ── Monthly invoice e-mail (billing sprint F4, plan F4.5) ────────────────────────────────────────────────────

    private val ourIban = "FR7616958000010000000000140"
    private val associationMaskedIban = "FR76 •••• •••• •••• •••• 4521"

    private fun invoiceEmail(
        channel: BillingInvoiceSendChannel,
        settlement: BillingInvoiceSettlement,
        settlementDate: LocalDate = LocalDate.of(2027, 1, 15),
    ) = MonthlyInvoiceEmail(
        recipient = "contact@asso.example",
        invoiceNumber = "F-2027-001",
        billedMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("11416.67"),
        feeRate = BigDecimal("0.0800"),
        totalAmount = BigDecimal("1096.00"),
        dueDate = LocalDate.of(2027, 1, 15),
        settlementDate = settlementDate,
        channel = channel,
        settlement = settlement,
        uniqueMandateReference = if (settlement == BillingInvoiceSettlement.DIRECT_DEBIT) "01M908RXWQY8Z6F7X5V9H5W0SC" else null,
        maskedIban = if (settlement == BillingInvoiceSettlement.DIRECT_DEBIT) associationMaskedIban else null,
        creditorIcs = "FR77ZZZ8B4614",
        creditorIban = if (settlement == BillingInvoiceSettlement.TRANSFER) ourIban else null,
        creditorBic = if (settlement == BillingInvoiceSettlement.TRANSFER) "QNTOFRP1XXX" else null,
        pdfFileName = if (channel == BillingInvoiceSendChannel.EMAIL) "facture-F-2027-001.pdf" else null,
        pdfBytes = if (channel == BillingInvoiceSendChannel.EMAIL) byteArrayOf(1, 2, 3) else null,
        invoicesPageUrl = "https://app.example/fr/dashboard/association/billing",
    )

    /** Sends [email] on a real [MimeMessage] and returns it, saved. */
    private fun sentInvoice(email: MonthlyInvoiceEmail): MimeMessage {
        every { env.activeProfiles } returns arrayOf("prod")
        val sent = mutableListOf<MimeMessage>()
        val realSender: JavaMailSender = mockk()
        every { realSender.createMimeMessage() } answers { MimeMessage(Session.getInstance(Properties())).also { sent += it } }
        every { realSender.send(any<MimeMessage>()) } returns Unit
        SmtpEmailService(realSender, from, env).sendMonthlyInvoice(email)
        return sent.single().apply { saveChanges() }
    }

    private fun attachments(message: MimeMessage): List<Part> = when (val content = message.content) {
        is Multipart -> (0 until content.count).map { content.getBodyPart(it) }.filter { Part.ATTACHMENT.equals(it.disposition, true) }
        else -> emptyList()
    }

    /**
     * The vocabulary rules on every text the association reads (lesson of 2026-12-03: no exception for the case the
     * check must catch; Julian's rules of 10/12/2026): never « commission », « reçu », « en attente » nor « Merci de »,
     * never « mandat » alone.
     */
    private fun assertVocabulary(text: String, label: String) {
        assertFalse(Regex("commission", RegexOption.IGNORE_CASE).containsMatchIn(text), "$label: « commission »\n$text")
        assertFalse(Regex("reçu", RegexOption.IGNORE_CASE).containsMatchIn(text), "$label: « reçu »\n$text")
        assertFalse(Regex("en attente", RegexOption.IGNORE_CASE).containsMatchIn(text), "$label: « en attente »\n$text")
        assertFalse(Regex("merci de", RegexOption.IGNORE_CASE).containsMatchIn(text), "$label: « Merci de »\n$text")
        assertFalse(Regex("mandat(?! de prélèvement)", RegexOption.IGNORE_CASE).containsMatchIn(text), "$label: « mandat » alone\n$text")
    }

    @Test
    fun `monthly invoice - PDF version with a direct debit - Julian's e-mail 1 word for word, PDF attached`() {
        val message = sentInvoice(invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT))
        val html = htmlOf(message)

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals(
            "Votre facture CommonLink de décembre 2026 : prélèvement de 1\u00A0096,00\u00A0€ le vendredi 15 janvier 2027",
            message.subject,
        )
        listOf(
            "<p>Bonjour,</p>",
            "Votre facture CommonLink de décembre 2026 (n° F-2027-001) est jointe à cet e-mail. Vous la retrouvez aussi " +
                "dans votre espace, rubrique Facturation : <a href=\"https://app.example/fr/dashboard/association/billing\">" +
                "https://app.example/fr/dashboard/association/billing</a></p>",
            "Montant : <strong>1\u00A0096,00\u00A0€ TTC</strong> (8 % HT des dons encaissés en décembre 2026, soit 11\u00A0416,67\u00A0€, plus la TVA).",
            "Prélèvement : <strong>le vendredi 15 janvier 2027</strong>, sur le compte $associationMaskedIban.",
            "Mandat de prélèvement : RUM 01M908RXWQY8Z6F7X5V9H5W0SC, créancier CommonLink, ICS FR77ZZZ8B4614.",
            "Vous n'avez rien à faire : le montant sera prélevé à cette date. Nous vous enverrons un rappel 5 jours avant.",
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        // One link, to the Billing screen (Julian's text of 10/12/2026, the screen being online since F8).
        assertEquals(1, html.split("rubrique Facturation").size - 1, html)
        assertFalse(html.contains(ourIban), "our IBAN only in the transfer block")
        assertFalse(html.contains("virement"), html)
        val attachment = attachments(message).single()
        assertEquals("facture-F-2027-001.pdf", attachment.fileName)
        assertTrue(attachment.isMimeType("application/pdf"))
        assertEquals(1, html.split(SmtpEmailService.BILLING_SIGNATURE_HTML).size - 1)
        assertFalse(html.contains("Merci de votre confiance"), html)
    }

    @Test
    fun `monthly invoice - e-invoicing version with a direct debit - no attachment, sent on the association's platform`() {
        val message = sentInvoice(invoiceEmail(BillingInvoiceSendChannel.E_INVOICE, BillingInvoiceSettlement.DIRECT_DEBIT))
        val html = htmlOf(message)

        assertTrue(
            html.contains(
                "Votre facture CommonLink de décembre 2026 (n° F-2027-001) vous a été envoyée sur votre plateforme de " +
                    "facturation électronique. Vous la retrouvez aussi dans votre espace, rubrique Facturation : ",
            ),
            html,
        )
        assertFalse(html.contains("jointe"), html)
        assertTrue(attachments(message).isEmpty())
        assertTrue(html.contains("Prélèvement : <strong>le vendredi 15 janvier 2027</strong>"), html)
        assertFalse(html.contains(ourIban), html)
    }

    @Test
    fun `monthly invoice - transfer block - our IBAN, BIC, the invoice number as reference, no debit announced`() {
        listOf(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSendChannel.E_INVOICE).forEach { channel ->
            val message = sentInvoice(invoiceEmail(channel, BillingInvoiceSettlement.TRANSFER))
            val html = htmlOf(message)

            assertEquals("Votre facture CommonLink de décembre 2026 : 1\u00A0096,00\u00A0€ à régler par virement", message.subject)
            listOf(
                "Montant : <strong>1\u00A0096,00\u00A0€ TTC</strong> (8 % HT des dons encaissés en décembre 2026, soit 11\u00A0416,67\u00A0€, plus la TVA).",
                "Cette facture se règle par virement, au plus tard le <strong>vendredi 15 janvier 2027</strong> :",
                "<li>Bénéficiaire : CommonLink</li>",
                "<li>IBAN : $ourIban</li>",
                "<li>BIC : QNTOFRP1XXX</li>",
                "<li>Référence à indiquer : <strong>F-2027-001</strong></li>",
            ).forEach { assertTrue(html.contains(it), "$channel missing: $it\n$html") }
            assertFalse(html.contains("Prélèvement :"), html)
            assertFalse(html.contains("prélevé"), html)
            assertFalse(html.contains(associationMaskedIban), html)
            assertEquals(channel == BillingInvoiceSendChannel.EMAIL, attachments(message).isNotEmpty(), channel.name)
        }
    }

    @Test
    fun `monthly invoice - vocabulary checked on the subject and body of each of the eight versions (date kept or moved)`() {
        BillingInvoiceSendChannel.entries.forEach { channel ->
            BillingInvoiceSettlement.entries.forEach { settlement ->
                listOf(LocalDate.of(2027, 1, 15), LocalDate.of(2027, 2, 15)).forEach { date ->
                    val message = sentInvoice(invoiceEmail(channel, settlement, date))
                    assertVocabulary(message.subject, "$channel/$settlement/$date subject")
                    assertVocabulary(htmlOf(message), "$channel/$settlement/$date body")
                }
            }
        }
    }

    @Test
    fun `monthly invoice - date moved - subject, blocks and one sentence give the new date, the printed due date, no penalty`() {
        val debit = sentInvoice(invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT, LocalDate.of(2027, 2, 15)))
        val debitHtml = htmlOf(debit)
        assertEquals(
            "Votre facture CommonLink de décembre 2026 : prélèvement de 1\u00A0096,00\u00A0€ le lundi 15 février 2027",
            debit.subject,
        )
        val sentence = "L'échéance imprimée sur la facture est le 15/01/2027 ; pour vous laisser au moins 10 jours de préavis, " +
            "elle est reportée au lundi 15 février 2027, sans pénalité."
        listOf("Prélèvement : <strong>le lundi 15 février 2027</strong>, sur le compte $associationMaskedIban.", sentence)
            .forEach { assertTrue(debitHtml.contains(it), "missing: $it\n$debitHtml") }
        assertFalse(debitHtml.contains("vendredi 15 janvier 2027"), debitHtml)

        val transferHtml = htmlOf(sentInvoice(invoiceEmail(BillingInvoiceSendChannel.E_INVOICE, BillingInvoiceSettlement.TRANSFER, LocalDate.of(2027, 2, 15))))
        listOf("au plus tard le <strong>lundi 15 février 2027</strong> :", sentence)
            .forEach { assertTrue(transferHtml.contains(it), "missing: $it\n$transferHtml") }

        val kept = htmlOf(sentInvoice(invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT)))
        assertFalse(kept.contains("reportée"), "no sentence while the due date is kept\n$kept")
        assertFalse(kept.contains("pénalité"), kept)
    }

    @Test
    fun `monthly invoice - an inconsistent e-mail is refused at construction, toString prints no address nor IBAN`() {
        val email = invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.TRANSFER)
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.TRANSFER, LocalDate.of(2027, 1, 14))
        }

        assertFalse(email.toString().contains("@"))
        assertFalse(email.toString().contains(ourIban))
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            MonthlyInvoiceEmail(
                "c@asso.example", "F-1", YearMonth.of(2026, 12), BigDecimal("10.42"), BigDecimal("0.0800"), BigDecimal("1.00"),
                LocalDate.of(2027, 1, 15), LocalDate.of(2027, 1, 15),
                BillingInvoiceSendChannel.E_INVOICE, BillingInvoiceSettlement.DIRECT_DEBIT, "RUM", "FR76 •••• 4521",
                "FR77ZZZ8B4614", ourIban, null, null, null, "https://app.example/fr/dashboard/association/billing",
            )
        }
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            MonthlyInvoiceEmail(
                "c@asso.example", "F-1", YearMonth.of(2026, 12), BigDecimal("10.42"), BigDecimal("0.0800"), BigDecimal("1.00"),
                LocalDate.of(2027, 1, 15), LocalDate.of(2027, 1, 15),
                BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.TRANSFER, null, null,
                "FR77ZZZ8B4614", ourIban, null, null, null, "https://app.example/fr/dashboard/association/billing",
            )
        }
    }

    /** The HTML body of [part], descending into multipart containers (the receipt mail carries an attachment). */
    private fun htmlOf(part: Part): String = when (val content = part.content) {
        is String -> if (part.isMimeType("text/html")) content else ""
        is Multipart -> (0 until content.count).joinToString("") { htmlOf(content.getBodyPart(it)) }
        else -> ""
    }

    /** Sends the reminder [email] on a real [MimeMessage] and returns it, saved. */
    private fun sentReminder(email: DirectDebitReminderEmail): MimeMessage {
        every { env.activeProfiles } returns arrayOf("prod")
        val sent = mutableListOf<MimeMessage>()
        val realSender: JavaMailSender = mockk()
        every { realSender.createMimeMessage() } answers { MimeMessage(Session.getInstance(Properties())).also { sent += it } }
        every { realSender.send(any<MimeMessage>()) } returns Unit
        SmtpEmailService(realSender, from, env).sendDirectDebitReminder(email)
        return sent.single().apply { saveChanges() }
    }

    private fun reminder(vararg amounts: String) = DirectDebitReminderEmail(
        recipient = "contact@asso.example",
        collectionDate = LocalDate.of(2027, 1, 15),
        invoices = amounts.mapIndexed { i, amount ->
            DirectDebitReminderEmail.Invoice("F-2027-00${i + 1}", YearMonth.of(2026, 12).minusMonths(i.toLong()), BigDecimal(amount))
        },
        uniqueMandateReference = "01M908RXWQY8Z6F7X5V9H5W0SC",
        maskedIban = associationMaskedIban,
    )

    @Test
    fun `debit reminder - two invoices - Julian's e-mail 2 word for word, no ICS, no link, never our IBAN`() {
        val message = sentReminder(reminder("96.00", "4.80"))
        val html = htmlOf(message)

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("Rappel : prélèvement de 100,80\u00A0€ le vendredi 15 janvier 2027", message.subject)
        listOf(
            "<p>Bonjour,</p>",
            "<p>Le vendredi 15 janvier 2027, nous prélèverons <strong>100,80\u00A0€</strong> sur le compte " +
                "$associationMaskedIban (mandat de prélèvement RUM 01M908RXWQY8Z6F7X5V9H5W0SC) :</p>",
            "<li>facture n° F-2027-001 (décembre 2026) : 96,00\u00A0€</li>",
            "<li>facture n° F-2027-002 (novembre 2026) : 4,80\u00A0€</li>",
            "<p>Pensez à approvisionner le compte d'ici là.</p>",
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        listOf(ourIban, "ICS", "Total", "href=\"https://app", "Merci de").forEach { assertFalse(html.contains(it), "unexpected: $it\n$html") }
        assertEquals(1, html.split(SmtpEmailService.BILLING_SIGNATURE_HTML).size - 1)
        assertVocabulary(message.subject, "reminder subject")
        assertVocabulary(html, "reminder body")
    }

    @Test
    fun `debit reminder - one invoice - one line, toString prints no address nor account`() {
        val email = reminder("96.00")
        val html = htmlOf(sentReminder(email))

        assertTrue(html.contains("nous prélèverons <strong>96,00\u00A0€</strong>"), html)
        assertTrue(html.contains("<li>facture n° F-2027-001 (décembre 2026) : 96,00\u00A0€</li>"), html)
        assertFalse(email.toString().contains("contact@") || email.toString().contains(associationMaskedIban))
    }

    @Test
    fun `monthly invoice - the direct debit block announces the reminder 5 days before, the transfer block does not`() {
        val debit = htmlOf(sentInvoice(invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT)))
        val transfer = htmlOf(sentInvoice(invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.TRANSFER)))

        assertTrue(debit.contains("Nous vous enverrons un rappel 5 jours avant."), debit)
        assertFalse(transfer.contains("rappel"), transfer)
    }

    /** Sends [send] on a real [MimeMessage] and returns it, saved. */
    private fun sentWith(send: (SmtpEmailService) -> Unit): MimeMessage {
        every { env.activeProfiles } returns arrayOf("prod")
        val sent = mutableListOf<MimeMessage>()
        val realSender: JavaMailSender = mockk()
        every { realSender.createMimeMessage() } answers { MimeMessage(Session.getInstance(Properties())).also { sent += it } }
        every { realSender.send(any<MimeMessage>()) } returns Unit
        send(SmtpEmailService(realSender, from, env))
        return sent.single().apply { saveChanges() }
    }

    private fun notice(
        kind: BillingInvoiceNoticeKind,
        anotherAccount: Boolean = false,
        alongside: YearMonth? = null,
    ) = DebitNoticeEmail(
        recipient = "contact@asso.example",
        kind = kind,
        invoiceNumber = "F-2027-001",
        billedMonth = YearMonth.of(2026, 12),
        totalAmount = BigDecimal("96.00"),
        collectionDate = if (kind == BillingInvoiceNoticeKind.POSTPONED) LocalDate.of(2027, 2, 15) else LocalDate.of(2027, 1, 26),
        maskedIban = associationMaskedIban,
        uniqueMandateReference = "01M908RXWQY8Z6F7X5V9H5W0SC",
        asksForAnotherAccount = anotherAccount,
        alongsideMonth = alongside,
        transferDeadline = if (kind == BillingInvoiceNoticeKind.POSTPONED) LocalDate.of(2027, 2, 8) else null,
        invoicesPageUrl = if (kind == BillingInvoiceNoticeKind.POSTPONED) "https://app.example.org/fr/dashboard/association" else null,
    )

    private fun transferDue() = TransferDueEmail(
        recipient = "contact@asso.example",
        invoiceNumber = "F-2027-001",
        billedMonth = YearMonth.of(2026, 12),
        totalAmount = BigDecimal("96.00"),
        failedCollectionDate = LocalDate.of(2027, 2, 15),
        creditorIban = ourIban,
        creditorBic = "QNTOFRP1XXX",
    )

    private val contest = "<p>Si vous contestez le montant de cette facture, écrivez-nous à finances@common-link.org : " +
        "nous ne la présenterons pas avant de vous avoir répondu.</p>"

    @Test
    fun `debit refused - Julian's e-mail 3 word for word, new date in bold, never our IBAN`() {
        val message = sentWith { it.sendDebitNotice(notice(BillingInvoiceNoticeKind.REFUSED)) }
        val html = htmlOf(message)

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("Prélèvement refusé : nouvelle présentation le mardi 26 janvier 2027", message.subject)
        listOf(
            "<p>Bonjour,</p>",
            "<p>Votre banque a refusé le prélèvement de 96,00\u00A0€ pour la facture CommonLink n° F-2027-001 (décembre 2026).</p>",
            "<p>Nous le présenterons à nouveau <strong>le mardi 26 janvier 2027</strong>, pour le même montant, sur le compte " +
                "$associationMaskedIban (mandat de prélèvement RUM 01M908RXWQY8Z6F7X5V9H5W0SC). Pensez à approvisionner le compte d'ici là.</p>",
            contest,
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        listOf(ourIban, "indiquez-en un autre", "href=\"https://app").forEach { assertFalse(html.contains(it), "unexpected: $it\n$html") }
        assertEquals(1, html.split(SmtpEmailService.BILLING_SIGNATURE_HTML).size - 1)
        assertVocabulary(message.subject, "e-mail 3 subject")
        assertVocabulary(html, "e-mail 3 body")
    }

    @Test
    fun `debit refused on an account that can no longer be debited - e-mail 3 asks for another account`() {
        val html = htmlOf(sentWith { it.sendDebitNotice(notice(BillingInvoiceNoticeKind.REFUSED, anotherAccount = true)) })

        assertTrue(
            html.contains(
                "<p>Votre banque indique que ce compte ne peut plus être prélevé : indiquez-en un autre dans Paramètres, " +
                    "onglet « Mandat de prélèvement », avant cette date.</p>",
            ),
            html,
        )
        assertVocabulary(html, "e-mail 3 body with the addition")
    }

    @Test
    fun `debit refunded - Julian's e-mail 4 word for word`() {
        val message = sentWith { it.sendDebitNotice(notice(BillingInvoiceNoticeKind.REFUNDED)) }
        val html = htmlOf(message)

        assertEquals("Prélèvement remboursé : nouvelle présentation le mardi 26 janvier 2027", message.subject)
        listOf(
            "<p>Votre banque vous a remboursé le prélèvement de 96,00\u00A0€ de la facture CommonLink n° F-2027-001 (décembre 2026). Cette facture reste due.</p>",
            "<p>Nous présenterons à nouveau le prélèvement <strong>le mardi 26 janvier 2027</strong>, sur le compte " +
                "$associationMaskedIban (mandat de prélèvement RUM 01M908RXWQY8Z6F7X5V9H5W0SC).</p>",
            contest,
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        assertFalse(html.contains(ourIban), html)
        assertVocabulary(message.subject, "e-mail 4 subject")
        assertVocabulary(html, "e-mail 4 body")
    }

    @Test
    fun `postponed - Julian's e-mail 5 word for word, with the other invoice of the day, deadline and Billing link`() {
        val message = sentWith { it.sendDebitNotice(notice(BillingInvoiceNoticeKind.POSTPONED, alongside = YearMonth.of(2027, 1))) }
        val html = htmlOf(message)

        assertEquals("Facture n° F-2027-001 : prélèvement reporté au lundi 15 février 2027", message.subject)
        listOf(
            "<p>La nouvelle présentation du prélèvement de 96,00\u00A0€ pour la facture CommonLink n° F-2027-001 (décembre 2026) " +
                "n'a pas abouti.</p>",
            "<p>Nous le reportons au prélèvement <strong>du lundi 15 février 2027</strong>, sur le compte $associationMaskedIban, " +
                "avec votre facture de janvier 2027. Vous recevrez un rappel 5 jours avant.</p>",
            "<p>Vous pouvez aussi la régler plus tôt par virement, au plus tard le lundi 8 février 2027 : les coordonnées et la " +
                "référence sont dans le détail de la facture, rubrique Facturation : " +
                "<a href=\"https://app.example.org/fr/dashboard/association\">https://app.example.org/fr/dashboard/association</a></p>",
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        listOf(ourIban, "finances@").forEach { assertFalse(html.contains(it), "unexpected: $it\n$html") }
        assertVocabulary(message.subject, "e-mail 5 subject")
        assertVocabulary(html, "e-mail 5 body")

        val alone = htmlOf(sentWith { it.sendDebitNotice(notice(BillingInvoiceNoticeKind.POSTPONED)) })
        assertTrue(alone.contains("sur le compte $associationMaskedIban. Vous recevrez un rappel 5 jours avant.</p>"), alone)
    }

    @Test
    fun `retry through no fault of the association - text B1, new date in bold, nothing to do, never a transfer nor our IBAN`() {
        val message = sentWith { it.sendDebitNotice(notice(BillingInvoiceNoticeKind.RETRY)) }
        val html = htmlOf(message)

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("Facture n° F-2027-001 : prélèvement reporté au mardi 26 janvier 2027", message.subject)
        listOf(
            "<p>Bonjour,</p>",
            "<p>Le prélèvement de 96,00\u00A0€ pour la facture CommonLink n° F-2027-001 (décembre 2026) n'a pas pu être présenté, " +
                "pour une raison qui ne dépend pas de vous.</p>",
            "<p>Nous le présenterons <strong>le mardi 26 janvier 2027</strong>, pour le même montant, sur le compte " +
                "$associationMaskedIban (mandat de prélèvement RUM 01M908RXWQY8Z6F7X5V9H5W0SC). Vous n'avez rien à faire.</p>",
            contest,
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        listOf(ourIban, "virement", "Votre banque", "href=\"https://app").forEach { assertFalse(html.contains(it), "unexpected: $it\n$html") }
        assertEquals(1, html.split(SmtpEmailService.BILLING_SIGNATURE_HTML).size - 1)
        assertVocabulary(message.subject, "retry subject")
        assertVocabulary(html, "retry body")
    }

    @Test
    fun `retry on the day another invoice is debited - « avec votre facture de … » after the mandate (Klem, 16-12)`() {
        val html = htmlOf(sentWith { it.sendDebitNotice(notice(BillingInvoiceNoticeKind.RETRY, alongside = YearMonth.of(2027, 1))) })

        assertTrue(
            html.contains(
                "<p>Nous le présenterons <strong>le mardi 26 janvier 2027</strong>, pour le même montant, sur le compte " +
                    "$associationMaskedIban (mandat de prélèvement RUM 01M908RXWQY8Z6F7X5V9H5W0SC), avec votre facture de " +
                    "janvier 2027. Vous n'avez rien à faire.</p>",
            ),
            html,
        )
        assertVocabulary(html, "retry body alongside")
    }

    @Test
    fun `transfer due after the postponement failed - Julian's e-mail 6 A word for word, our IBAN, reference in bold`() {
        val message = sentWith { it.sendTransferDue(transferDue()) }
        val html = htmlOf(message)

        assertEquals("Facture n° F-2027-001 à régler par virement", message.subject)
        listOf(
            "<p>Le prélèvement du lundi 15 février 2027 pour la facture CommonLink n° F-2027-001 " +
                "(décembre 2026), d'un montant de 96,00\u00A0€, n'a pas abouti. Nous ne la présenterons plus en prélèvement.</p>",
            "<p>Cette facture se règle par virement :</p>",
            "<li>Bénéficiaire : CommonLink</li>",
            "<li>IBAN : $ourIban</li>",
            "<li>BIC : QNTOFRP1XXX</li>",
            "<li>Montant : 96,00\u00A0€</li>",
            "<li>Référence à indiquer : <strong>F-2027-001</strong></li>",
            "<p>Avec cette référence, la facture passera à « Réglée » dans votre espace dès l'arrivée du virement. " +
                "Pour toute question : finances@common-link.org.</p>",
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        assertVocabulary(message.subject, "e-mail 6 subject")
        assertVocabulary(html, "e-mail 6 A body")
    }

    @Test
    fun `transfer due - e-mail 6 B removed by Julian (15-12), toString prints no address nor IBAN`() {
        val email = transferDue()
        val html = htmlOf(sentWith { it.sendTransferDue(email) })

        assertFalse(html.contains("remboursé"), html)
        assertFalse(email.toString().contains("contact@") || email.toString().contains(ourIban))
        assertFalse(notice(BillingInvoiceNoticeKind.REFUSED).toString().contains(associationMaskedIban))
    }

    private fun mandateRevoked(suspended: Boolean, rejected: Boolean, invoices: Int) = MandateRevokedEmail(
        recipient = "contact@asso.example",
        revokedOn = LocalDate.of(2027, 3, 5),
        rejectedInvoiceNumber = if (rejected) "F-2027-002" else null,
        collectionSuspended = suspended,
        invoices = listOf(
            MandateRevokedEmail.Invoice("F-2027-001", YearMonth.of(2026, 12), BigDecimal("96.00")),
            MandateRevokedEmail.Invoice("F-2027-002", YearMonth.of(2027, 1), BigDecimal("1200.00")),
        ).take(invoices),
        creditorIban = if (invoices > 0) ourIban else null,
        creditorBic = if (invoices > 0) "QNTOFRP1XXX" else null,
    )

    private val newMandateSentence = "<p>Si vous signez un nouveau mandat de prélèvement avant de les avoir réglées, elles seront " +
        "prélevées le 15, au moins dix jours après la signature.</p>"

    @Test
    fun `mandate revoked with a campaign published and invoices due - Julian's e-mail 7 word for word, our IBAN, one line per invoice`() {
        val message = sentWith { it.sendMandateRevoked(mandateRevoked(suspended = true, rejected = false, invoices = 2)) }
        val html = htmlOf(message)

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("Mandat de prélèvement révoqué : collecte suspendue", message.subject)
        listOf(
            "<p>Bonjour,</p>",
            "<p>Votre mandat de prélèvement a été révoqué le vendredi 5 mars 2027.</p>",
            "<p>La collecte de vos campagnes est suspendue jusqu'à la signature d'un nouveau mandat de prélèvement, " +
                "dans Paramètres, onglet « Mandat de prélèvement ».</p>",
            "<p>Ces factures se règlent par virement, un virement par facture avec sa référence :</p>",
            "<tr><th>Facture</th><th>Mois</th><th>Montant</th><th>Référence à indiquer</th></tr>",
            "<tr><td>F-2027-001</td><td>décembre 2026</td><td>96,00\u00A0€</td><td><strong>F-2027-001</strong></td></tr>",
            "<tr><td>F-2027-002</td><td>janvier 2027</td><td>1\u00A0200,00\u00A0€</td><td><strong>F-2027-002</strong></td></tr>",
            "<li>Bénéficiaire : CommonLink</li>",
            "<li>IBAN : $ourIban</li>",
            "<li>BIC : QNTOFRP1XXX</li>",
            newMandateSentence,
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        assertTrue(html.indexOf("révoqué le") < html.indexOf("collecte de vos campagnes"), html)
        assertTrue(html.indexOf("collecte de vos campagnes") < html.indexOf("Ces factures"), html)
        assertVocabulary(message.subject, "e-mail 7 subject")
        assertVocabulary(html, "e-mail 7 body")
    }

    @Test
    fun `mandate revoked without a campaign published - subject of the invoices to pay, no suspension paragraph`() {
        val message = sentWith { it.sendMandateRevoked(mandateRevoked(suspended = false, rejected = false, invoices = 1)) }
        val html = htmlOf(message)

        assertEquals("Mandat de prélèvement révoqué : factures à régler par virement", message.subject)
        assertFalse(html.contains("collecte de vos campagnes"), html)
        assertTrue(html.contains(newMandateSentence), html)
        assertTrue(html.contains("<li>IBAN : $ourIban</li>"), html)
    }

    @Test
    fun `mandate revoked learned from a rejection, nothing due - rejection opening, no invoice, never our IBAN`() {
        val email = mandateRevoked(suspended = true, rejected = true, invoices = 0)
        val html = htmlOf(sentWith { it.sendMandateRevoked(email) })

        assertTrue(
            html.contains(
                "<p>Votre banque a rejeté le prélèvement de la facture n° F-2027-002 : votre mandat de prélèvement n'est plus utilisable.</p>",
            ),
            html,
        )
        assertFalse(html.contains("révoqué le"), html)
        assertFalse(html.contains("Ces factures"), html)
        assertFalse(html.contains(ourIban), html)
        assertFalse(html.contains(newMandateSentence), html)
        assertVocabulary(html, "e-mail 7 rejection body")
        assertFalse(email.toString().contains("contact@"))
    }

    private fun collectionSuspended(numbers: List<String>, byTransfer: Boolean = true) = CollectionSuspendedEmail(
        recipient = "contact@asso.example",
        formalNoticeSentOn = LocalDate.of(2027, 3, 1),
        suspendedOn = LocalDate.of(2027, 3, 16),
        invoiceNumbers = numbers,
        byTransfer = byTransfer,
        invoicesPageUrl = "https://app.example.org/fr/dashboard/association/billing",
    )

    /** The paragraphs of a billing e-mail, before its signature. */
    private fun bodyOf(message: MimeMessage): String = htmlOf(message).substringBefore(SmtpEmailService.BILLING_SIGNATURE_HTML).trim()

    @Test
    fun `collection suspended - Julian's text of 17-12 word for word, several invoices to pay by transfer`() {
        val message = sentWith { it.sendCollectionSuspended(collectionSuspended(listOf("F-2026-011", "F-2026-012", "F-2027-001"))) }

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("La collecte de vos campagnes est suspendue", message.subject)
        val url = "https://app.example.org/fr/dashboard/association/billing"
        assertEquals(
            listOf(
                "<p>Bonjour,</p>",
                "<p>Comme annoncé dans notre message du lundi 1 mars 2027, la collecte de vos campagnes est suspendue depuis le " +
                    "mardi 16 mars 2027 : les factures n° F-2026-011, F-2026-012 et F-2027-001 restent à régler.</p>",
                "<p>Vos campagnes restent en ligne, mais les dons ne sont plus acceptés.</p>",
                "<p>La collecte reprend dès leur règlement par virement, avec les coordonnées indiquées dans le détail de chaque " +
                    "facture : <a href=\"$url\">$url</a>.</p>",
                "<p>Pour en parler : finances@common-link.org.</p>",
            ).joinToString("\n"),
            bodyOf(message),
        )
        assertVocabulary(bodyOf(message), "collection suspended body")
        assertFalse(Regex("impay", RegexOption.IGNORE_CASE).containsMatchIn(message.subject + htmlOf(message)))
    }

    @Test
    fun `collection suspended - one invoice in the singular, and without the transfer once taken up on a new mandate`() {
        val url = "https://app.example.org/fr/dashboard/association/billing"
        val link = "<a href=\"$url\">$url</a>"
        val single = bodyOf(sentWith { it.sendCollectionSuspended(collectionSuspended(listOf("F-2026-011"))) })
        assertTrue(single.contains(" : la facture n° F-2026-011 reste à régler.</p>"), single)
        assertTrue(
            single.contains("<p>La collecte reprend dès son règlement par virement, avec les coordonnées indiquées dans le détail de chaque facture : $link.</p>"),
            single,
        )

        val singleTakenUp = bodyOf(sentWith { it.sendCollectionSuspended(collectionSuspended(listOf("F-2026-011"), byTransfer = false)) })
        assertTrue(singleTakenUp.contains("<p>La collecte reprend dès son règlement : $link.</p>"), singleTakenUp)
        val takenUp = bodyOf(sentWith { it.sendCollectionSuspended(collectionSuspended(listOf("F-2026-011", "F-2026-012"), byTransfer = false)) })
        assertTrue(takenUp.contains("les factures n° F-2026-011 et F-2026-012 restent à régler."), takenUp)
        assertTrue(takenUp.contains("<p>La collecte reprend dès leur règlement : $link.</p>"), takenUp)
        listOf(singleTakenUp, takenUp).forEach { assertFalse(it.contains("virement"), it) }
    }

    @Test
    fun `collection suspended - the values are HTML-escaped`() {
        val body = bodyOf(sentWith { it.sendCollectionSuspended(collectionSuspended(listOf("F<1>"))) })
        assertTrue(body.contains("la facture n° F&lt;1&gt; reste à régler"), body)
    }

    @Test
    fun `collection resumed - Julian's text of 17-12 word for word`() {
        val message = sentWith { it.sendCollectionResumed(CollectionResumedEmail("contact@asso.example")) }

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("La collecte de vos campagnes reprend", message.subject)
        assertEquals(
            "<p>Bonjour,</p>\n<p>La collecte de vos campagnes reprend : vos donateurs peuvent de nouveau faire un don.</p>",
            bodyOf(message),
        )
        assertVocabulary(bodyOf(message), "collection resumed body")
    }

    private fun mandateSigned(invoices: Int, resumed: Boolean = false) = MandateSignedEmail(
        recipient = "contact@asso.example",
        signedOn = LocalDate.of(2027, 3, 4),
        collectionDate = LocalDate.of(2027, 4, 15),
        maskedIban = "FR76 •••• •••• •••• •••• 0143",
        collectionResumed = resumed,
        invoices = listOf(
            MandateSignedEmail.Invoice("F-2027-001", YearMonth.of(2026, 12), BigDecimal("96.00")),
            MandateSignedEmail.Invoice("F-2027-002", YearMonth.of(2027, 1), BigDecimal("1200.00")),
        ).take(invoices),
    )

    @Test
    fun `new mandate with two invoices due - Julian's text word for word, date in bold, masked account, no RUM, never our IBAN`() {
        val email = mandateSigned(invoices = 2)
        val message = sentWith { it.sendMandateSigned(email) }
        val html = htmlOf(message)

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("Mandat de prélèvement signé : vos factures dues seront prélevées le jeudi 15 avril 2027", message.subject)
        listOf(
            "<p>Bonjour,</p>",
            "<p>Votre mandat de prélèvement a été signé le jeudi 4 mars 2027.</p>",
            "<p>Vos factures encore dues seront prélevées le <strong>jeudi 15 avril 2027</strong>, sur le compte " +
                "FR76 •••• •••• •••• •••• 0143 :</p>",
            "<li>facture n° F-2027-001 (décembre 2026) : 96,00\u00A0€</li>",
            "<li>facture n° F-2027-002 (janvier 2027) : 1\u00A0200,00\u00A0€</li>",
            "<p>Vous recevrez un rappel 5 jours avant.</p>",
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        assertFalse(html.contains("La collecte de vos campagnes reprend."), html)
        assertFalse(html.contains("RUM"), html)
        assertFalse(html.contains(ourIban), html)
        assertVocabulary(message.subject, "new mandate subject")
        assertVocabulary(html, "new mandate body")
        assertFalse(email.toString().contains("contact@") || email.toString().contains("0143"))
    }

    @Test
    fun `new mandate after a revocation that suspended the collection - it resumes, an empty e-mail refused`() {
        val html = htmlOf(sentWith { it.sendMandateSigned(mandateSigned(invoices = 1, resumed = true)) })

        assertTrue(html.contains("<p>Votre mandat de prélèvement a été signé le jeudi 4 mars 2027.</p>\n<p>La collecte de vos campagnes reprend.</p>"), html)
        assertTrue(html.contains("<li>facture n° F-2027-001 (décembre 2026) : 96,00\u00A0€</li>"), html)
        assertThrows(IllegalArgumentException::class.java) { mandateSigned(invoices = 0) }
    }

    @Test
    fun `mandate revoked e-mail refuses to announce nothing, or invoices without our IBAN`() {
        assertThrows(IllegalArgumentException::class.java) { mandateRevoked(suspended = false, rejected = false, invoices = 0) }
        assertThrows(IllegalArgumentException::class.java) {
            MandateRevokedEmail(
                "contact@asso.example", LocalDate.of(2027, 3, 5), null, false,
                listOf(MandateRevokedEmail.Invoice("F-2027-001", YearMonth.of(2026, 12), BigDecimal("96.00"))), null, null,
            )
        }
    }
}
