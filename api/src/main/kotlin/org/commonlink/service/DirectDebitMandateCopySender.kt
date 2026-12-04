package org.commonlink.service

import org.commonlink.config.SepaCreditorProperties
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateDocumentRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.util.IbanMask
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Sends the copy e-mail of a signed SEPA direct debit mandate (SEPA mandate sprint S4, decision 15): the mandate's
 * information as text and its stored PDF attached, to the signer's account e-mail and to the association's contact
 * e-mail if different. Sent once: `emailed_at` is written after a successful send, and a document already sent is left
 * alone. A separate bean from [DirectDebitMandateDocumentService] so that its transaction applies.
 */
@Component
class DirectDebitMandateCopySender(
    private val documentRepository: DirectDebitMandateDocumentRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val profileRepository: AssociationProfileRepository,
    private val emailService: EmailService,
    private val creditor: SepaCreditorProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of `emailed_at`; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /**
         * The copy's recipients: [signerEmail], then [contactEmail] unless blank or the same address (case and
         * surrounding spaces ignored).
         */
        fun recipients(signerEmail: String, contactEmail: String?): List<String> =
            listOfNotNull(signerEmail, contactEmail)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }

        /** Name of the attached PDF: `mandat-prelevement-<RUM>.pdf`, anything but letters, digits and `-` replaced. */
        fun fileName(uniqueMandateReference: String?): String =
            "mandat-prelevement-${(uniqueMandateReference ?: "sans-reference").replace(Regex("[^A-Za-z0-9-]"), "-")}.pdf"
    }

    /**
     * Sends the copy of mandate [mandateId] if its document exists and was not sent yet, then records `emailed_at`.
     *
     * @return True when the e-mail was sent by this call.
     * @throws RuntimeException when the send fails; nothing is recorded, the caller reports it.
     */
    @Transactional
    fun send(mandateId: UUID): Boolean {
        val document = documentRepository.findByMandateId(mandateId) ?: return false
        if (document.emailedAt != null) return false
        val mandate = mandateRepository.findById(mandateId).orElseThrow()
        val profile = profileRepository.findById(mandate.associationId).orElseThrow()

        emailService.sendDirectDebitMandateCopy(
            DirectDebitMandateCopyEmail(
                recipients = recipients(mandate.requestedByEmail, profile.contactEmail),
                associationName = profile.name,
                uniqueMandateReference = mandate.uniqueMandateReference ?: DirectDebitMandatePdfService.NOT_PROVIDED,
                maskedIban = IbanMask.mask(mandate.iban) ?: DirectDebitMandatePdfService.NOT_PROVIDED,
                signedOn = DirectDebitMandatePdfService.signatureDate(mandate.signedAt),
                signerName = mandate.signerName,
                signerRole = mandate.signerRole,
                creditorName = creditor.name,
                creditorIcs = creditor.ics,
                fileName = fileName(mandate.uniqueMandateReference),
                pdfBytes = document.pdfBytes,
            ),
        )
        document.emailedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        documentRepository.save(document)
        log.info("Copy of direct debit mandate {} sent", mandateId)
        return true
    }
}
