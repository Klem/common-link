package org.commonlink.service

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Service

/**
 * Development stub for [EmailService] active on the `local` Spring profile.
 *
 * Instead of delivering emails, all messages are printed to the application log at INFO level.
 * This allows developers to obtain magic-link and verification URLs from the console without
 * configuring an SMTP server.
 */
@Service
@Profile("local", "test")
class EmailServiceStub : EmailService {

    private val logger = LoggerFactory.getLogger(EmailServiceStub::class.java)

    /** Logs the email verification URL to the console instead of sending an email. */
    override fun sendEmailVerification(email: String, verificationUrl: String) {
        logger.info("Email verification for $email: $verificationUrl")
    }

    /** Logs the magic-link URL to the console instead of sending an email. */
    override fun sendMagicLink(email: String, link: String) {
        logger.info("Magic link for $email: $link")
    }

    /** Logs the verification submission notification instead of sending an email. */
    override fun sendVerificationSubmittedToAdmin(associationName: String, recipientEmail: String) {
        logger.info("Verification dossier submitted by '$associationName' — would notify CURATOR at $recipientEmail")
    }

    /** Logs the approval notification instead of sending an email. */
    override fun sendVerificationApprovedToAssociation(associationName: String, recipientEmail: String) {
        logger.info("Verification approved for '$associationName' — would notify $recipientEmail")
    }

    /** Logs the rejection notification instead of sending an email. */
    override fun sendVerificationRejectedToAssociation(associationName: String, recipientEmail: String, reason: String) {
        logger.info("Verification rejected for '$associationName' — would notify $recipientEmail (reason: $reason)")
    }

    override fun sendMollieOnboardingNeedsData(associationName: String, recipientEmail: String) {
        logger.info("Mollie KYC needs-data for '$associationName' — would notify $recipientEmail")
    }

    override fun sendMollieOnboardingInReview(associationName: String, recipientEmail: String) {
        logger.info("Mollie KYC in-review for '$associationName' — would notify $recipientEmail")
    }

    override fun sendMollieOnboardingCompleted(associationName: String, recipientEmail: String) {
        logger.info("Mollie KYC completed for '$associationName' — would notify $recipientEmail")
    }

    override fun sendPaymentProviderChanged(
        associationName: String,
        recipientEmail: String,
        providerName: String,
        dashboardUrl: String,
    ) {
        logger.info(
            "Payment provider of '$associationName' changed to $providerName — would notify $recipientEmail (setup: $dashboardUrl)"
        )
    }

    override fun sendHelloAssoOnboardingReminder(associationName: String, recipientEmail: String, collectionUrl: String, final: Boolean) {
        logger.info("HelloAsso ${if (final) "D+7" else "D+1"} reminder for '$associationName' — would notify $recipientEmail ($collectionUrl)")
    }

    override fun sendHelloAssoConnectionBroken(associationName: String, recipientEmail: String, relinkUrl: String) {
        logger.info("HelloAsso link BROKEN for '$associationName' — would notify $recipientEmail (relink: $relinkUrl)")
    }

    override fun sendMollieConnectionBroken(associationName: String, recipientEmail: String, reconnectUrl: String) {
        logger.info(
            "Mollie connection BROKEN for '$associationName' — would notify $recipientEmail (reconnect: $reconnectUrl)"
        )
    }

    /** Logs the donation receipt details instead of sending an email with attachment. */
    override fun sendDonationReceipt(
        donorEmail: String,
        donorName: String,
        associationName: String,
        receiptNumber: String,
        pdfBytes: ByteArray,
        signupUrl: String?,
    ) {
        logger.info(
            "Donation receipt {} for '{}' — would send PDF ({} bytes) to {} (guest sign-up invitation: {})",
            receiptNumber, associationName, pdfBytes.size, donorEmail, signupUrl ?: "none",
        )
    }

    /** Logs the password-change notification instead of sending an email. */
    override fun sendPasswordChanged(email: String) {
        logger.info("Password changed — would notify {}", email)
    }

    /** Logs the donor freeze alert notification instead of sending an email. No identity is logged. */
    override fun sendDonorFreezeAlertOpened(
        recipientEmail: String,
        alertId: java.util.UUID,
        severity: String,
        alertUrl: String,
    ) {
        logger.info(
            "Donor freeze alert {} ({}) — would notify compliance at {}: {}",
            alertId, severity, recipientEmail, alertUrl,
        )
    }

    /** Logs the campaign report alert notification instead of sending an email. No reporter content is logged. */
    override fun sendCampaignReportAlertOpened(
        recipientEmail: String,
        alertId: java.util.UUID,
        alertUrl: String,
    ) {
        logger.info(
            "Campaign report alert {} — would notify compliance at {}: {}",
            alertId, recipientEmail, alertUrl,
        )
    }

    /** Logs the technical alert instead of sending an email. The stack trace is already in the log. */
    override fun sendTechnicalAlert(
        recipientEmail: String,
        severity: String,
        title: String,
        context: Map<String, String>,
        stackTrace: String?,
    ) {
        logger.info(
            "Technical alert [{}] {} — would notify {} ({})",
            severity, title, recipientEmail, context,
        )
    }

    /** Logs the debit reminder instead of sending it: its date and invoice count only, no address, no account. */
    override fun sendDirectDebitReminder(email: DirectDebitReminderEmail) {
        logger.info(
            "Direct debit reminder for {} — would send ({} invoices) to 1 recipient",
            email.collectionDate, email.invoices.size,
        )
    }

    /** Logs the monthly invoice e-mail instead of sending it: its number, version and size only, no address, no IBAN. */
    override fun sendDebitNotice(email: DebitNoticeEmail) {
        logger.info("Debit notice {} of invoice {} — would send (debit on {}) to 1 recipient", email.kind, email.invoiceNumber, email.collectionDate)
    }

    override fun sendTransferDue(email: TransferDueEmail) {
        logger.info("Transfer request of invoice {} — would send to 1 recipient", email.invoiceNumber)
    }

    /** Logs e-mail 7 instead of sending it: its variant and invoice count only, no address, no IBAN. */
    override fun sendMandateRevoked(email: MandateRevokedEmail) {
        logger.info(
            "Mandate revoked e-mail — would send (suspended: {}, rejection: {}, {} invoices) to 1 recipient",
            email.collectionSuspended, email.rejectedInvoiceNumber != null, email.invoices.size,
        )
    }

    override fun sendMandateSigned(email: MandateSignedEmail) {
        logger.info(
            "Mandate signed e-mail — would send ({} invoices due on {}) to 1 recipient",
            email.invoices.size, email.collectionDate,
        )
    }

    /** Logs the suspension e-mail (counts and dates only, never the address). */
    override fun sendCollectionSuspended(email: CollectionSuspendedEmail) {
        logger.info(
            "Collection suspended e-mail — would send (suspended on {}, {} invoices, by transfer: {}) to 1 recipient",
            email.suspendedOn, email.invoiceNumbers.size, email.byTransfer,
        )
    }

    /** Logs the lifting e-mail (never the address). */
    override fun sendCollectionResumed(email: CollectionResumedEmail) {
        logger.info("Collection resumed e-mail — would send to 1 recipient")
    }

    override fun sendMonthlyInvoice(email: MonthlyInvoiceEmail) {
        logger.info(
            "Monthly invoice e-mail {} — would send ({}, {}, {} bytes attached) to 1 recipient",
            email.invoiceNumber, email.channel, email.settlement, email.pdfBytes?.size ?: 0,
        )
    }

    /** Logs the copy of a signed direct debit mandate instead of sending it: counts only, no address. */
    override fun sendDirectDebitMandateCopy(copy: DirectDebitMandateCopyEmail) {
        logger.info(
            "Direct debit mandate copy for '{}' — would send {} ({} bytes) to {} recipient(s)",
            copy.associationName, copy.fileName, copy.pdfBytes.size, copy.recipients.size,
        )
    }
}
