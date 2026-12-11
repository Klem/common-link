package org.commonlink.service

import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingInvoice
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Follows the outcome of the debits at Qonto (billing sprint F5, plan F5.3, C80 to C83), called by the debit pass for
 * each debit due for a re-read: no webhook (Klem, 10/12), the re-read of **our** subscription's collection decides.
 *
 * - [follow]: reads the collection of the debit's subscription (one per one-off subscription; several → the latest,
 *   logged), applies it ([BillingDebitStore.applyCollection]) and raises one alert per change: failed
 *   ([TechnicalAlertKind.BILLING_DEBIT_FAILED], « révocation probable » for `no_mandate`, `account_closed`,
 *   `wrong_bank_details`), reversed ([TechnicalAlertKind.BILLING_DEBIT_REVERSED], « repasser la facture non payée dans
 *   Qonto » when it was marked paid there), unknown status ([TechnicalAlertKind.BILLING_DEBIT_WAITING]). Settled → the
 *   invoice is marked paid at Qonto at once.
 * - [markPaid]: marks a `PAID` invoice paid at Qonto on the Paris day of its payment (replayable, proven in F1);
 *   Qonto unreachable → retried at the next pass; refused → alerted (repeated at most once per cooldown).
 *
 * Nothing is presented again automatically (C83): Julian contacts the association and asks for a transfer.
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

    companion object {
        /** Reason groups that most likely mean the mandate was revoked at the debtor's bank (C8 of Klem, 08/12). */
        private val PROBABLE_REVOCATION = setOf("no_mandate", "account_closed", "wrong_bank_details")
    }

    /**
     * Re-reads the collection of [debit] with [accessToken] and applies it.
     *
     * @return what changed.
     */
    fun follow(debit: BillingDebit, accessToken: String): BillingDebitChange {
        val subscriptionId = debit.qontoSubscriptionId ?: return BillingDebitChange.NONE
        val page = gateway.listDirectDebitCollections(accessToken, subscriptionId, 1)
        if (page.collections.size > 1) log.warn("Debit {}: {} collections at Qonto, the latest is read", debit.id, page.collections.size)
        val collection = page.collections.maxByOrNull { it.collectionDate ?: java.time.LocalDate.MIN }
        if (collection == null) {
            store.markFollowed(debit.id, now())
            return BillingDebitChange.NONE
        }
        val (change, markedAtQonto) = store.applyCollection(debit.id, collection, now())
        if (change == BillingDebitChange.NONE) return change
        val invoice = invoiceRepository.findById(debit.invoiceId).orElseThrow()
        when (change) {
            BillingDebitChange.COLLECTED -> log.info("Debit {} collected (on_hold)", debit.id)
            BillingDebitChange.SETTLED -> {
                log.info("Debit {} settled: invoice {} paid", debit.id, invoice.id)
                markPaid(invoice, accessToken)
            }
            BillingDebitChange.FAILED -> alert(
                TechnicalAlertKind.BILLING_DEBIT_FAILED, invoice, "rejet",
                "prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)} ${collection.status} chez Qonto" + reasonOf(collection),
                "contacter l'association et lui demander un virement (référence : numéro de facture), puis marquer la facture payée dans Qonto" +
                    if (collection.statusReasonGroup in PROBABLE_REVOCATION) " ; révocation probable : annuler aussi le mandat dans Qonto (la collecte sera suspendue)" else "",
            )
            BillingDebitChange.REVERSED -> alert(
                TechnicalAlertKind.BILLING_DEBIT_REVERSED, invoice, "retour",
                "prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)} ${collection.status} chez Qonto" + reasonOf(collection),
                "contacter l'association et lui demander un virement" +
                    if (markedAtQonto) " ; repasser la facture « non payée » dans Qonto à la main" else "",
            )
            BillingDebitChange.UNKNOWN_STATUS -> alert(
                TechnicalAlertKind.BILLING_DEBIT_WAITING, invoice, "statut inconnu",
                "statut Qonto inconnu « ${collection.status} » pour le prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)}",
                "vérifier le prélèvement dans Qonto ; relu à chaque passage",
            )
            BillingDebitChange.NONE -> Unit
        }
        return change
    }

    /**
     * Marks `PAID` [invoice] paid at Qonto (C82) and records it.
     *
     * @return true when marked by this call.
     */
    fun markPaid(invoice: BillingInvoice, accessToken: String): Boolean {
        val paidAt = invoice.paidAt ?: return false
        try {
            gateway.markInvoiceAsPaid(accessToken, invoice.qontoInvoiceId!!, BillingPeriod.dayOf(paidAt))
        } catch (ex: QontoUnavailableException) {
            log.warn("Invoice {} not marked paid at Qonto yet: {}", invoice.id, ex.javaClass.simpleName)
            return false
        } catch (ex: QontoRequestRefusedException) {
            log.warn("Qonto refused to mark invoice {} paid: {}", invoice.id, ex.message)
            alert(
                TechnicalAlertKind.BILLING_DEBIT_WAITING, invoice, "marquage payé refusé",
                "prélèvement réglé, mais Qonto refuse de marquer la facture payée (HTTP ${ex.status}${ex.errorCode?.let { ", $it" } ?: ""})",
                "marquer la facture payée dans Qonto à la main ; nouvel essai à chaque passage",
            )
            return false
        }
        return store.markQontoPaid(invoice.id, now())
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
