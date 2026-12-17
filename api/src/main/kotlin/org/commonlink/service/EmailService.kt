package org.commonlink.service
import org.springframework.stereotype.Service

/**
 * Contract for transactional email delivery.
 *
 * Two implementations exist:
 * - [EmailServiceStub] — active on the `local` profile, logs links to stdout instead of sending emails.
 * - `SmtpEmailService` (production) — active on the `default` profile, sends real emails via SMTP.
 */
@Service
interface EmailService {
    /**
     * Sends a magic-link authentication email to the given address.
     *
     * @param email Recipient email address.
     * @param link  Full magic-link URL including the raw token and role query parameters.
     */
    fun sendMagicLink(email: String, link: String)

    /**
     * Sends an email-verification link to the given address after registration.
     *
     * @param email           Recipient email address.
     * @param verificationUrl Full URL the user must visit to verify their address.
     */
    fun sendEmailVerification(email: String, verificationUrl: String)

    /**
     * Notifies a curator that an association has submitted its verification dossier.
     *
     * @param associationName Official name of the association that submitted.
     * @param recipientEmail  Email address of the curator to notify.
     */
    fun sendVerificationSubmittedToAdmin(associationName: String, recipientEmail: String)

    /**
     * Notifies the association that its KYC dossier has been approved.
     * Recipient is the association's contact email, with fallback to the linked user email.
     *
     * @param associationName Official name of the association.
     * @param recipientEmail  Resolved email address to notify.
     */
    fun sendVerificationApprovedToAssociation(associationName: String, recipientEmail: String)

    /**
     * Notifies the association that its KYC dossier has been rejected, including the reason.
     * Recipient is the association's contact email, with fallback to the linked user email.
     *
     * @param associationName Official name of the association.
     * @param recipientEmail  Resolved email address to notify.
     * @param reason          The rejection reason provided by the curator.
     */
    fun sendVerificationRejectedToAssociation(associationName: String, recipientEmail: String, reason: String)

    /**
     * Notifies the association that Mollie requires additional information to continue KYC.
     *
     * @param associationName Official name of the association.
     * @param recipientEmail  Association's contact email.
     */
    fun sendMollieOnboardingNeedsData(associationName: String, recipientEmail: String)

    /**
     * Notifies the association that its Mollie KYC dossier is under review.
     *
     * @param associationName Official name of the association.
     * @param recipientEmail  Association's contact email.
     */
    fun sendMollieOnboardingInReview(associationName: String, recipientEmail: String)

    /**
     * Notifies the association that its Mollie KYC is complete and payments are enabled.
     *
     * @param associationName Official name of the association.
     * @param recipientEmail  Association's contact email.
     */
    fun sendMollieOnboardingCompleted(associationName: String, recipientEmail: String)

    /**
     * Warns the association that its Mollie authorisation has been rejected and that it has
     * therefore stopped being able to collect donations.
     *
     * Sent by the scheduled token refresh when Mollie definitively refuses the refresh token, so the
     * association learns about it before a donor does. Recovery is a re-authorisation through the
     * OAuth popup; no amount of retrying restores a revoked grant.
     *
     * @param associationName Official name of the association.
     * @param recipientEmail  Association's contact email.
     * @param reconnectUrl    Full URL of the dashboard screen carrying the reconnect action.
     */
    fun sendMollieConnectionBroken(associationName: String, recipientEmail: String, reconnectUrl: String)

    /**
     * Informs the association that a curator moved its donation collection to another payment provider.
     *
     * Never carries the curator's reason: it is internal and stays in the compliance journal.
     *
     * @param associationName Official name of the association.
     * @param recipientEmail  Association's contact email.
     * @param providerName    Display name of the new provider (e.g. "HelloAsso").
     * @param dashboardUrl    Full URL of the dashboard tab where the association sets the new provider up.
     */
    fun sendPaymentProviderChanged(associationName: String, recipientEmail: String, providerName: String, dashboardUrl: String)

    /**
     * Warns the association that HelloAsso rejected CommonLink's access (key regenerated or deleted, for instance) and
     * that donations are suspended until it pastes an API key again.
     *
     * @param associationName Official name of the association.
     * @param recipientEmail  Association's contact email.
     * @param relinkUrl       Full URL of the dashboard tab where the key is pasted again.
     */
    fun sendHelloAssoConnectionBroken(associationName: String, recipientEmail: String, relinkUrl: String)

    /**
     * Reminds an association that started the "no HelloAsso account yet" journey to paste its API key: at D+1, then a
     * last time at D+7 ([final]).
     *
     * @param associationName Official name of the association.
     * @param recipientEmail  Association's contact email.
     * @param collectionUrl   Full URL of the dashboard tab where the key is pasted.
     * @param final           true for the D+7 reminder.
     */
    fun sendHelloAssoOnboardingReminder(associationName: String, recipientEmail: String, collectionUrl: String, final: Boolean)

    /**
     * Sends the Cerfa 2041-RD fiscal receipt PDF to the donor after on-chain confirmation.
     *
     * @param donorEmail      Donor's email address.
     * @param donorName       Donor's full name (used in the email body).
     * @param associationName Name of the receiving association.
     * @param receiptNumber   Receipt reference, e.g. `2026-0042`.
     * @param pdfBytes        Raw PDF to attach — exact bytes whose hash is on-chain.
     * @param signupUrl       For a guest donor (no account yet): donor sign-up page, appended as an
     *   invitation to create an account with the same e-mail address to find all donations and receipts
     *   in one place. Never carries the e-mail address. Null for a registered donor: no invitation.
     */
    fun sendDonationReceipt(
        donorEmail: String,
        donorName: String,
        associationName: String,
        receiptNumber: String,
        pdfBytes: ByteArray,
        signupUrl: String?,
    )

    /**
     * Notifies the compliance function that an asset-freeze alert has been raised on a donor and is
     * awaiting treatment (art. L.562-1 et s. CMF — the donation is already refused at this point;
     * what the alert opens is the human ruling on the correspondence).
     *
     * ### No identity in the message
     * Parameters are deliberately limited to the alert reference, its severity and a deep link. The
     * screened name and the matched register entry are **never** put in the email body: e-mail is not
     * an access-controlled channel, and the compliance officer reads that detail on the alert screen
     * behind their own authentication. Same rule as the freeze-screening services' log hygiene.
     *
     * @param recipientEmail Compliance function mailbox.
     * @param alertId        UUID of the [org.commonlink.entity.ComplianceAlert] to treat.
     * @param severity       Alert severity, as its enum name (e.g. `HIGH`).
     * @param alertUrl       Full URL of the alert detail screen in the compliance back-office.
     */
    /**
     * Notifies the compliance function that a public campaign report has been received (IC-44)
     * and is awaiting treatment.
     *
     * ### No reporter content in the message
     * Same log-hygiene rule as [sendDonorFreezeAlertOpened]: the reporter's free-text message and
     * their optional e-mail are **never** put in this mail's body — they are read on the alert
     * screen behind compliance authentication. Unlike a freeze hit, nothing here is refused
     * automatically: the message must not assert that a donation was blocked or that the
     * association was suspended, since at this point neither has happened.
     *
     * @param recipientEmail Compliance function mailbox.
     * @param alertId        UUID of the [org.commonlink.entity.ComplianceAlert] to treat.
     * @param alertUrl       Full URL of the alert detail screen in the compliance back-office.
     */
    fun sendCampaignReportAlertOpened(
        recipientEmail: String,
        alertId: java.util.UUID,
        alertUrl: String,
    )

    fun sendDonorFreezeAlertOpened(
        recipientEmail: String,
        alertId: java.util.UUID,
        severity: String,
        alertUrl: String,
    )

    /**
     * Notifies the account holder that their password was changed and their sessions revoked.
     *
     * The point is detection: a password change is the step that turns a stolen access token into
     * lasting access, so the legitimate holder must hear about it even when the change is genuine
     * (security audit 2026-08-20, M7). Carries no token and no link that grants anything.
     *
     * @param email Account holder's email address.
     */
    fun sendPasswordChanged(email: String)

    /**
     * Sends a technical incident report to the developer mailbox (`app.technical`).
     *
     * Called only by [TechnicalAlertService], which owns the throttling and decides what is worth
     * reporting; this method just renders and delivers. Nothing user-identifying reaches it: the
     * caller passes a request path stripped of its query string, never headers or a request body.
     *
     * @param recipientEmail Developer/on-call mailbox.
     * @param severity       Severity label carried in the subject, e.g. `ERROR`.
     * @param title          Short description of the incident class.
     * @param context        Ordered label/value pairs rendered as the body table.
     * @param stackTrace     Pre-rendered, already-truncated stack trace, or `null` for burst alerts.
     */
    fun sendTechnicalAlert(
        recipientEmail: String,
        severity: String,
        title: String,
        context: Map<String, String>,
        stackTrace: String?,
    )

    /**
     * Sends the copy of a signed SEPA direct debit mandate (decision 15): the mandate's information as text (RUM,
     * masked account, signature date, signer, creditor and ICS) and its PDF attached, to [copy]'s recipients.
     * Throws when the send fails: the caller records nothing and reports it.
     *
     * @param copy The recipients, the mandate's information (IBAN already masked) and the stored PDF.
     */
    fun sendDirectDebitMandateCopy(copy: DirectDebitMandateCopyEmail)

    /**
     * Sends CommonLink's monthly invoice e-mail (billing sprint F4, plan F4.5), which is the prior notification of the
     * debit: the invoice number, the amount, then either the direct debit (announced date, masked account, RUM, ICS) or
     * the transfer to make by the announced date (our IBAN and BIC, the invoice number as reference); the announced date
     * is the due date unless the e-mail leaves too late for it ([MonthlyInvoiceEmail.settlementDate]); the PDF attached
     * when the invoice was not sent by the e-invoicing network. Throws when the send fails: the caller records it and
     * retries at the next pass.
     *
     * @param email The recipient, the invoice's information and, for the PDF version, the stored PDF.
     */
    fun sendMonthlyInvoice(email: MonthlyInvoiceEmail)

    /**
     * Sends the reminder of an association's debits on one date, 5 days before (billing sprint F5, C86).
     *
     * @param email The recipient, the debit date, the invoices debited that day and the mandate's references.
     */
    fun sendDirectDebitReminder(email: DirectDebitReminderEmail)

    /**
     * Sends the notice of the next presentation of a failed debit (billing sprint F6, e-mails 3, 4 and 5, and the retry
     * of a debit not presented through no fault of the association). Throws when
     * the send fails: the caller releases its lease and retries at the next pass.
     *
     * @param email The recipient, the invoice, the new date and the mandate's references.
     */
    fun sendDebitNotice(email: DebitNoticeEmail)

    /**
     * Sends the request to pay an invoice by transfer (billing sprint F6, e-mail 6). Throws when the send fails: the
     * caller releases its lease and retries at the next pass.
     *
     * @param email The recipient, the invoice and our transfer details.
     */
    fun sendTransferDue(email: TransferDueEmail)

    /**
     * Sends the e-mail of a revoked direct debit mandate (billing sprint F6 bis, e-mail 7). Throws when the send fails:
     * the caller releases its lease and retries at the next pass.
     *
     * @param email The recipient, the revocation, the suspension, the invoices to pay and our transfer details.
     */
    fun sendMandateRevoked(email: MandateRevokedEmail)

    /**
     * Sends the e-mail announcing the invoices due taken up on a newly signed direct debit mandate (billing sprint F6 bis,
     * plan H; prior notification of their debits). Throws when the send fails: the caller releases its lease and
     * retries at the next pass.
     *
     * @param email The recipient, the new mandate, the debit date and the invoices.
     */
    fun sendMandateSigned(email: MandateSignedEmail)

    /**
     * Sends the e-mail of a suspension of the collection for non-payment (Julian's text of 17/12/2026): the formal notice
     * date, the suspension date, the invoices due and the Billing screen link; never the curator's reason. Throws when
     * the send fails: the caller releases its lease and retries at the next sweep.
     *
     * @param email The recipient and the content.
     */
    fun sendCollectionSuspended(email: CollectionSuspendedEmail)

    /**
     * Sends the e-mail of the lifting of a suspension for non-payment (Julian's text of 17/12/2026: « La collecte de vos
     * campagnes reprend »). Throws when the send fails: the caller releases its lease and retries at the next sweep.
     *
     * @param email The recipient.
     */
    fun sendCollectionResumed(email: CollectionResumedEmail)
}
