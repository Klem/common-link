package org.commonlink.service

import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Follows the outcome of the debits at Qonto (billing sprints F5 and F6, C80 to C83), called by the debit pass for each
 * debit due for a re-read: no webhook (Klem, 10/12), the re-read of **our** subscription's collection decides.
 *
 * - [follow]: reads the collection of the debit's subscription (one per one-off subscription; several → the latest,
 *   logged), applies it ([BillingDebitStore.applyCollection]: a failure moves the invoice as Julian's table says) and
 *   raises one alert per change, whose next step says what the application does (new presentation, postponement,
 *   transfer) or what is left to do by hand. The postponed presentation failing too raises
 *   [TechnicalAlertKind.BILLING_INVOICE_TRANSFER_DUE] (article 31). Settled → the invoice is marked paid at Qonto at once;
 *   reversed after being marked paid → marked unpaid at Qonto at once ([unmarkPaid]).
 * - [markPaid]: marks a `PAID` invoice paid at Qonto on the Paris day of its payment (replayable, proven in F1);
 *   Qonto unreachable → retried at the next pass; refused → alerted (repeated at most once per cooldown).
 * - [unmarkPaid]: marks an invoice no longer `PAID` unpaid at Qonto (F6, plan E); retried at each pass until done.
 *
 * Every alert subject carries the debit date, so that the failures of the successive presentations of one invoice are
 * each alerted (the throttling key includes the subject).
 */
@Service
class BillingDebitFollower(
    private val invoiceRepository: BillingInvoiceRepository,
    private val profileRepository: AssociationProfileRepository,
    private val store: BillingDebitStore,
    private val gateway: QontoGateway,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the re-reads; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /**
     * Re-reads the collection of [debit] with [accessToken] and applies it.
     *
     * @return what changed.
     */
    fun follow(debit: BillingDebit, accessToken: String): BillingDebitChange {
        val subscriptionId = debit.qontoSubscriptionId ?: return BillingDebitChange.NONE
        val page = gateway.listDirectDebitCollections(accessToken, subscriptionId, 1)
        if (page.collections.size > 1) log.warn("Debit {}: {} collections at Qonto, the latest is read", debit.id, page.collections.size)
        val collection = page.collections.maxByOrNull { it.collectionDate ?: LocalDate.MIN }
        if (collection == null) {
            store.markFollowed(debit.id, now())
            return BillingDebitChange.NONE
        }
        val applied = store.applyCollection(debit.id, collection, now())
        if (applied.change == BillingDebitChange.NONE) return applied.change
        val invoice = invoiceRepository.findById(debit.invoiceId).orElseThrow()
        val date = MonthlyInvoiceTexts.date(debit.collectionDate)
        when (applied.change) {
            BillingDebitChange.COLLECTED -> log.info("Debit {} collected (on_hold)", debit.id)
            BillingDebitChange.SETTLED -> {
                log.info("Debit {} settled: invoice {} paid", debit.id, invoice.id)
                if (invoice.status == BillingInvoiceStatus.PAID && invoice.qontoMarkedPaidAt == null) markPaid(invoice, accessToken)
            }
            BillingDebitChange.FAILED, BillingDebitChange.REVERSED -> {
                val unmarked = applied.markedAtQonto && invoice.status != BillingInvoiceStatus.PAID && unmarkPaid(invoice, accessToken)
                val kind = when {
                    applied.transferReason == BillingInvoiceTransferReason.POSTPONEMENT_FAILED -> TechnicalAlertKind.BILLING_INVOICE_TRANSFER_DUE
                    applied.change == BillingDebitChange.FAILED -> TechnicalAlertKind.BILLING_DEBIT_FAILED
                    else -> TechnicalAlertKind.BILLING_DEBIT_REVERSED
                }
                val motif = (if (applied.change == BillingDebitChange.FAILED) "rejet du " else "retour du ") + date
                alert(
                    kind, invoice, motif,
                    "prélèvement du $date ${collection.status} chez Qonto" + reasonOf(collection),
                    nextStep(applied, invoice) + when {
                        unmarked -> " ; facture repassée « non payée » dans Qonto"
                        applied.markedAtQonto && invoice.status != BillingInvoiceStatus.PAID -> " ; repasser la facture « non payée » dans Qonto (nouvel essai automatique à chaque passage)"
                        else -> ""
                    },
                )
            }
            BillingDebitChange.UNKNOWN_STATUS -> alert(
                TechnicalAlertKind.BILLING_DEBIT_WAITING, invoice, "statut inconnu du $date",
                "statut Qonto inconnu « ${collection.status} » pour le prélèvement du $date",
                "vérifier le prélèvement dans Qonto ; relu à chaque passage",
            )
            BillingDebitChange.NONE -> Unit
        }
        return applied.change
    }

    /**
     * Marks `PAID` [invoice] paid at Qonto (C82) and records it. Qonto refusing: the invoice is re-read; already `paid`
     * → recorded, silently when Qonto's payment day is the day sent (our own earlier call whose answer was lost),
     * otherwise with the alert [TechnicalAlertKind.BILLING_DEBIT_TRANSFER_OVERLAP] (a transfer paid it as well, possibly
     * within the hour before the [BillingTransferWatcher] re-read it: the finance team refunds the transfer by hand);
     * not `paid` → alerted (repeated at most once per cooldown). Qonto unreachable → retried at the next pass.
     *
     * @return true when recorded by this call.
     */
    fun markPaid(invoice: BillingInvoice, accessToken: String): Boolean {
        val paidAt = invoice.paidAt ?: return false
        try {
            gateway.markInvoiceAsPaid(accessToken, invoice.qontoInvoiceId!!, BillingPeriod.dayOf(paidAt))
        } catch (ex: QontoUnavailableException) {
            log.warn("Invoice {} not marked paid at Qonto yet: {}", invoice.id, ex.javaClass.simpleName)
            return false
        } catch (ex: QontoRequestRefusedException) {
            val qonto = qontoInvoiceOf(invoice, accessToken)
            if (qonto?.status != "paid") {
                log.warn("Qonto refused to mark invoice {} paid: {}", invoice.id, ex.message)
                alert(
                    TechnicalAlertKind.BILLING_DEBIT_WAITING, invoice, "marquage payé refusé",
                    "prélèvement réglé, mais Qonto refuse de marquer la facture payée (HTTP ${ex.status}${ex.errorCode?.let { ", $it" } ?: ""})",
                    "marquer la facture payée dans Qonto à la main ; nouvel essai à chaque passage",
                )
                return false
            }
            val qontoDay = BillingPeriod.dayOf(BillingDebitService.paidAtOf(qonto.paidAt, now()))
            if (qontoDay != BillingPeriod.dayOf(paidAt)) {
                log.warn("Invoice {} paid at Qonto on {} besides its settled debit: alerted", invoice.id, qontoDay)
                alert(
                    TechnicalAlertKind.BILLING_DEBIT_TRANSFER_OVERLAP, invoice, "virement et prélèvement réglés",
                    "prélèvement réglé le ${MonthlyInvoiceTexts.date(BillingPeriod.dayOf(paidAt))}, mais la facture était déjà payée chez Qonto " +
                        "le ${MonthlyInvoiceTexts.date(qontoDay)} (virement ou marquage à la main)",
                    "vérifier dans Qonto, puis rembourser le virement à l'association à la main (e-mail 8)",
                )
            } else {
                log.info("Invoice {} already paid at Qonto", invoice.id)
            }
        }
        return store.markQontoPaid(invoice.id, now())
    }

    /**
     * Marks [invoice], no longer `PAID` (a reversed debit), unpaid at Qonto (F6, plan E) and records it, so that the
     * transfer re-read reads it again. Qonto refusing: the invoice is re-read, already `unpaid` → recorded; otherwise
     * alerted (repeated at most once per cooldown). Qonto unreachable → retried at the next pass.
     *
     * @return true when the invoice is recorded unpaid at Qonto by this call.
     */
    fun unmarkPaid(invoice: BillingInvoice, accessToken: String): Boolean {
        try {
            gateway.unmarkInvoiceAsPaid(accessToken, invoice.qontoInvoiceId!!)
        } catch (ex: QontoUnavailableException) {
            log.warn("Invoice {} not marked unpaid at Qonto yet: {}", invoice.id, ex.javaClass.simpleName)
            return false
        } catch (ex: QontoRequestRefusedException) {
            if (qontoStatusOf(invoice, accessToken) != "unpaid") {
                log.warn("Qonto refused to mark invoice {} unpaid: {}", invoice.id, ex.message)
                alert(
                    TechnicalAlertKind.BILLING_DEBIT_WAITING, invoice, "marquage non payé refusé",
                    "prélèvement remboursé ou rejeté, mais Qonto refuse de repasser la facture « non payée » (HTTP ${ex.status}${ex.errorCode?.let { ", $it" } ?: ""})",
                    "repasser la facture « non payée » dans Qonto à la main ; nouvel essai à chaque passage",
                )
                return false
            }
        }
        log.info("Invoice {} marked unpaid at Qonto", invoice.id)
        return store.clearQontoPaid(invoice.id, now())
    }

    /** Status of [invoice] at Qonto, re-read after a refusal; null when Qonto does not answer it. */
    private fun qontoStatusOf(invoice: BillingInvoice, accessToken: String): String? = qontoInvoiceOf(invoice, accessToken)?.status

    /** [invoice] at Qonto, re-read after a refusal; null when Qonto does not answer it. */
    private fun qontoInvoiceOf(invoice: BillingInvoice, accessToken: String): QontoInvoice? =
        try {
            gateway.getInvoice(accessToken, invoice.qontoInvoiceId!!)
        } catch (read: QontoException) {
            if (read is QontoUnauthorizedException) throw read
            null
        }

    /**
     * What the application does next for an invoice whose debit failed (the alert's next step, J12). A failure on
     * CommonLink's side or at Qonto is presented again without counting (notice `RETRY`, Julian, 15/12/2026), whatever
     * the presentation: checked before the presentation number.
     */
    private fun nextStep(applied: BillingDebitApplied, invoice: BillingInvoice): String = when (applied.invoiceStatus) {
        null -> "facture « ${invoice.status} » : rien d'automatique, vérifier dans Qonto"
        BillingInvoiceStatus.NOTICE_DUE ->
            if (applied.failure == BillingDebitFailure.OUR_SIDE) {
                "motif de notre côté (compte Qonto) : ne compte pas comme un refus ; vérifier le compte Qonto ; " + BillingDebitService.RETRY_NEXT_STEP
            } else if (applied.failure == BillingDebitFailure.QONTO_DECLINED) {
                "refusé ou annulé par Qonto, pas par la banque ; " + BillingDebitService.RETRY_NEXT_STEP
            } else if (applied.presentation == BillingDebitStore.LAST_PRESENTATION) {
                "report au prélèvement du 15 (au moins 10 jours après l'e-mail) annoncé par e-mail à l'association"
            } else {
                "nouvelle présentation (au moins 10 jours après l'e-mail) annoncée par e-mail à l'association"
            }
        BillingInvoiceStatus.TRANSFER_DUE -> when (applied.transferReason) {
            BillingInvoiceTransferReason.POSTPONEMENT_FAILED ->
                "article 31 : facture « à régler par virement », e-mail envoyé à l'association ; envoyer le préavis à la main"
            BillingInvoiceTransferReason.REFUND_WITHOUT_MANDATE ->
                "plus de mandat de prélèvement en vigueur : facture « à régler par virement », aucun e-mail (e-mail 6 B supprimé " +
                    "le 15/12/2026) ; prévenir l'association à la main, la facture sera reprise par son prochain mandat de prélèvement"
            else ->
                "mandat de prélèvement révoqué ou bloqué : jamais présenté de nouveau, facture « à régler par virement » ; " +
                    "s'il est encore en vigueur, CommonLink l'annule chez Qonto au passage suivant (collecte suspendue si une " +
                    "campagne est publiée, autres factures dues « à régler par virement », e-mail 7 à l'association) ; " +
                    "mandat déjà remplacé : rien à annuler, prévenir l'association"
        }
        // SETTLEMENT_FAILED: since Julian's rule of 15/12/2026, only a refund contested as unauthorized (MD01).
        else -> when (applied.failure) {
            BillingDebitFailure.UNAUTHORIZED_REFUND ->
                "remboursement pour prélèvement non autorisé : jamais présenté de nouveau ; traiter à la main avec l'association"
            else -> "facture « ${invoice.status} » : traiter à la main avec l'association"
        }
    }

    /** « ; motif <group> (code <code>) » of a failed [collection], when Qonto gives them. */
    private fun reasonOf(collection: QontoDirectDebitCollection): String =
        listOfNotNull(collection.statusReasonGroup?.let { "motif $it" }, collection.statusReasonCode?.let { "code $it" })
            .joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }

    /** One settlement alert of [invoice] (J12: association, number, amount, event, next step). */
    private fun alert(kind: TechnicalAlertKind, invoice: BillingInvoice, motif: String, event: String, next: String) {
        val name = profileRepository.findById(invoice.associationId).map { it.name }.orElse("?")
        alerts.reportForSubject(
            kind,
            BillingDebitService.alertSubject(name, invoice, motif),
            MonthlyInvoiceIssueService.alertDetail(invoice, event, next),
        )
    }

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
