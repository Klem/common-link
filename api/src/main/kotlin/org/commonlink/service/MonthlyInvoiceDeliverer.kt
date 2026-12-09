package org.commonlink.service

import org.commonlink.config.BillingProperties
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceIssueProblem
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceDocumentRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.util.IbanMask
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What [MonthlyInvoiceDeliverer.deliver] did with one `ISSUED` invoice. */
enum class MonthlyInvoiceDeliveryOutcome {
    /** Accepted by Qonto for the e-invoicing network, then our e-mail without PDF sent: `SENT`. */
    SENT_BY_E_INVOICE,

    /** Our e-mail sent with the PDF attached: `SENT`. */
    SENT_BY_EMAIL,

    /** Qonto has not generated the PDF yet: the normal wait, retried at the next pass, no alert. */
    PDF_PENDING,

    /** A reason was recorded (no contact e-mail, e-mail failed); retried at the next pass. */
    WAITING,

    /** Qonto did not answer (re-read, download, client, e-invoicing): retried at the next pass, nothing recorded. */
    RETRY_LATER,

    /** Not taken: another instance holds it, or it is no longer `ISSUED`. */
    SKIPPED,
}

/**
 * Step B of the issue pass (billing sprint F4, plan F4.3): sends one `ISSUED` invoice and makes it `SENT`.
 *
 * 1. Takes the invoice (lease of [MonthlyInvoiceIssueService.LEASE], [MonthlyInvoiceIssueStore.claimForSending]).
 * 2. Its PDF (C10): stored once in `billing_invoice_documents` from Qonto's attachment as soon as Qonto has generated it;
 *    until then the invoice waits for the next pass (no active wait, no alert).
 * 3. What the e-mail announces (C12): the association's `APPROVED` direct debit mandate with its RUM → a debit on the due
 *    date; none → a transfer to our account by the due date, the invoice number as reference.
 * 4. No contact e-mail → `NO_CONTACT_EMAIL` recorded, alert once.
 * 5. The channel (C11, C14): with `app.billing.invoice-issue.e-invoicing-enabled` and a client Qonto reads as reachable
 *    (re-read at each sending, J18) → `send_by_einvoice` (replayable); Qonto refuses (a 403 covers the whole
 *    organization) → the PDF by e-mail, alert by kind; otherwise the PDF by e-mail.
 * 6. Our e-mail ([EmailService.sendMonthlyInvoice]); a failure → `EMAIL_FAILED`, alert once, retried at the next pass
 *    (C13: at least once; a duplicate remains possible after a stop between the SMTP send and the write below).
 * 7. `SENT`, with the sending instant, the channel and what was announced.
 *
 * No transaction is open during a call (the store commits each change). Logs carry the invoice id only, never an
 * address, an IBAN nor a body.
 */
@Service
class MonthlyInvoiceDeliverer(
    private val invoiceRepository: BillingInvoiceRepository,
    private val documentRepository: BillingInvoiceDocumentRepository,
    private val profileRepository: AssociationProfileRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val store: MonthlyInvoiceIssueStore,
    private val gateway: QontoGateway,
    private val emailService: EmailService,
    private val alerts: TechnicalAlertService,
    private val properties: BillingProperties,
    private val creditor: SepaCreditorProperties,
    @Value("\${app.frontend-url}") private val frontendUrl: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the leases and of the sending instant; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Name of the stored and attached PDF: `facture-<Qonto number>.pdf`, anything but letters, digits and `-` replaced. */
        fun fileName(number: String): String = "facture-${number.replace(Regex("[^A-Za-z0-9-]"), "-")}.pdf"
    }

    /**
     * Sends invoice [invoiceId] (see the class description), with the pass's [accessToken] and CommonLink's settlement
     * [account] (our IBAN and BIC for the transfer block).
     *
     * @throws org.commonlink.exception.QontoUnauthorizedException when Qonto refuses the token: the caller ends the pass.
     *   The lease is released first, as for any unexpected failure.
     */
    fun deliver(invoiceId: UUID, accessToken: String, account: QontoBankAccount): MonthlyInvoiceDeliveryOutcome {
        val claimedAt = now()
        if (!store.claimForSending(invoiceId, claimedAt, claimedAt.minus(MonthlyInvoiceIssueService.LEASE))) {
            return MonthlyInvoiceDeliveryOutcome.SKIPPED
        }
        try {
            val invoice = invoiceRepository.findById(invoiceId).orElse(null)
                ?.takeIf { it.status == BillingInvoiceStatus.ISSUED } ?: return MonthlyInvoiceDeliveryOutcome.SKIPPED
            if (!pdfStored(invoice, accessToken)) {
                store.releaseClaim(invoiceId, BillingInvoiceStatus.ISSUED, now())
                return MonthlyInvoiceDeliveryOutcome.PDF_PENDING
            }
            val profile = profileRepository.findById(invoice.associationId).orElseThrow()
            val recipient = profile.contactEmail?.trim()?.ifEmpty { null }
                ?: return waiting(invoice, profile, BillingInvoiceIssueProblem.NO_CONTACT_EMAIL, "l'association n'a pas d'adresse de contact")
            val channel = channel(invoice, profile, accessToken) ?: run {
                store.releaseClaim(invoiceId, BillingInvoiceStatus.ISSUED, now())
                return MonthlyInvoiceDeliveryOutcome.RETRY_LATER
            }
            val email = email(invoice, recipient, channel, account)
            try {
                emailService.sendMonthlyInvoice(email)
            } catch (ex: Exception) {
                log.warn("Monthly invoice e-mail of invoice {} failed: {}", invoiceId, ex.javaClass.simpleName)
                return waiting(invoice, profile, BillingInvoiceIssueProblem.EMAIL_FAILED, "l'e-mail de facture n'a pas pu partir (${ex.javaClass.simpleName})")
            }
            store.markSent(invoiceId, now(), channel, email.settlement)
            log.info("Monthly invoice {} sent ({}, {})", invoiceId, channel, email.settlement)
            return if (channel == BillingInvoiceSendChannel.E_INVOICE) {
                MonthlyInvoiceDeliveryOutcome.SENT_BY_E_INVOICE
            } else {
                MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL
            }
        } catch (ex: Exception) {
            store.releaseClaim(invoiceId, BillingInvoiceStatus.ISSUED, now())
            throw ex
        }
    }

    /**
     * True when the PDF of [invoice] is stored, storing it first when Qonto has generated it. False while Qonto has no
     * `attachment_id` yet, or when Qonto or its storage does not answer, or the link expired (all retried later).
     */
    private fun pdfStored(invoice: BillingInvoice, accessToken: String): Boolean {
        if (documentRepository.existsById(invoice.id)) return true
        return try {
            val attachmentId = gateway.getInvoice(accessToken, invoice.qontoInvoiceId!!).attachmentId ?: return false
            val bytes = gateway.downloadAttachment(gateway.getAttachment(accessToken, attachmentId))
            store.storePdf(invoice.id, fileName(invoice.qontoInvoiceNumber!!), bytes, now())
            true
        } catch (ex: QontoUnavailableException) {
            log.warn("PDF of invoice {} not read at Qonto: {}", invoice.id, ex.javaClass.simpleName)
            false
        } catch (ex: QontoRequestRefusedException) {
            log.warn("PDF of invoice {} refused by Qonto: HTTP {} {}", invoice.id, ex.status, ex.errorCode)
            false
        }
    }

    /**
     * The channel of [invoice]: [BillingInvoiceSendChannel.E_INVOICE] once Qonto accepted it for the network, otherwise
     * [BillingInvoiceSendChannel.EMAIL]; null when Qonto did not answer (retried later, the call is replayable).
     */
    private fun channel(invoice: BillingInvoice, profile: AssociationProfile, accessToken: String): BillingInvoiceSendChannel? {
        if (!properties.invoiceIssue.eInvoicingEnabled) return BillingInvoiceSendChannel.EMAIL
        val clientId = profile.qontoClientId ?: return BillingInvoiceSendChannel.EMAIL
        try {
            val reachable = try {
                gateway.getClient(accessToken, clientId).eInvoicingReachable == true
            } catch (ex: QontoRequestRefusedException) {
                log.warn("Qonto client of invoice {} not read: HTTP {} {}", invoice.id, ex.status, ex.errorCode)
                false
            }
            if (!reachable) return BillingInvoiceSendChannel.EMAIL
            gateway.sendInvoiceByEInvoice(accessToken, invoice.qontoInvoiceId!!)
            return BillingInvoiceSendChannel.E_INVOICE
        } catch (ex: QontoRequestRefusedException) {
            log.warn("Qonto refused the e-invoicing of invoice {}: HTTP {} {}", invoice.id, ex.status, ex.errorCode)
            alerts.reportForSubject(
                TechnicalAlertKind.QONTO_E_INVOICE_SEND_REFUSED,
                "organisation Qonto de CommonLink",
                "HTTP ${ex.status} ${ex.errorCode ?: ""} sur la facture n° ${invoice.qontoInvoiceNumber} : facture électronique non " +
                    "activée chez Qonto, ou SIREN de CommonLink absent de l'Annuaire ; facture envoyée en PDF par e-mail. " +
                    "Prochaine étape : activer la facture électronique dans Qonto.",
            )
            return BillingInvoiceSendChannel.EMAIL
        } catch (ex: QontoUnavailableException) {
            log.warn("Qonto did not answer for the e-invoicing of invoice {}: {}", invoice.id, ex.javaClass.simpleName)
            return null
        }
    }

    /** The e-mail of [invoice]: direct debit when the association has an approved mandate with its RUM, transfer otherwise. */
    private fun email(
        invoice: BillingInvoice,
        recipient: String,
        channel: BillingInvoiceSendChannel,
        account: QontoBankAccount,
    ): MonthlyInvoiceEmail {
        val mandate = mandateRepository.findFirstByAssociationIdAndStatusIn(invoice.associationId, listOf(DirectDebitMandateStatus.APPROVED))
            ?.takeIf { !it.uniqueMandateReference.isNullOrBlank() }
        val pdf = if (channel == BillingInvoiceSendChannel.EMAIL) documentRepository.findById(invoice.id).orElseThrow() else null
        return MonthlyInvoiceEmail(
            recipient = recipient,
            invoiceNumber = invoice.qontoInvoiceNumber!!,
            billedMonth = invoice.periodMonth,
            totalAmount = invoice.totalAmount,
            dueDate = invoice.dueDate!!,
            channel = channel,
            settlement = if (mandate != null) BillingInvoiceSettlement.DIRECT_DEBIT else BillingInvoiceSettlement.TRANSFER,
            uniqueMandateReference = mandate?.uniqueMandateReference,
            maskedIban = mandate?.let { IbanMask.mask(it.iban) ?: DirectDebitMandatePdfService.NOT_PROVIDED },
            creditorName = creditor.name,
            creditorIcs = creditor.ics,
            creditorIban = if (mandate == null) account.iban else null,
            creditorBic = if (mandate == null) account.bic else null,
            dashboardUrl = frontendUrl.trimEnd('/') + properties.invoiceIssue.invoicesPagePath,
            pdfFileName = pdf?.fileName,
            pdfBytes = pdf?.pdfBytes,
        )
    }

    /** Records [problem] on `ISSUED` [invoice] (lease released) and alerts once per change. */
    private fun waiting(
        invoice: BillingInvoice,
        profile: AssociationProfile,
        problem: BillingInvoiceIssueProblem,
        event: String,
    ): MonthlyInvoiceDeliveryOutcome {
        if (store.recordProblem(invoice.id, BillingInvoiceStatus.ISSUED, problem, now())) {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_INVOICE_WAITING,
                MonthlyInvoiceIssueService.alertSubject(profile, invoice, problem),
                MonthlyInvoiceIssueService.alertDetail(invoice, "$event ($problem), facture émise chez Qonto mais pas envoyée", "nouvel essai automatique toutes les 15 min"),
            )
        }
        return MonthlyInvoiceDeliveryOutcome.WAITING
    }

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
