package org.commonlink.service

import jakarta.mail.util.ByteArrayDataSource
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Profile
import org.springframework.core.env.Environment
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.stereotype.Service

@Service
@Profile("staging", "prod")
class SmtpEmailService(
    private val mailSender: JavaMailSender,
    @Value("\${app.mail.from}") private val from: String,
    private val env: Environment,
) : EmailService {

    private val logger = LoggerFactory.getLogger(javaClass)

    /**
     * True outside `prod`: a magic link is a bearer credential (it logs the caller in on its own),
     * so it is only ever written to the log on staging — never in production, where log access must
     * not double as account access.
     */
    private val logMagicLinks: Boolean = "prod" !in env.activeProfiles

    override fun sendEmailVerification(email: String, verificationUrl: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email)
        helper.setSubject("Vérifiez votre adresse email CommonLink")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Cliquez sur le lien ci-dessous pour vérifier votre adresse email (valable 24 heures) :</p>
            <p><a href="$verificationUrl">$verificationUrl</a></p>
            <p>Si vous n'êtes pas à l'origine de cette demande, ignorez cet e-mail.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendPasswordChanged(email: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email)
        helper.setSubject("Le mot de passe de votre compte CommonLink a été modifié")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Le mot de passe de votre compte CommonLink vient d'être modifié, et toutes vos sessions
            ont été déconnectées.</p>
            <p>Si vous êtes à l'origine de ce changement, aucune action n'est nécessaire.
            Dans le cas contraire, réinitialisez immédiatement votre mot de passe et contactez-nous.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendVerificationSubmittedToAdmin(associationName: String, recipientEmail: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("Nouveau dossier de vérification — $associationName")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>L'association <strong>$associationName</strong> vient de soumettre son dossier de vérification.</p>
            <p>Connectez-vous à l'interface d'administration CommonLink pour examiner les documents.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendVerificationApprovedToAssociation(associationName: String, recipientEmail: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("Votre dossier de vérification a été approuvé — CommonLink")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Nous avons le plaisir de vous informer que le dossier de vérification de l'association <strong>$associationName</strong> a été <strong>approuvé</strong>.</p>
            <p>Votre espace CommonLink est maintenant pleinement accessible. Vous pouvez dès à présent publier des campagnes et recevoir des dons suivis par CommonLink.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendVerificationRejectedToAssociation(associationName: String, recipientEmail: String, reason: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("Votre dossier de vérification a été rejeté — CommonLink")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Nous vous informons que le dossier de vérification de l'association <strong>$associationName</strong> a été <strong>rejeté</strong> pour le motif suivant :</p>
            <blockquote style="border-left:3px solid #ccc;margin:12px 0;padding:8px 16px;color:#555;">$reason</blockquote>
            <p>Vous pouvez corriger les documents concernés et soumettre à nouveau votre dossier depuis votre espace CommonLink.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendMagicLink(email: String, link: String) {
        // Logged before the send attempt so the link is captured even if mailSender.send() below
        // throws (SMTP misconfiguration, provider outage) — the one case "in case of a problem"
        // actually means something, per the request that introduced this.
        if (logMagicLinks) {
            logger.info("Magic link for {}: {}", email, link)
        }
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email)
        helper.setSubject("Votre lien de connexion CommonLink")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Cliquez sur le lien ci-dessous pour vous connecter (valable 15 minutes) :</p>
            <p><a href="$link">$link</a></p>
            <p>Si vous n'êtes pas à l'origine de cette demande, ignorez cet e-mail.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendMollieOnboardingNeedsData(associationName: String, recipientEmail: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("Des informations sont requises pour votre compte Mollie — $associationName")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Mollie a besoin d'informations complémentaires pour finaliser la vérification du compte de l'association <strong>$associationName</strong>.</p>
            <p>Connectez-vous à votre espace CommonLink, puis accédez à l'onglet <strong>Compte bancaire</strong> et cliquez sur le bouton <em>Compléter mon dossier</em> pour accéder au tableau de bord Mollie et soumettre les documents requis.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendMollieOnboardingInReview(associationName: String, recipientEmail: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("Votre dossier Mollie est en cours d'examen — $associationName")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Bonne nouvelle ! Le dossier de vérification Mollie de l'association <strong>$associationName</strong> a bien été soumis et est <strong>en cours d'examen</strong> par les équipes Mollie.</p>
            <p>Ce processus prend généralement quelques jours ouvrés. Vous serez notifié dès que la vérification sera finalisée.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendMollieConnectionBroken(associationName: String, recipientEmail: String, reconnectUrl: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("Action requise : votre compte Mollie n'est plus connecté — $associationName")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>L'autorisation Mollie de l'association <strong>$associationName</strong> a été refusée par Mollie.
            En conséquence, <strong>vos campagnes ne peuvent plus recevoir de dons en ligne</strong> pour le moment.</p>
            <p>Cela arrive lorsque l'accès accordé à CommonLink a été retiré depuis votre tableau de bord Mollie,
            ou lorsque le compte Mollie a été fermé. Une simple attente ne rétablira pas la connexion :
            il faut reconnecter votre compte.</p>
            <p><a href="$reconnectUrl">Reconnecter mon compte Mollie</a></p>
            <p>Vos campagnes et vos dons déjà reçus ne sont pas affectés : seule la collecte de nouveaux dons est suspendue.</p>
            <p>Merci de votre réactivité.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendPaymentProviderChanged(
        associationName: String,
        recipientEmail: String,
        providerName: String,
        dashboardUrl: String,
    ) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("Changement de votre solution d'encaissement des dons — $associationName")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>L'équipe CommonLink a changé la solution d'encaissement des dons en ligne de l'association
            <strong>$associationName</strong> : vos nouveaux dons seront désormais encaissés via <strong>$providerName</strong>.</p>
            <p>Les dons déjà reçus ou en cours ne sont pas affectés.</p>
            <p>Pour finaliser la configuration, rendez-vous dans l'onglet « Encaissement des dons » de votre tableau de bord :
            <a href="$dashboardUrl">$dashboardUrl</a></p>
            <p>Pour toute question, répondez simplement à cet e-mail.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendHelloAssoOnboardingReminder(associationName: String, recipientEmail: String, collectionUrl: String, final: Boolean) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject(
            if (final) "Rappel : reliez votre compte HelloAsso — $associationName"
            else "Votre compte HelloAsso : où en êtes-vous ? — $associationName"
        )
        val help = if (final) "<p>Besoin d'aide ? Répondez simplement à cet e-mail.</p>" else ""
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Vous avez commencé à relier un compte HelloAsso pour encaisser les dons de vos campagnes.
            Une fois le compte créé sur helloasso.com, il ne reste qu'à coller votre clé API dans l'onglet
            « Encaissement des dons » : <a href="$collectionUrl">$collectionUrl</a></p>
            $help
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendHelloAssoConnectionBroken(associationName: String, recipientEmail: String, relinkUrl: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("Action requise : votre accès HelloAsso est à renouveler — $associationName")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>HelloAsso a refusé l'accès que l'association <strong>$associationName</strong> avait ouvert à CommonLink
            (clé régénérée ou supprimée, par exemple). <strong>Vos campagnes ne peuvent plus recevoir de dons en ligne</strong>
            pour le moment.</p>
            <p>Pour rétablir la collecte, recollez une clé API HelloAsso dans l'onglet « Encaissement des dons » :
            <a href="$relinkUrl">$relinkUrl</a></p>
            <p>Les dons déjà reçus ne sont pas affectés.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendMollieOnboardingCompleted(associationName: String, recipientEmail: String) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("Votre compte Mollie est activé — $associationName")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Félicitations ! La vérification KYC Mollie de l'association <strong>$associationName</strong> est <strong>terminée</strong> et votre compte est désormais activé pour recevoir des paiements.</p>
            <p>Vous pouvez dès à présent publier vos campagnes de dons et recevoir des dons suivis par CommonLink.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendDonationReceipt(
        donorEmail: String,
        donorName: String,
        associationName: String,
        receiptNumber: String,
        pdfBytes: ByteArray,
        signupUrl: String?,
    ) {
        // Guest donors only: registering with the same address claims the guest account and its donations.
        // Kept on one line: it is interpolated into an indented template, and an unindented continuation line
        // would defeat trimIndent for the whole body.
        val signupInvitation = signupUrl?.let {
            "<p>Vous avez donné sans créer de compte. En créant votre compte donateur CommonLink avec cette même " +
                "adresse e-mail, vous retrouverez l'ensemble de vos dons et de vos reçus fiscaux au même endroit : " +
                "<a href=\"$it\">créer mon compte</a>.</p>"
        }.orEmpty()
        val message = mailSender.createMimeMessage()
        // multipart=true to support attachment
        val helper = MimeMessageHelper(message, true, "UTF-8")
        helper.setFrom(from)
        helper.setTo(donorEmail)
        helper.setSubject("Votre reçu fiscal $receiptNumber — $associationName")
        setSignedHtml(
            helper,
            """
            <p>Bonjour $donorName,</p>
            <p>Veuillez trouver ci-joint votre reçu fiscal (n° $receiptNumber) pour votre don à <strong>$associationName</strong>.</p>
            <p>Ce reçu vous permet de bénéficier d'une réduction d'impôt sur le revenu, selon votre situation (article 200 du CGI).
            Conservez-le précieusement.</p>
            $signupInvitation
            <p>Merci pour votre générosité.</p>
            """.trimIndent(),
        )
        helper.addAttachment(
            "recu-fiscal-$receiptNumber.pdf",
            ByteArrayDataSource(pdfBytes, "application/pdf"),
        )
        mailSender.send(message)
    }

    override fun sendCampaignReportAlertOpened(
        recipientEmail: String,
        alertId: java.util.UUID,
        alertUrl: String,
    ) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("[IC-44] Signalement de campagne reçu")
        setSignedHtml(
            helper,
            """
            <p>Un visiteur a signalé le contenu d'une campagne via le formulaire public.</p>
            <p>Cette alerte attend une décision de la fonction conformité.</p>
            <p>Référence de l'alerte : <strong>$alertId</strong></p>
            <p><a href="$alertUrl">Consulter l'alerte</a></p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    override fun sendDonorFreezeAlertOpened(
        recipientEmail: String,
        alertId: java.util.UUID,
        severity: String,
        alertUrl: String,
    ) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        // No donor name, no register entry, no score: the subject line lands in mail clients,
        // notification banners and backups — none of them access-controlled.
        helper.setSubject("[LCB-FT] Alerte gel des avoirs — donateur — sévérité $severity")
        setSignedHtml(
            helper,
            """
            <p>Une mesure de gel des avoirs a été détectée lors du criblage d'un donateur.
            Le don a été refusé automatiquement ; aucun paiement n'a été créé.</p>
            <p>Cette alerte attend une décision de la fonction conformité.</p>
            <p>Référence de l'alerte : <strong>$alertId</strong><br>
            Sévérité : <strong>$severity</strong></p>
            <p><a href="$alertUrl">Ouvrir l'alerte dans le back-office conformité</a></p>
            <p>Le détail de la correspondance (nom criblé, entrée du registre, score) est consultable
            uniquement sur cet écran, après authentification.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    /**
     * Renders the technical incident as a small definition table plus an optional `<pre>` stack
     * trace. HTML-escaped throughout: the context values include an exception message, which can
     * embed anything the failing code interpolated into it.
     */
    override fun sendTechnicalAlert(
        recipientEmail: String,
        severity: String,
        title: String,
        context: Map<String, String>,
        stackTrace: String?,
    ) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(recipientEmail)
        helper.setSubject("[TECHNIQUE][$severity] $title")
        val rows = context.entries.joinToString("\n") {
            "<tr><td><strong>${escapeHtml(it.key)}</strong></td><td>${escapeHtml(it.value)}</td></tr>"
        }
        val trace = stackTrace
            ?.let { "<p>Trace :</p><pre style=\"font-size:12px;overflow:auto\">${escapeHtml(it)}</pre>" }
            .orEmpty()
        setSignedHtml(
            helper,
            """
            <p><strong>$severity</strong> — ${escapeHtml(title)}</p>
            <table cellpadding="4">$rows</table>
            $trace
            <p style="font-size:12px;color:#666">Alerte technique automatique CommonLink. Le canal est
            limité en débit : consultez les logs applicatifs pour le volume réel.</p>
            """.trimIndent(),
        )
        mailSender.send(message)
    }

    /**
     * Sends the copy of a signed SEPA direct debit mandate, multipart with its PDF attached (like the donation
     * receipt). Every value from the mandate or the association is HTML-escaped.
     */
    override fun sendDirectDebitMandateCopy(copy: DirectDebitMandateCopyEmail) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, true, "UTF-8")
        helper.setFrom(from)
        helper.setTo(copy.recipients.toTypedArray())
        helper.setSubject("Votre mandat de prélèvement SEPA — ${copy.associationName}")
        setSignedHtml(
            helper,
            """
            <p>Bonjour,</p>
            <p>Le mandat de prélèvement SEPA de <strong>${escapeHtml(copy.associationName)}</strong> au profit de CommonLink est signé.
            Vous en trouverez le récapitulatif en pièce jointe.</p>
            <ul>
            <li>Référence unique de mandat (RUM) : ${escapeHtml(copy.uniqueMandateReference)}</li>
            <li>Compte débité : ${escapeHtml(copy.maskedIban)}</li>
            <li>Signé le ${escapeHtml(copy.signedOn)}, par ${escapeHtml(copy.signerName)} (${escapeHtml(copy.signerRole)})</li>
            <li>Créancier : ${escapeHtml(copy.creditorName)}, identifiant créancier SEPA (ICS) ${escapeHtml(copy.creditorIcs)}</li>
            </ul>
            <p>Vous retrouverez ce mandat de prélèvement dans vos Paramètres, onglet « Mandat de prélèvement ».</p>
            """.trimIndent(),
        )
        helper.addAttachment(copy.fileName, ByteArrayDataSource(copy.pdfBytes, "application/pdf"))
        mailSender.send(message)
    }

    /**
     * Sends the monthly invoice e-mail (billing sprint F4, plan F4.5), e-mail 1 of Julian's texts of 10/12/2026
     * (`billing-email-drafts.md` attached to « Facturation partie 2 »), HTML with [BILLING_SIGNATURE_HTML]: multipart
     * with the PDF attached for the [BillingInvoiceSendChannel.EMAIL] version (« est jointe à cet e-mail »), plain for
     * the [BillingInvoiceSendChannel.E_INVOICE] version (« vous a été envoyée sur votre plateforme de facturation
     * électronique »). The amount, in bold, is followed by « (8 % HT des dons encaissés en {mois}, soit {base}, plus la
     * TVA) », the invoice's frozen rate, billed month and base, word for word.
     *
     * The direct debit block (Julian's e-mail 1): the announced date in bold, the masked account, « RUM …, créancier
     * CommonLink, ICS … », then « Vous n'avez rien à faire… Nous vous enverrons un rappel 5 jours avant. ». The transfer
     * block, absent from Julian's e-mail 1, takes the layout of his e-mail 6: the announced date as deadline, then
     * beneficiary, our IBAN and BIC, and the invoice number as reference in bold; our IBAN appears in this block only.
     * When the announced date is not the printed due date (the e-mail left too late for it, or after it), one sentence
     * says the due date is moved to it to leave the 10 days of notice, without penalty (not in Julian's file). Every
     * value is HTML-escaped. The first paragraph ends, in both versions, with « Vous la retrouvez aussi dans votre
     * espace, rubrique Facturation : {lien} » (Julian's e-mail 1, the Billing screen being online since F8).
     */
    override fun sendMonthlyInvoice(email: MonthlyInvoiceEmail) {
        val withPdf = email.channel == BillingInvoiceSendChannel.EMAIL
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, withPdf, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email.recipient)
        helper.setSubject(email.subject())
        val month = MonthlyInvoiceTexts.month(email.billedMonth)
        val heading = "Votre facture CommonLink de $month (n° ${escapeHtml(email.invoiceNumber)})"
        val url = escapeHtml(email.invoicesPageUrl)
        val inSpace = "Vous la retrouvez aussi dans votre espace, rubrique Facturation : <a href=\"$url\">$url</a>"
        val intro = if (withPdf) {
            "<p>$heading est jointe à cet e-mail. $inSpace</p>"
        } else {
            "<p>$heading vous a été envoyée sur votre plateforme de facturation électronique. $inSpace</p>"
        }
        val amountLine = "<li>Montant : <strong>${MonthlyInvoiceTexts.euros(email.totalAmount)} TTC</strong> " +
            "(${MonthlyInvoiceTexts.percent(email.feeRate)} HT des dons encaissés en $month, " +
            "soit ${MonthlyInvoiceTexts.euros(email.baseAmount)}, plus la TVA).</li>"
        val due = MonthlyInvoiceTexts.longDate(email.settlementDate)
        val settlement = when (email.settlement) {
            BillingInvoiceSettlement.DIRECT_DEBIT -> """
                <ul>
                $amountLine
                <li>Prélèvement : <strong>le $due</strong>, sur le compte ${escapeHtml(email.maskedIban!!)}.</li>
                <li>Mandat de prélèvement : RUM ${escapeHtml(email.uniqueMandateReference!!)}, créancier $CREDITOR_NAME, ICS ${escapeHtml(email.creditorIcs)}.</li>
                </ul>
                <p>Vous n'avez rien à faire : le montant sera prélevé à cette date. Nous vous enverrons un rappel ${BillingPeriod.REMINDER_DAYS} jours avant.</p>
            """.trimIndent()
            BillingInvoiceSettlement.TRANSFER -> """
                <ul>
                $amountLine
                </ul>
                <p>Cette facture se règle par virement, au plus tard le <strong>$due</strong> :</p>
                <ul>
                <li>Bénéficiaire : $CREDITOR_NAME</li>
                <li>IBAN : ${escapeHtml(email.creditorIban!!)}</li>
                ${email.creditorBic?.let { "<li>BIC : ${escapeHtml(it)}</li>" } ?: ""}
                <li>Référence à indiquer : <strong>${escapeHtml(email.invoiceNumber)}</strong></li>
                </ul>
            """.trimIndent()
        }
        val moved = if (email.settlementMoved) {
            "<p>L'échéance imprimée sur la facture est le ${MonthlyInvoiceTexts.date(email.dueDate)} ; pour vous laisser " +
                "au moins ${BillingPeriod.MIN_NOTICE_DAYS} jours de préavis, elle est reportée au $due, sans pénalité.</p>"
        } else {
            null
        }
        setSignedHtml(helper, listOfNotNull("<p>Bonjour,</p>", intro, settlement, moved).joinToString("\n"), BILLING_SIGNATURE_HTML)
        if (withPdf) helper.addAttachment(email.pdfFileName!!, ByteArrayDataSource(email.pdfBytes!!, "application/pdf"))
        mailSender.send(message)
    }

    /**
     * Sends the reminder of an association's debits on one date (billing sprint F5, C86), e-mail 2 of Julian's texts of
     * 10/12/2026 word for word, with [BILLING_SIGNATURE_HTML]: the date, the total in bold, the debited account (masked)
     * and the mandate's RUM, one line per invoice (number, billed month, amount), then « Pensez à approvisionner le
     * compte d'ici là. ». Never our IBAN, no link. Every value is HTML-escaped.
     */
    override fun sendDirectDebitReminder(email: DirectDebitReminderEmail) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email.recipient)
        helper.setSubject(email.subject())
        val lines = email.invoices.joinToString("\n") {
            "<li>facture n° ${escapeHtml(it.number)} (${MonthlyInvoiceTexts.month(it.billedMonth)}) : ${MonthlyInvoiceTexts.euros(it.totalAmount)}</li>"
        }
        val intro = "<p>Le ${MonthlyInvoiceTexts.longDate(email.collectionDate)}, nous prélèverons " +
            "<strong>${MonthlyInvoiceTexts.euros(email.total)}</strong> sur le compte ${escapeHtml(email.maskedIban)} " +
            "(mandat de prélèvement RUM ${escapeHtml(email.uniqueMandateReference)}) :</p>"
        val body = listOf("<p>Bonjour,</p>", intro, "<ul>\n$lines\n</ul>", "<p>Pensez à approvisionner le compte d'ici là.</p>")
        setSignedHtml(helper, body.joinToString("\n"), BILLING_SIGNATURE_HTML)
        mailSender.send(message)
    }

    /**
     * Sends the notice of the next presentation of a failed debit (billing sprint F6), e-mails 3, 4 and 5 of Julian's
     * texts of 10/12/2026 word for word, with [BILLING_SIGNATURE_HTML]: the amount, the invoice number and month, the new
     * date in bold, the masked account and the RUM. E-mail 3 adds the request for another account when the bank says the
     * account can no longer be debited; 3 and 4 end with the contestation sentence; 5 names the other invoice debited the
     * same day when there is one, and the transfer deadline with the link to the Billing screen. The `RETRY` e-mail
     * (Julian's rule of 15/12/2026, text B1 of the plan) says the debit could not be presented for a reason that does not
     * depend on the association, gives the new date in bold, the same amount, account and RUM, « Vous n'avez rien à
     * faire », then the contestation sentence; never a transfer. Never our IBAN. Every value is HTML-escaped.
     */
    override fun sendDebitNotice(email: DebitNoticeEmail) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email.recipient)
        helper.setSubject(email.subject())
        val amount = MonthlyInvoiceTexts.euros(email.totalAmount)
        val invoice = "la facture CommonLink n° ${escapeHtml(email.invoiceNumber)} (${MonthlyInvoiceTexts.month(email.billedMonth)})"
        val date = MonthlyInvoiceTexts.longDate(email.collectionDate)
        val account = "sur le compte ${escapeHtml(email.maskedIban)}"
        val mandate = "(mandat de prélèvement RUM ${escapeHtml(email.uniqueMandateReference)})"
        val contest = "<p>Si vous contestez le montant de cette facture, écrivez-nous à $FINANCE_CONTACT : nous ne la présenterons pas avant de vous avoir répondu.</p>"
        val body = when (email.kind) {
            BillingInvoiceNoticeKind.REFUSED -> listOfNotNull(
                "<p>Votre banque a refusé le prélèvement de $amount pour $invoice.</p>",
                "<p>Nous le présenterons à nouveau <strong>le $date</strong>, pour le même montant, $account $mandate. Pensez à approvisionner le compte d'ici là.</p>",
                if (email.asksForAnotherAccount) {
                    "<p>Votre banque indique que ce compte ne peut plus être prélevé : indiquez-en un autre dans Paramètres, onglet « Mandat de prélèvement », avant cette date.</p>"
                } else {
                    null
                },
                contest,
            )
            BillingInvoiceNoticeKind.REFUNDED -> listOf(
                "<p>Votre banque vous a remboursé le prélèvement de $amount de $invoice. Cette facture reste due.</p>",
                "<p>Nous présenterons à nouveau le prélèvement <strong>le $date</strong>, $account $mandate.</p>",
                contest,
            )
            BillingInvoiceNoticeKind.RETRY -> {
                val alongside = email.alongsideMonth?.let { ", avec votre facture de ${MonthlyInvoiceTexts.month(it)}" } ?: ""
                listOf(
                    "<p>Le prélèvement de $amount pour $invoice n'a pas pu être présenté, pour une raison qui ne dépend pas de vous.</p>",
                    "<p>Nous le présenterons <strong>le $date</strong>, pour le même montant, $account $mandate$alongside. Vous n'avez rien à faire.</p>",
                    contest,
                )
            }
            BillingInvoiceNoticeKind.TRANSFER -> error("a transfer is asked by sendTransferDue")
            BillingInvoiceNoticeKind.POSTPONED -> {
                val alongside = email.alongsideMonth?.let { ", avec votre facture de ${MonthlyInvoiceTexts.month(it)}" } ?: ""
                val url = escapeHtml(email.invoicesPageUrl!!)
                listOf(
                    "<p>La nouvelle présentation du prélèvement de $amount pour $invoice n'a pas abouti.</p>",
                    "<p>Nous le reportons au prélèvement <strong>du $date</strong>, $account$alongside. Vous recevrez un rappel ${BillingPeriod.REMINDER_DAYS} jours avant.</p>",
                    "<p>Vous pouvez aussi la régler plus tôt par virement, au plus tard le ${MonthlyInvoiceTexts.longDate(email.transferDeadline!!)} : " +
                        "les coordonnées et la référence sont dans le détail de la facture, rubrique Facturation : <a href=\"$url\">$url</a></p>",
                )
            }
        }
        setSignedHtml(helper, (listOf("<p>Bonjour,</p>") + body).joinToString("\n"), BILLING_SIGNATURE_HTML)
        mailSender.send(message)
    }

    /**
     * Sends the request to pay an invoice by transfer (billing sprint F6), e-mail 6 of Julian's texts of 10/12/2026 word
     * for word, with [BILLING_SIGNATURE_HTML]: the postponed debit failed (variant A, opening rewritten by Julian on
     * 15/12/2026; variant B removed the same day), then our transfer details (beneficiary, IBAN, BIC, amount, the invoice
     * number as reference in bold). Every value is HTML-escaped.
     */
    override fun sendTransferDue(email: TransferDueEmail) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email.recipient)
        helper.setSubject(email.subject())
        val amount = MonthlyInvoiceTexts.euros(email.totalAmount)
        val number = escapeHtml(email.invoiceNumber)
        val month = MonthlyInvoiceTexts.month(email.billedMonth)
        val intro = "<p>Le prélèvement du ${MonthlyInvoiceTexts.longDate(email.failedCollectionDate)} pour la facture " +
            "CommonLink n° $number ($month), d'un montant de $amount, n'a pas abouti. Nous ne la présenterons plus en prélèvement.</p>"
        val details = """
            <p>Cette facture se règle par virement :</p>
            <ul>
            <li>Bénéficiaire : $CREDITOR_NAME</li>
            <li>IBAN : ${escapeHtml(email.creditorIban)}</li>
            ${email.creditorBic?.let { "<li>BIC : ${escapeHtml(it)}</li>" } ?: ""}
            <li>Montant : $amount</li>
            <li>Référence à indiquer : <strong>$number</strong></li>
            </ul>
            <p>Avec cette référence, la facture passera à « Réglée » dans votre espace dès l'arrivée du virement. Pour toute question : $FINANCE_CONTACT.</p>
        """.trimIndent()
        setSignedHtml(helper, listOf("<p>Bonjour,</p>", intro, details).joinToString("\n"), BILLING_SIGNATURE_HTML)
        mailSender.send(message)
    }

    /**
     * Sends the e-mail of a revoked direct debit mandate (billing sprint F6 bis), e-mail 7 of Julian's texts of
     * 10/12/2026 word for word, with [BILLING_SIGNATURE_HTML]: the revocation date, or the rejected invoice when the
     * bank's rejection revealed the revocation; the suspension of the collection while a campaign is published or
     * paused; the invoices to pay by transfer, one per line with its number as reference, our IBAN and BIC, and the
     * sentence on a new mandate. Every value is HTML-escaped.
     */
    override fun sendMandateRevoked(email: MandateRevokedEmail) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email.recipient)
        helper.setSubject(email.subject())
        val opening = email.rejectedInvoiceNumber?.let {
            "<p>Votre banque a rejeté le prélèvement de la facture n° ${escapeHtml(it)} : votre mandat de prélèvement n'est plus utilisable.</p>"
        } ?: "<p>Votre mandat de prélèvement a été révoqué le ${MonthlyInvoiceTexts.longDate(email.revokedOn)}.</p>"
        val suspension = if (email.collectionSuspended) {
            "<p>La collecte de vos campagnes est suspendue jusqu'à la signature d'un nouveau mandat de prélèvement, " +
                "dans Paramètres, onglet « Mandat de prélèvement ».</p>"
        } else {
            null
        }
        val invoices = if (email.invoices.isEmpty()) {
            null
        } else {
            val rows = email.invoices.joinToString("\n") {
                val number = escapeHtml(it.number)
                "<tr><td>$number</td><td>${MonthlyInvoiceTexts.month(it.billedMonth)}</td>" +
                    "<td>${MonthlyInvoiceTexts.euros(it.totalAmount)}</td><td><strong>$number</strong></td></tr>"
            }
            listOfNotNull(
                "<p>Ces factures se règlent par virement, un virement par facture avec sa référence :</p>",
                "<table>\n<tr><th>Facture</th><th>Mois</th><th>Montant</th><th>Référence à indiquer</th></tr>\n$rows\n</table>",
                "<ul>",
                "<li>Bénéficiaire : $CREDITOR_NAME</li>",
                "<li>IBAN : ${escapeHtml(email.creditorIban!!)}</li>",
                email.creditorBic?.let { "<li>BIC : ${escapeHtml(it)}</li>" },
                "</ul>",
                "<p>Si vous signez un nouveau mandat de prélèvement avant de les avoir réglées, elles seront prélevées le 15, " +
                    "au moins dix jours après la signature.</p>",
            ).joinToString("\n")
        }
        val body = listOfNotNull("<p>Bonjour,</p>", opening, suspension, invoices)
        setSignedHtml(helper, body.joinToString("\n"), BILLING_SIGNATURE_HTML)
        mailSender.send(message)
    }

    /**
     * The e-mail announcing the invoices due on a newly signed mandate (billing sprint F6 bis, plan H), with
     * [BILLING_SIGNATURE_HTML]: the signature date, then Julian's text of 15/12/2026 (Q5) word for word — « La collecte
     * de vos campagnes reprend. » when it was suspended, the debit date in bold and the masked account, one line per
     * invoice « facture n° … (mois) : montant », « Vous recevrez un rappel 5 jours avant. ». The new mandate's RUM follows
     * the account, as in every other prior notification (e-mails 2 to 5). Never our IBAN. Every value is HTML-escaped.
     */
    override fun sendMandateSigned(email: MandateSignedEmail) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email.recipient)
        helper.setSubject(email.subject())
        val lines = email.invoices.joinToString("\n") {
            "<li>facture n° ${escapeHtml(it.number)} (${MonthlyInvoiceTexts.month(it.billedMonth)}) : " +
                "${MonthlyInvoiceTexts.euros(it.totalAmount)}</li>"
        }
        val body = listOfNotNull(
            "<p>Bonjour,</p>",
            "<p>Votre mandat de prélèvement a été signé le ${MonthlyInvoiceTexts.longDate(email.signedOn)}.</p>",
            if (email.collectionResumed) "<p>La collecte de vos campagnes reprend.</p>" else null,
            "<p>Vos factures encore dues seront prélevées le <strong>${MonthlyInvoiceTexts.longDate(email.collectionDate)}</strong>, " +
                "sur le compte ${escapeHtml(email.maskedIban)} :</p>",
            "<ul>\n$lines\n</ul>",
            "<p>Vous recevrez un rappel ${BillingPeriod.REMINDER_DAYS} jours avant.</p>",
        )
        setSignedHtml(helper, body.joinToString("\n"), BILLING_SIGNATURE_HTML)
        mailSender.send(message)
    }

    /**
     * The e-mail of a suspension of the collection for non-payment, Julian's text of 17/12/2026 word for word, with
     * [BILLING_SIGNATURE_HTML]: the formal notice and suspension dates in the long format of the billing e-mails, the
     * invoice numbers (« les factures n° … restent à régler », or « la facture n° … reste à régler » for one, D4), then
     * « La collecte reprend dès leur règlement par virement, avec les coordonnées indiquées dans le détail de chaque
     * facture : {lien} » — or « La collecte reprend dès leur règlement : {lien} » when an invoice was taken up on a new
     * direct debit mandate (D6); « son » for one invoice. Never the curator's reason. Every value is HTML-escaped.
     */
    override fun sendCollectionSuspended(email: CollectionSuspendedEmail) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email.recipient)
        helper.setSubject(email.subject())
        val numbers = escapeHtml(email.numbersText())
        val due = if (email.single) "la facture n° $numbers reste à régler" else "les factures n° $numbers restent à régler"
        val url = escapeHtml(email.invoicesPageUrl)
        val link = "<a href=\"$url\">$url</a>"
        val settlement = if (email.single) "son règlement" else "leur règlement"
        val resumes = if (email.byTransfer) {
            "<p>La collecte reprend dès $settlement par virement, avec les coordonnées indiquées dans le détail de chaque facture : $link.</p>"
        } else {
            "<p>La collecte reprend dès $settlement : $link.</p>"
        }
        val body = listOf(
            "<p>Bonjour,</p>",
            "<p>Comme annoncé dans notre message du ${MonthlyInvoiceTexts.longDate(email.formalNoticeSentOn)}, la collecte de vos " +
                "campagnes est suspendue depuis le ${MonthlyInvoiceTexts.longDate(email.suspendedOn)} : $due.</p>",
            "<p>Vos campagnes restent en ligne, mais les dons ne sont plus acceptés.</p>",
            resumes,
            "<p>Pour en parler : $FINANCE_CONTACT.</p>",
        )
        setSignedHtml(helper, body.joinToString("\n"), BILLING_SIGNATURE_HTML)
        mailSender.send(message)
    }

    /**
     * The e-mail of the lifting of a suspension for non-payment, Julian's text of 17/12/2026 word for word, with
     * [BILLING_SIGNATURE_HTML].
     */
    override fun sendCollectionResumed(email: CollectionResumedEmail) {
        val message = mailSender.createMimeMessage()
        val helper = MimeMessageHelper(message, false, "UTF-8")
        helper.setFrom(from)
        helper.setTo(email.recipient)
        helper.setSubject(email.subject())
        val body = listOf(
            "<p>Bonjour,</p>",
            "<p>La collecte de vos campagnes reprend : vos donateurs peuvent de nouveau faire un don.</p>",
        )
        setSignedHtml(helper, body.joinToString("\n"), BILLING_SIGNATURE_HTML)
        mailSender.send(message)
    }

    /**
     * Sets [body] as the HTML content of the mail, followed by [signature]. Every mail sent by this service goes
     * through here, so the signature (company identity and ORIAS registration) is present exactly once in each of them,
     * association, donor, curator, compliance and technical alerts alike.
     *
     * @param helper    The helper of the message being built.
     * @param body      The mail-specific HTML, without any closing formula — the signature carries it.
     * @param signature [SIGNATURE_HTML] by default; [BILLING_SIGNATURE_HTML] for the billing e-mails.
     */
    private fun setSignedHtml(helper: MimeMessageHelper, body: String, signature: String = SIGNATURE_HTML) {
        helper.setText("$body\n$signature", true)
    }

    /** Minimal HTML escaping for values interpolated into an HTML mail body. */
    private fun escapeHtml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    companion object {
        /** Creditor and beneficiary named in the billing e-mails, as Julian's texts of 10/12/2026 write it. */
        private const val CREDITOR_NAME = "CommonLink"

        /** Address the billing e-mails give for a question or a contestation (Julian's texts of 10/12/2026). */
        private const val FINANCE_CONTACT = "finances@common-link.org"

        /** Company identity and ORIAS registration, closing every mail (see [setSignedHtml]). */
        private val LEGAL_IDENTITY_HTML = """
            <p style="font-size:12px;color:#666">CommonLink SAS, 1047 Chemin des Impiniers, 06220 Vallauris.<br>
            Web : <a href="https://www.common-link.org">https://www.common-link.org</a><br>
            Courriel : <a href="mailto:contact@common-link.org">contact@common-link.org</a><br>
            Immatriculation ORIAS : 26010395</p>
        """.trimIndent()

        /** Closing formula and legal identity appended to every mail but the billing ones (see [setSignedHtml]). */
        internal val SIGNATURE_HTML = "<p>Merci de votre confiance !<br>L'équipe CommonLink</p>\n$LEGAL_IDENTITY_HTML"

        /**
         * Signature of the billing e-mails (invoice, reminder): « L'équipe CommonLink » alone, Julian's rules of
         * 10/12/2026 (signature « L'équipe CommonLink », never « Merci de… »), then the legal identity.
         */
        internal val BILLING_SIGNATURE_HTML = "<p>L'équipe CommonLink</p>\n$LEGAL_IDENTITY_HTML"
    }
}
