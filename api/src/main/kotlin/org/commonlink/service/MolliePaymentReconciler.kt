package org.commonlink.service

import org.commonlink.payment.PaymentProviderId
import org.commonlink.repository.DonationRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant

/**
 * Backstop for [MollieWebhookService]: periodically re-checks donations that are still pending
 * well after creation, in case the Mollie webhook that should have confirmed them was never
 * delivered (e.g. the configured `webhookUrl` was unreachable) or was delivered and its
 * processing failed.
 *
 * [GlobalExceptionHandler][org.commonlink.exception.GlobalExceptionHandler]-based alerting can
 * only report exceptions thrown while handling a request that reached the app — it has no way to
 * notice a callback that never arrived. This reconciler is the only mechanism that can, because it
 * doesn't wait for an inbound signal: it asks Mollie directly.
 *
 * Safe to run concurrently with a real webhook delivery: [MollieWebhookService.handleWebhook] and
 * [DonationService.recordPayment] are both idempotent on `providerRef`, so whichever path reaches
 * a donation first wins and the other is a no-op.
 *
 * Only `mollie:` donations are candidates, selected by prefix in SQL — never by the association's current payment
 * provider, so a Mollie payment of an association since moved to another provider is still settled here.
 *
 * Off unless `app.mollie.reconciler.enabled=true` (missing key = off), same convention as
 * [MollieTokenRefreshScheduler]: since the switch to HelloAsso no association collects through
 * Mollie. Turning it back on is required as soon as one does again, otherwise a Mollie donation
 * whose webhook is lost stays pending.
 */
@Service
@ConditionalOnProperty(
    prefix = "app.mollie.reconciler",
    name = ["enabled"],
    havingValue = "true",
    matchIfMissing = false,
)
class MolliePaymentReconciler(
    private val donationRepository: DonationRepository,
    private val mollieWebhookService: MollieWebhookService,
    private val technicalAlertService: TechnicalAlertService,
    @Value("\${app.mollie.reconciler.stale-after-minutes:15}") private val staleAfterMinutes: Long,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(
        initialDelayString = "\${app.mollie.reconciler.initial-delay-ms:120000}",
        fixedDelayString = "\${app.mollie.reconciler.delay-ms:300000}",
    )
    fun reconcile() {
        val threshold = Instant.now().minus(Duration.ofMinutes(staleAfterMinutes))
        val prefix = PaymentProviderId.MOLLIE.refPrefix
        val stale = donationRepository.findStalePendingByProviderRefPrefix(prefix, threshold, Instant.EPOCH)
        if (stale.isEmpty()) {
            logger.debug("Reconciler: no Mollie donation pending more than {} min", staleAfterMinutes)
            return
        }

        logger.info("Reconciler: {} donation(s) pending more than {} min", stale.size, staleAfterMinutes)
        stale.forEach { donation ->
            val paymentId = donation.providerRef.removePrefix(prefix)
            runCatching { mollieWebhookService.handleWebhook(paymentId) }
                .onFailure {
                    logger.warn("Reconciler could not process {}: {}", donation.providerRef, it.javaClass.simpleName)
                }

            val confirmed = donationRepository.findById(donation.id!!).map { it.confirmedAt != null }.orElse(false)
            if (confirmed) {
                logger.warn(
                    "Reconciler confirmed donation {} — the webhook for {} never confirmed it on its own",
                    donation.id,
                    donation.providerRef,
                )
                technicalAlertService.reportFailure(
                    kind = TechnicalAlertKind.MISSED_WEBHOOK,
                    httpMethod = null,
                    path = donation.providerRef,
                    ex = null,
                )
            }
        }
    }
}
