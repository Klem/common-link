package org.commonlink.service

import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.AssociationRegistryCheck
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.AssociationRegistryCheckRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import java.util.UUID

/** Outcome of [QontoBillingClientService.complete]. Carries no e-mail, address nor identifier. */
sealed class QontoBillingClientResult {
    /** The association is not a Qonto client yet (no signature request of its direct debit mandate): nothing sent. */
    data object NoClient : QontoBillingClientResult()

    /**
     * CommonLink lacks data Qonto needs to invoice: nothing sent.
     *
     * @param missing Names of the profile fields at fault (`addressLine1`, `postalCode`, `city`, `name`).
     */
    data class IncompleteProfile(val missing: List<String>) : QontoBillingClientResult()

    /**
     * The client is complete at Qonto.
     *
     * @param reachable `e_invoicing_reachable` of Qonto's last answer: F4 sends the invoice by the e-invoicing network
     *   when true, otherwise the PDF by e-mail (Julian, J15). Always false for an association without a SIREN, on
     *   its profile or in its KYB registry check (no e-invoicing address).
     * @param eInvoicingRefused Qonto refused the e-invoicing address (second `PATCH`); [reachable] is then false.
     */
    data class Completed(val reachable: Boolean, val eInvoicingRefused: Boolean = false) : QontoBillingClientResult()
}

/**
 * Completes an association's client at Qonto before each of its invoices (billing sprint F2, Q-C: called by
 * [MonthlyInvoiceIssueService] (F4) as the last condition before an invoice is created). Nothing is stored: the client is rebuilt from the profile of the day each time, and a
 * full `PATCH` is idempotent, so a retry or two concurrent calls are harmless (Qonto keeps the last, identical body).
 *
 * The SIREN used (billing sprint F2 bis, Klem's decisions of 09/12), 9 digits, in this order: the profile's
 * ([AssociationProfile.siren]); otherwise the one of the association's KYB registry check, chosen exactly as
 * [MollieOnboardingContextService] does: the check frozen at the curator's decision
 * ([AssociationProfile.decisionRegistryCheckId]), or the most recent check when there is none (or its row is gone);
 * otherwise none. Only that one check is read: a decision check without a valid SIREN does not fall through to a more
 * recent one. A registry SIREN is read at each call and never written to the profile. A value that is not 9 digits
 * counts as absent.
 *
 * Sent (sandbox R1 to R5, 2026-12-08; Julian's answers J15 and J16):
 * 1. first `PATCH`, always: `name`, `email` = contact e-mail (decision 11, omitted when blank), `locale` `fr`, `currency`
 *    `EUR`, `billing_address` (always: Qonto refuses an invoice without it, R2), `tax_identification_number` = the
 *    SIREN, otherwise the identifier, i.e. the RNA (Qonto refuses an invoice without one and does not check its format,
 *    R2; Klem's decision of 08/12). Without a SIREN, `e_invoicing_address` is erased (`null` erases, R3), so that no
 *    stale address survives. `vat_number` is never sent nor erased: CommonLink's invoices carry no client VAT number
 *    (J16);
 * 2. second `PATCH`, only for an association with a SIREN: `e_invoicing_address` = the same SIREN (format `siren`), from
 *    which Qonto computes `e_invoicing_reachable` (Annuaire and Peppol). Separate so that a refusal never blocks the
 *    address and the identifier: refused → [QontoBillingClientResult.Completed] with `eInvoicingRefused`, plus a
 *    technical alert. Qonto accepted an address absent from the Annuaire in the sandbox (R1, unreachable), so this is
 *    defensive.
 *
 * Not transactional: the profile, then the KYB registry check when the profile has no SIREN, are each read in the
 * repository's own short read transaction, and no transaction is open during the HTTP calls ([QontoTokenManager]
 * renews the token under its own lock). Logs carry the association id and Qonto's error code and pointer, never a
 * body, an e-mail, an address or a SIREN.
 */
@Service
class QontoBillingClientService(
    private val associationProfileRepository: AssociationProfileRepository,
    private val registryCheckRepository: AssociationRegistryCheckRepository,
    private val tokenManager: QontoTokenManager,
    private val gateway: QontoGateway,
    private val technicalAlerts: ObjectProvider<TechnicalAlertService>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Country of every association's billing address: associations are French (identified by RNA or SIREN). */
        const val COUNTRY_CODE = "FR"

        /** Qonto's limit for a billing address `street_address`, mirrored by the profile form. */
        const val MAX_STREET_LENGTH = 250

        /** Qonto's limit for a billing address `city`, mirrored by the profile form. */
        const val MAX_CITY_LENGTH = 50

        /** Qonto's limit for a client name. */
        const val MAX_NAME_LENGTH = 250

        private val SIREN = Regex(org.commonlink.dto.SIREN_REGEX)

        /**
         * The street part of [addressLine1]: the profile keeps either the street alone (« 42 RUE DE CLICHY ») or the full
         * address (« 42 RUE DE CLICHY 75009 PARIS », as the registry prefills it). A trailing « {postal code} {city} »
         * (case-insensitive, any spacing, an optional comma before it) is removed; anything else is kept as is.
         */
        fun streetAddress(addressLine1: String, postalCode: String, city: String): String {
            val line = addressLine1.trim().replace(Regex("\\s+"), " ")
            val suffix = Regex(
                "[,\\s]*" + Regex.escape(postalCode.trim()) + "\\s+" +
                    city.trim().split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) } + "\\s*$",
                RegexOption.IGNORE_CASE,
            )
            return suffix.replace(line, "").trim().trimEnd(',').trim()
        }
    }

    /**
     * Completes the Qonto client of association [associationId] (see the class description).
     *
     * @return [QontoBillingClientResult.NoClient], [QontoBillingClientResult.IncompleteProfile] (no call made) or
     *   [QontoBillingClientResult.Completed].
     * @throws NotFoundException if the association does not exist.
     * @throws QontoNotConfiguredException if CommonLink's Qonto connection is missing or broken.
     * @throws QontoRequestRefusedException if Qonto refuses the first `PATCH` (F4: no invoice for this association this
     *   time, alert, retried at the next pass).
     * @throws QontoUnavailableException if Qonto does not answer (retry is safe: the `PATCH` is idempotent).
     */
    fun complete(associationId: UUID): QontoBillingClientResult {
        val profile = associationProfileRepository.findById(associationId)
            .orElseThrow { NotFoundException("Association not found: $associationId") }
        val clientId = profile.qontoClientId ?: return QontoBillingClientResult.NoClient.also {
            log.info("Association {} is not a Qonto client yet: client not completed", associationId)
        }
        val plan = when (val built = expectedClient(profile, billingSiren(profile, associationId))) {
            is ExpectedClient.Incomplete -> {
                log.warn("Qonto client of association {} not completed: profile lacks {}", associationId, built.missing)
                return QontoBillingClientResult.IncompleteProfile(built.missing)
            }
            is ExpectedClient.Ready -> built
        }

        val accessToken = accessToken()
        val first = try {
            gateway.updateClient(accessToken, clientId, plan.client)
        } catch (ex: QontoRequestRefusedException) {
            log.warn(
                "Qonto refused the client of association {}: HTTP {} {} at {}",
                associationId, ex.status, ex.errorCode, ex.errorPointer,
            )
            throw ex
        } catch (ex: QontoUnavailableException) {
            log.warn("Qonto did not answer for the client of association {}: {}", associationId, ex.javaClass.simpleName)
            throw ex
        }
        val eInvoicing = plan.eInvoicing ?: return QontoBillingClientResult.Completed(first.eInvoicingReachable == true)
            .also { log.info("Qonto client of association {} completed", associationId) }

        return try {
            val second = gateway.updateClient(accessToken, clientId, eInvoicing)
            log.info("Qonto client of association {} completed with its e-invoicing address", associationId)
            QontoBillingClientResult.Completed(second.eInvoicingReachable == true)
        } catch (ex: QontoRequestRefusedException) {
            log.warn(
                "Qonto refused the e-invoicing address of association {}: HTTP {} {} at {}",
                associationId, ex.status, ex.errorCode, ex.errorPointer,
            )
            technicalAlerts.ifAvailable?.reportForSubject(
                TechnicalAlertKind.QONTO_E_INVOICING_ADDRESS_REFUSED,
                "association $associationId",
                "HTTP ${ex.status} ${ex.errorCode ?: ""}".trim(),
            )
            QontoBillingClientResult.Completed(reachable = false, eInvoicingRefused = true)
        }
    }

    /** The two possible shapes of the client CommonLink expects at Qonto for one profile. */
    private sealed class ExpectedClient {
        /** Fields the profile lacks; nothing is sent. */
        class Incomplete(val missing: List<String>) : ExpectedClient()

        /** The first `PATCH` and, for an association with a SIREN, the second. */
        class Ready(val client: QontoClientUpdate, val eInvoicing: QontoClientUpdate?) : ExpectedClient()
    }

    /**
     * The SIREN sent to Qonto for [profile]: its own when it is 9 digits, otherwise the one of its KYB registry check
     * ([kybRegistryCheck]) when that is 9 digits, otherwise null. Reads only; nothing is written to the profile.
     */
    private fun billingSiren(profile: AssociationProfile, associationId: UUID): String? {
        profile.siren?.trim()?.takeIf { SIREN.matches(it) }?.let { return it }
        val fromRegistry = kybRegistryCheck(profile, associationId)?.siren?.trim()?.takeIf { SIREN.matches(it) }
        if (fromRegistry != null) {
            log.info("Qonto client of association {}: SIREN taken from its KYB registry check", associationId)
        }
        return fromRegistry
    }

    /**
     * The registry check backing the KYB data: the one frozen at the curator's decision
     * ([AssociationProfile.decisionRegistryCheckId]), otherwise the most recent, or null when the association was never
     * checked. Same choice as `MollieOnboardingContextService.findKybRegistryCheck`, which stays untouched (Mollie is
     * frozen): a change to one must be mirrored in the other.
     */
    private fun kybRegistryCheck(profile: AssociationProfile, associationId: UUID): AssociationRegistryCheck? =
        profile.decisionRegistryCheckId?.let { registryCheckRepository.findById(it).orElse(null) }
            ?: registryCheckRepository.findTopByAssociationIdOrderByCheckedAtDesc(associationId)

    /**
     * Builds what [profile] must look like at Qonto, or the list of fields it lacks. Pure: no call, no write.
     *
     * @param siren The SIREN chosen by [billingSiren], or null: the identifier (RNA) is then the
     *   `tax_identification_number` and the e-invoicing address is erased.
     */
    private fun expectedClient(profile: AssociationProfile, siren: String?): ExpectedClient {
        val missing = mutableListOf<String>()
        val name = profile.name.trim()
        if (name.isEmpty() || name.length > MAX_NAME_LENGTH) missing += "name"
        val line = profile.addressLine1?.trim().orEmpty()
        val postalCode = profile.postalCode?.trim().orEmpty()
        val city = profile.city?.trim().orEmpty()
        if (postalCode.isEmpty()) missing += "postalCode"
        if (city.isEmpty() || city.length > MAX_CITY_LENGTH) missing += "city"
        val street = if (line.isEmpty()) "" else streetAddress(line, postalCode, city)
        if (street.isEmpty() || street.length > MAX_STREET_LENGTH) missing += "addressLine1"
        if (missing.isNotEmpty()) return ExpectedClient.Incomplete(missing)

        val client = QontoClientUpdate(
            name = name,
            email = profile.contactEmail?.trim()?.ifBlank { null },
            locale = QontoClient.CLIENT_LOCALE,
            currency = QONTO_CURRENCY,
            billingAddress = QontoAddress(street, city, postalCode, COUNTRY_CODE),
            // Deliberate exception to the payment-provider rule « no exact semantic match → omit the field »: Qonto
            // refuses an invoice without a TIN (sandbox, 2026-12-08) and accepts an RNA there. Klem's decision of
            // 2026-12-08, pending Qonto's confirmation (billing-sprint.md, J17).
            taxIdentificationNumber = siren ?: profile.identifier.trim(),
            clear = if (siren == null) setOf("e_invoicing_address") else emptySet(),
        )
        val eInvoicing = siren?.let { QontoClientUpdate(eInvoicingAddress = it) }
        return ExpectedClient.Ready(client, eInvoicing)
    }

    /** A valid access token, outside any transaction; no usable connection → [QontoNotConfiguredException]. */
    private fun accessToken(): String =
        try {
            tokenManager.getValidAccessToken()
        } catch (ex: IllegalStateException) {
            log.warn("Qonto connection unusable: {}", ex.javaClass.simpleName)
            throw QontoNotConfiguredException()
        }
}
