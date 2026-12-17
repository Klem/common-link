package org.commonlink.service

import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.service.accounting.AccountingOperationService
import org.commonlink.util.IbanMask
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** What [DirectDebitMandateNoticeService] did with one notice. */
enum class DirectDebitMandateNoticeOutcome {
    /** The e-mail left. */
    SENT,

    /** Not sent, and never will be: nothing is left to announce (no campaign suspended, no invoice to pay, or a new mandate). */
    CANCELED,

    /** Not sent this pass (lease of another instance, no address, no IBAN, SMTP failure): retried at the next pass. */
    WAITING,
}

/**
 * Sends the e-mails about a SEPA direct debit mandate queued by the billing pass (billing sprint F6 bis, plan F;
 * table `direct_debit_mandate_notices`), as a step of the debit pass ([BillingDebitService.runPending]), right after the
 * revocations are applied ([BillingRevocationService.apply]) and the invoices due taken up on the mandates newly signed
 * ([BillingNewMandateStore.takeUp]). Two kinds, each notice neither sent nor canceled taken under a lease of [LEASE]
 * ([DirectDebitMandateNoticeStore.claim]), its content computed when it leaves, from what is true at that moment.
 *
 * **E-mail 7** of Julian's texts of 10/12/2026 ([DirectDebitMandateNoticeKind.REVOKED], [sendRevoked]):
 *
 * 1. a mandate signed since (`APPROVED`) → canceled: the collection resumed, the invoices due go to the new mandate
 *    (plan H);
 * 2. the collection is suspended when a campaign of the association is published or paused
 *    ([DirectDebitMandateRevocationGuard.PUBLISHED]); the invoices listed are those to pay by transfer, not contested
 *    ([BillingInvoiceRepository.findPayableByTransfer]); neither → canceled (paid by transfer meanwhile);
 * 3. no contact e-mail, or invoices to list without our IBAN → alerted (throttled) or logged, retried;
 * 4. the e-mail leaves ([EmailService.sendMandateRevoked]), then [DirectDebitMandateNoticeStore.markSent]; a failure
 *    releases the lease.
 *
 * **New mandate** ([DirectDebitMandateNoticeKind.SIGNED_WITH_DUE], [sendSigned]; Julian's text of 15/12/2026):
 * 1. the mandate is no longer in force → canceled (a revocation moves its invoices to a transfer, a replacement takes
 *    them up on the newer mandate);
 * 2. the invoices listed are those still `NOTICE_DUE` on that mandate and not contested; a contested one is left
 *    waiting and alerted (announced by hand once answered); none → canceled;
 * 3. no contact e-mail → alerted (throttled), retried;
 * 4. the date is the one already fixed while still at least 10 days ahead, else the first 15th at least 10 days after
 *    today and not before any invoice's due date ([BillingPeriod.postponementDateOf]), written before the e-mail
 *    ([DirectDebitMandateNoticeStore.fixDate]); the e-mail leaves ([EmailService.sendMandateSigned]), then
 *    [DirectDebitMandateNoticeStore.markSignedSent] makes the invoices `SENT` with that date. A failure releases the
 *    lease: no debit is ever created before its notice.
 */
@Service
class DirectDebitMandateNoticeService(
    private val noticeRepository: DirectDebitMandateNoticeRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val invoiceRepository: BillingInvoiceRepository,
    private val campaignRepository: CampaignRepository,
    private val profileRepository: AssociationProfileRepository,
    private val suspensionRepository: BillingSuspensionRepository,
    private val store: DirectDebitMandateNoticeStore,
    private val emailService: EmailService,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the leases and of the revocation day; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Lease of an instance on a notice, far above an SMTP sending. */
        val LEASE: Duration = Duration.ofMinutes(10)
    }

    /**
     * Sends the e-mails 7 due, then the new mandate e-mails due (see the class description). A failure on one notice is
     * logged (id only), alerted, its lease released, and the others go on; a lost Qonto connection ends the step.
     *
     * @param pass The pass's settlement account (our IBAN and BIC).
     * @return how many e-mails left.
     */
    fun sendDue(pass: BillingQontoContext.Pass): Int =
        sendDue(DirectDebitMandateNoticeKind.REVOKED) { sendRevoked(it, pass) } +
            sendDue(DirectDebitMandateNoticeKind.SIGNED_WITH_DUE) { sendSigned(it) }

    /** The notices of [kind] due, each sent by [send] (see [sendDue]). */
    private fun sendDue(kind: DirectDebitMandateNoticeKind, send: (DirectDebitMandateNotice) -> DirectDebitMandateNoticeOutcome): Int {
        var sent = 0
        noticeRepository.findToSend(kind, now().minus(LEASE)).forEach { notice ->
            try {
                if (send(notice) == DirectDebitMandateNoticeOutcome.SENT) sent++
            } catch (ex: QontoNotConfiguredException) {
                store.release(notice.id, now())
                throw ex
            } catch (ex: QontoUnauthorizedException) {
                store.release(notice.id, now())
                throw ex
            } catch (ex: Exception) {
                log.warn("Mandate notice {} failed in the debit pass: {}", notice.id, ex.javaClass.simpleName)
                store.release(notice.id, now())
                alerts.reportForSubject(
                    TechnicalAlertKind.BILLING_DEBIT_STEP_FAILED,
                    "e-mail du mandat de prélèvement, échec inattendu ${ex.javaClass.simpleName}",
                    "avis ${notice.id} ; nouvel essai au passage suivant (journal : « failed in the debit pass »)",
                )
            }
        }
        return sent
    }

    /** E-mail 7 of [notice] (see the class description). */
    internal fun sendRevoked(notice: DirectDebitMandateNotice, pass: BillingQontoContext.Pass): DirectDebitMandateNoticeOutcome {
        if (!store.claim(notice.id, now(), now().minus(LEASE))) return DirectDebitMandateNoticeOutcome.WAITING
        val mandate = mandateRepository.findById(notice.mandateId).orElseThrow()
        val associationId = mandate.associationId
        if (mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) != null) {
            return cancel(notice, "a new mandate is signed")
        }
        val suspended = campaignRepository.existsByAssociationIdAndStatusIn(associationId, DirectDebitMandateRevocationGuard.PUBLISHED)
        val invoices = invoiceRepository.findPayableByTransfer(associationId)
        if (!suspended && invoices.isEmpty()) return cancel(notice, "nothing left to announce")
        val profile = profileRepository.findById(associationId).orElseThrow()
        val recipient = profile.contactEmail?.trim()?.ifEmpty { null }
        if (recipient == null) {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_DEBIT_WAITING,
                "association ${profile.name} ($associationId), e-mail 7 sans adresse",
                "aucune adresse de contact : e-mail de révocation du mandat de prélèvement non envoyé ; renseigner l'adresse " +
                    "de contact de l'association, nouvel essai à chaque passage",
            )
            return waiting(notice)
        }
        if (invoices.isNotEmpty() && pass.account.iban.isNullOrBlank()) {
            log.warn("Mandate notice {} waits: Qonto gives no IBAN for the settlement account", notice.id)
            return waiting(notice)
        }
        val email = MandateRevokedEmail(
            recipient = recipient,
            revokedOn = parisDay(mandate.revokedAt ?: now()),
            rejectedInvoiceNumber = notice.invoiceId?.let { invoiceRepository.findById(it).orElse(null)?.qontoInvoiceNumber },
            collectionSuspended = suspended,
            invoices = invoices.map { MandateRevokedEmail.Invoice(it.qontoInvoiceNumber!!, it.periodMonth, it.totalAmount) },
            creditorIban = if (invoices.isEmpty()) null else pass.account.iban,
            creditorBic = if (invoices.isEmpty()) null else pass.account.bic,
        )
        try {
            emailService.sendMandateRevoked(email)
        } catch (ex: Exception) {
            log.warn("Mandate notice {} not sent: {}", notice.id, ex.javaClass.simpleName)
            return waiting(notice)
        }
        store.markSent(notice.id, now())
        log.info("E-mail 7 of mandate {} sent ({} invoices, suspended: {})", mandate.id, invoices.size, suspended)
        return DirectDebitMandateNoticeOutcome.SENT
    }

    /** The new mandate e-mail of [notice] (see the class description). */
    internal fun sendSigned(notice: DirectDebitMandateNotice): DirectDebitMandateNoticeOutcome {
        if (!store.claim(notice.id, now(), now().minus(LEASE))) return DirectDebitMandateNoticeOutcome.WAITING
        val mandate = mandateRepository.findById(notice.mandateId).orElseThrow()
        if (mandate.status != DirectDebitMandateStatus.APPROVED) return cancel(notice, "the mandate is no longer in force")
        val associationId = mandate.associationId
        val due = invoiceRepository.findByAssociationIdAndAnnouncedMandateIdOrderByPeriodMonthAsc(associationId, mandate.id!!)
            .filter { it.status == BillingInvoiceStatus.NOTICE_DUE }
        val profile = profileRepository.findById(associationId).orElseThrow()
        due.filter { it.contestedAt != null }.forEach { contested ->
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_DEBIT_WAITING,
                BillingDebitService.alertSubject(profile.name, contested, "contestée avant l'annonce sur le nouveau mandat de prélèvement"),
                "facture reprise sur le nouveau mandat de prélèvement puis contestée avant l'e-mail qui l'annonce : elle n'y figure pas ; " +
                    "une fois la contestation tranchée, l'annoncer et la faire régler à la main",
            )
        }
        val invoices = due.filter { it.contestedAt == null }
        if (invoices.isEmpty()) return cancel(notice, "nothing left to announce")
        val recipient = profile.contactEmail?.trim()?.ifEmpty { null }
        if (recipient == null) {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_DEBIT_WAITING,
                "association ${profile.name} ($associationId), e-mail du nouveau mandat de prélèvement sans adresse",
                "aucune adresse de contact : e-mail annonçant le prélèvement des factures dues sur le nouveau mandat de prélèvement " +
                    "non envoyé, aucun prélèvement créé ; renseigner l'adresse de contact de l'association, nouvel essai à chaque passage",
            )
            return waiting(notice)
        }
        val earliest = BillingPeriod.postponementDateOf(parisDay(now()))
        val date = notice.collectionDate?.takeIf { !it.isBefore(earliest) }
            ?: maxOf(earliest, invoices.maxOf { it.dueDate!! })
        if (notice.collectionDate != date) store.fixDate(notice.id, date, now())
        val email = MandateSignedEmail(
            recipient = recipient,
            signedOn = DirectDebitMandateStandingService.signedOn(mandate.signedAt)!!,
            collectionDate = date,
            maskedIban = IbanMask.mask(mandate.iban) ?: DirectDebitMandatePdfService.NOT_PROVIDED,
            collectionResumed = resumesCollection(mandate),
            invoices = invoices.map { MandateSignedEmail.Invoice(it.qontoInvoiceNumber!!, it.periodMonth, it.totalAmount) },
        )
        try {
            emailService.sendMandateSigned(email)
        } catch (ex: Exception) {
            log.warn("Mandate notice {} not sent: {}", notice.id, ex.javaClass.simpleName)
            return waiting(notice)
        }
        store.markSignedSent(notice.id, mandate.id!!, invoices.map { it.id }, date, now())
        log.info("New mandate e-mail of mandate {} sent ({} invoices due on {})", mandate.id, invoices.size, date)
        return DirectDebitMandateNoticeOutcome.SENT
    }

    /**
     * Whether signing [mandate] resumes the donation collection (Julian's text of 15/12/2026, « La collecte de vos
     * campagnes reprend. »): the association's signed mandate before it suspended the collection
     * ([DirectDebitMandateStandingService.suspends]: ended by a revocation) and a campaign is published or paused
     * ([DirectDebitMandateRevocationGuard.PUBLISHED]), as e-mail 7 says the collection is suspended; never while a
     * suspension for non-payment is in force (Julian's answers of 17/12/2026: it stays in force until the invoices taken
     * up are paid, so the collection does not resume with the signature).
     */
    private fun resumesCollection(mandate: DirectDebitMandate): Boolean {
        if (suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(mandate.associationId) != null) return false
        val previous = mandateRepository.findByAssociationIdOrderByCreatedAtDesc(mandate.associationId)
            .dropWhile { it.id != mandate.id }
            .drop(1)
            .firstOrNull { it.signedAt != null }
        return DirectDebitMandateStandingService.suspends(previous) &&
            campaignRepository.existsByAssociationIdAndStatusIn(mandate.associationId, DirectDebitMandateRevocationGuard.PUBLISHED)
    }

    /** [notice] not sent this pass: lease released. */
    private fun waiting(notice: DirectDebitMandateNotice): DirectDebitMandateNoticeOutcome {
        store.release(notice.id, now())
        return DirectDebitMandateNoticeOutcome.WAITING
    }

    /** [notice] useless now: canceled. */
    private fun cancel(notice: DirectDebitMandateNotice, why: String): DirectDebitMandateNoticeOutcome {
        store.cancel(notice.id, now())
        log.info("Mandate notice {} canceled: {}", notice.id, why)
        return DirectDebitMandateNoticeOutcome.CANCELED
    }

    /** The Paris day of [instant]. */
    private fun parisDay(instant: Instant): LocalDate = LocalDate.ofInstant(instant, AccountingOperationService.ZONE)

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
