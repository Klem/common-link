package org.commonlink.service

import org.commonlink.dto.DirectDebitMandatePdfDownload
import org.commonlink.entity.DirectDebitMandateDocument
import org.commonlink.event.DirectDebitMandateApprovedEvent
import org.commonlink.exception.DirectDebitMandateNotFoundException
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateDocumentRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * What follows the signature of a SEPA direct debit mandate (SEPA mandate sprint S4), on [DirectDebitMandateApprovedEvent]:
 * - [storePdf], **before the commit** of the move to `APPROVED`: the PDF is produced and stored in the same transaction,
 *   so a signed mandate never lacks its PDF (pure computation, no external call). A failure cancels the move; it is
 *   applied again by the next re-read: the mandate reconciler (hourly, absent in demo mode) or the association's next
 *   signature request. Not by Qonto: the webhook was answered 200 before its re-read, so it is never sent again;
 * - [sendCopy], **after the commit**, asynchronously: the copy e-mail ([DirectDebitMandateCopySender]). A failed send is
 *   not retried (decided 04/12): logged without its message, with a technical alert; the PDF stays downloadable.
 *
 * Also serves the PDF of the mandate the tab shows ([currentPdf]), from the database only: never regenerated.
 */
@Service
class DirectDebitMandateDocumentService(
    private val mandateRepository: DirectDebitMandateRepository,
    private val documentRepository: DirectDebitMandateDocumentRepository,
    private val profileRepository: AssociationProfileRepository,
    private val pdfService: DirectDebitMandatePdfService,
    private val copySender: DirectDebitMandateCopySender,
    private val alerts: ObjectProvider<TechnicalAlertService>,
    private val standingService: DirectDebitMandateStandingService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of `generated_at`; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /**
     * Produces and stores the PDF of the mandate of [event], inside the transaction that moved it to `APPROVED`.
     * Idempotent: a mandate that already has its document is left alone.
     */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    fun storePdf(event: DirectDebitMandateApprovedEvent) {
        val mandateId = event.mandateId
        if (documentRepository.findByMandateId(mandateId) != null) return
        val mandate = mandateRepository.findById(mandateId).orElseThrow { NotFoundException("Direct debit mandate not found") }
        val profile = profileRepository.findById(mandate.associationId)
            .orElseThrow { NotFoundException("Association not found") }
        documentRepository.save(
            DirectDebitMandateDocument(
                mandateId = mandateId,
                pdfBytes = pdfService.generate(mandate, profile),
                generatedAt = clock.instant().truncatedTo(ChronoUnit.MICROS),
            ),
        )
        log.info("PDF of direct debit mandate {} stored", mandateId)
    }

    /**
     * Sends the copy e-mail of the mandate of [event], once its move to `APPROVED` is committed. Never throws: a failure
     * is logged (exception class only: its message may carry an address) and raised as a technical alert.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun sendCopy(event: DirectDebitMandateApprovedEvent) {
        runCatching { copySender.send(event.mandateId) }.onFailure {
            log.warn("Copy e-mail of direct debit mandate {} not sent: {}", event.mandateId, it.javaClass.simpleName)
            alerts.ifAvailable?.reportForSubject(
                TechnicalAlertKind.DIRECT_DEBIT_MANDATE_COPY_NOT_SENT,
                "direct debit mandate ${event.mandateId}",
            )
        }
    }

    /**
     * The stored PDF of the mandate the tab shows ([DirectDebitMandateStanding.shown]) for the association of user
     * [userId]: the signed (`APPROVED`) mandate, else the revoked one while it suspends the collection (SEPA mandate
     * sprint S6.2). Reads the database only.
     *
     * @throws NotFoundException when the user has no association profile.
     * @throws DirectDebitMandateNotFoundException when the association has no such mandate, or it has no stored PDF
     *   (404 `NO_ACTIVE_MANDATE`).
     */
    @Transactional(readOnly = true)
    fun currentPdf(userId: UUID): DirectDebitMandatePdfDownload {
        val profile = profileRepository.findByUserId(userId).orElseThrow { NotFoundException("Association profile not found") }
        val mandate = standingService.standing(profile.id!!).shown
            ?: throw DirectDebitMandateNotFoundException("No signed direct debit mandate")
        val document = documentRepository.findByMandateId(mandate.id!!)
            ?: throw DirectDebitMandateNotFoundException("No PDF for the direct debit mandate")
        return DirectDebitMandatePdfDownload(DirectDebitMandateCopySender.fileName(mandate.uniqueMandateReference), document.pdfBytes)
    }
}
