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
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
        )
        assertEquals(
            EmailService::class.java.declaredMethods.size,
            sends.size,
            "A mail was added to EmailService: add it to this test",
        )

        sends.forEach { (name, send) ->
            send()
            val html = htmlOf(sent.last().apply { saveChanges() })
            assertEquals(1, html.split(SmtpEmailService.SIGNATURE_HTML).size - 1, "$name: signature count")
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
        totalAmount = BigDecimal("1096.00"),
        dueDate = LocalDate.of(2027, 1, 15),
        settlementDate = settlementDate,
        channel = channel,
        settlement = settlement,
        uniqueMandateReference = if (settlement == BillingInvoiceSettlement.DIRECT_DEBIT) "01M908RXWQY8Z6F7X5V9H5W0SC" else null,
        maskedIban = if (settlement == BillingInvoiceSettlement.DIRECT_DEBIT) associationMaskedIban else null,
        creditorName = "CommonLink SAS",
        creditorIcs = "FR77ZZZ8B4614",
        creditorIban = if (settlement == BillingInvoiceSettlement.TRANSFER) ourIban else null,
        creditorBic = if (settlement == BillingInvoiceSettlement.TRANSFER) "QNTOFRP1XXX" else null,
        dashboardUrl = "https://app.example.org/fr/dashboard/association",
        pdfFileName = if (channel == BillingInvoiceSendChannel.EMAIL) "facture-F-2027-001.pdf" else null,
        pdfBytes = if (channel == BillingInvoiceSendChannel.EMAIL) byteArrayOf(1, 2, 3) else null,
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
     * check must catch): never « commission », never « reçu », never « mandat » alone.
     */
    private fun assertVocabulary(text: String, label: String) {
        assertFalse(Regex("commission", RegexOption.IGNORE_CASE).containsMatchIn(text), "$label: « commission »\n$text")
        assertFalse(Regex("reçu", RegexOption.IGNORE_CASE).containsMatchIn(text), "$label: « reçu »\n$text")
        assertFalse(Regex("mandat(?! de prélèvement)", RegexOption.IGNORE_CASE).containsMatchIn(text), "$label: « mandat » alone\n$text")
    }

    @Test
    fun `monthly invoice - PDF version with a direct debit - subject, amount, date, masked account, RUM, ICS, PDF attached`() {
        val message = sentInvoice(invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT))
        val html = htmlOf(message)

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("Votre facture CommonLink de décembre 2026 : prélèvement de 1\u00A0096,00\u00A0€ le 15/01/2027", message.subject)
        listOf(
            "Votre facture CommonLink n° F-2027-001 (décembre 2026) est jointe à cet e-mail.",
            "Montant : 1\u00A0096,00\u00A0€ TTC.",
            "Prélèvement : le vendredi 15 janvier 2027, sur le compte $associationMaskedIban.",
            "Mandat de prélèvement : référence (RUM) 01M908RXWQY8Z6F7X5V9H5W0SC ; créancier CommonLink SAS, identifiant créancier SEPA (ICS) FR77ZZZ8B4614.",
            "Vous n'avez rien à faire : le montant sera prélevé à cette date.",
            "Votre espace CommonLink : <a href=\"https://app.example.org/fr/dashboard/association\">",
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        assertFalse(html.contains(ourIban), "our IBAN only in the transfer block")
        assertFalse(html.contains("virement"), html)
        val attachment = attachments(message).single()
        assertEquals("facture-F-2027-001.pdf", attachment.fileName)
        assertTrue(attachment.isMimeType("application/pdf"))
        assertEquals(1, html.split(SmtpEmailService.SIGNATURE_HTML).size - 1)
    }

    @Test
    fun `monthly invoice - e-invoicing version with a direct debit - no attachment, sent by the network, not transmitted`() {
        val message = sentInvoice(invoiceEmail(BillingInvoiceSendChannel.E_INVOICE, BillingInvoiceSettlement.DIRECT_DEBIT))
        val html = htmlOf(message)

        assertTrue(
            html.contains(
                "Votre facture CommonLink n° F-2027-001 (décembre 2026) vous est envoyée par le réseau de la facture " +
                    "électronique, sur votre plateforme de facturation.",
            ),
            html,
        )
        assertFalse(html.contains("transmise"), "Qonto only accepted the sending: never « a été transmise »")
        assertFalse(html.contains("jointe"), html)
        assertTrue(attachments(message).isEmpty())
        assertTrue(html.contains("Prélèvement : le vendredi 15 janvier 2027"), html)
        assertFalse(html.contains(ourIban), html)
    }

    @Test
    fun `monthly invoice - transfer block - our IBAN, BIC, the invoice number as reference, no debit announced`() {
        listOf(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSendChannel.E_INVOICE).forEach { channel ->
            val message = sentInvoice(invoiceEmail(channel, BillingInvoiceSettlement.TRANSFER))
            val html = htmlOf(message)

            assertEquals("Votre facture CommonLink de décembre 2026 : 1\u00A0096,00\u00A0€ à régler par virement", message.subject)
            listOf(
                "Montant : 1\u00A0096,00\u00A0€ TTC, à régler par virement au plus tard le vendredi 15 janvier 2027.",
                "Bénéficiaire : CommonLink SAS ; IBAN $ourIban ; BIC QNTOFRP1XXX ; référence à indiquer : F-2027-001.",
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
        assertEquals("Votre facture CommonLink de décembre 2026 : prélèvement de 1\u00A0096,00\u00A0€ le 15/02/2027", debit.subject)
        val sentence = "L'échéance imprimée sur la facture est le 15/01/2027 ; pour vous laisser au moins 10 jours de préavis, " +
            "elle est reportée au lundi 15 février 2027, sans pénalité."
        listOf("Prélèvement : le lundi 15 février 2027, sur le compte $associationMaskedIban.", sentence)
            .forEach { assertTrue(debitHtml.contains(it), "missing: $it\n$debitHtml") }
        assertFalse(debitHtml.contains("vendredi 15 janvier 2027"), debitHtml)

        val transferHtml = htmlOf(sentInvoice(invoiceEmail(BillingInvoiceSendChannel.E_INVOICE, BillingInvoiceSettlement.TRANSFER, LocalDate.of(2027, 2, 15))))
        listOf("à régler par virement au plus tard le lundi 15 février 2027.", sentence)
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
                "c@asso.example", "F-1", YearMonth.of(2026, 12), BigDecimal("1.00"), LocalDate.of(2027, 1, 15), LocalDate.of(2027, 1, 15),
                BillingInvoiceSendChannel.E_INVOICE, BillingInvoiceSettlement.DIRECT_DEBIT, "RUM", "FR76 •••• 4521",
                "CommonLink SAS", "FR77ZZZ8B4614", ourIban, null, "https://app.example.org", null, null,
            )
        }
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            MonthlyInvoiceEmail(
                "c@asso.example", "F-1", YearMonth.of(2026, 12), BigDecimal("1.00"), LocalDate.of(2027, 1, 15), LocalDate.of(2027, 1, 15),
                BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.TRANSFER, null, null,
                "CommonLink SAS", "FR77ZZZ8B4614", ourIban, null, "https://app.example.org", null, null,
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
        creditorName = "CommonLink SAS",
        creditorIcs = "FR77ZZZ8B4614",
        dashboardUrl = "https://app.example.org/fr/dashboard/association",
    )

    @Test
    fun `debit reminder - two invoices - subject with the total and long date, one line each, account, RUM, ICS, never our IBAN`() {
        val message = sentReminder(reminder("96.00", "4.80"))
        val html = htmlOf(message)

        assertEquals(listOf("contact@asso.example"), message.allRecipients.map { it.toString() })
        assertEquals("Rappel : prélèvement de 100,80\u00A0€ le vendredi 15 janvier 2027", message.subject)
        listOf(
            "Le vendredi 15 janvier 2027, nous prélèverons sur le compte $associationMaskedIban",
            "référence (RUM) 01M908RXWQY8Z6F7X5V9H5W0SC",
            "identifiant créancier SEPA (ICS) FR77ZZZ8B4614",
            "facture n° F-2027-001 (décembre 2026) : 96,00\u00A0€ TTC",
            "facture n° F-2027-002 (novembre 2026) : 4,80\u00A0€ TTC",
            "Total : 100,80\u00A0€, en un prélèvement par facture.",
            "Merci de vérifier que le compte est suffisamment approvisionné à cette date.",
        ).forEach { assertTrue(html.contains(it), "missing: $it\n$html") }
        assertFalse(html.contains(ourIban))
        assertEquals(1, html.split(SmtpEmailService.SIGNATURE_HTML).size - 1)
        assertVocabulary(message.subject, "reminder subject")
        assertVocabulary(html.substringBefore(SmtpEmailService.SIGNATURE_HTML), "reminder body")
    }

    @Test
    fun `debit reminder - one invoice - no « one debit per invoice », toString prints no address nor account`() {
        val email = reminder("96.00")
        val html = htmlOf(sentReminder(email))

        assertTrue(html.contains("Total : 96,00\u00A0€."), html)
        assertFalse(html.contains("un prélèvement par facture"), html)
        assertFalse(email.toString().contains("contact@") || email.toString().contains(associationMaskedIban))
    }

    @Test
    fun `monthly invoice - the direct debit block announces the reminder 5 days before, the transfer block does not`() {
        val debit = htmlOf(sentInvoice(invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT)))
        val transfer = htmlOf(sentInvoice(invoiceEmail(BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.TRANSFER)))

        assertTrue(debit.contains("Un rappel vous sera envoyé 5 jours avant le prélèvement."), debit)
        assertFalse(transfer.contains("rappel"), transfer)
    }
}
