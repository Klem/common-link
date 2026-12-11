package org.commonlink.service

import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoUnauthorizedException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The Qonto token and CommonLink's settlement account of one billing pass, read once per pass by the issue pass
 * ([MonthlyInvoiceIssueService], billing sprint F4) and the debit pass ([BillingDebitService], F5): one code and one
 * alert when Qonto is not usable (extracted from the F4 issue pass, plan F5.1).
 */
@Service
class BillingQontoContext(
    private val tokenManager: QontoTokenManager,
    private val gateway: QontoGateway,
    private val alerts: TechnicalAlertService,
    private val qontoProperties: QontoProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** The token and settlement account of one pass; [toString] prints neither the token nor the IBAN. */
    class Pass(val accessToken: String, val account: QontoBankAccount) {
        override fun toString(): String = "Pass(account=${account.id})"
    }

    /**
     * The pass's token and settlement account; null when unusable. Alerted ([notReady]) when Qonto is not connected, or
     * refuses or does not answer the renewal of the token, or refuses the token on the account read; a transient
     * failure of the account read alone is only logged (retried at the next pass).
     */
    fun open(): Pass? {
        val token = try {
            tokenManager.getValidAccessToken()
        } catch (ex: IllegalStateException) {
            notReady("aucune connexion Qonto utilisable (${ex.javaClass.simpleName})")
            return null
        } catch (ex: QontoUnauthorizedException) {
            notReady("Qonto refuse le renouvellement du jeton de CommonLink (${ex.javaClass.simpleName})")
            return null
        } catch (ex: QontoException) {
            notReady("Qonto n'a pas répondu au renouvellement du jeton de CommonLink (${ex.javaClass.simpleName}) ; nouvel essai au passage suivant")
            return null
        }
        val account = try {
            gateway.findSettlementAccount(token, qontoProperties.bankAccountId)
        } catch (ex: QontoUnauthorizedException) {
            notReady("Qonto refuse le jeton de CommonLink (${ex.javaClass.simpleName})")
            return null
        } catch (ex: QontoException) {
            log.warn("Billing pass skipped: Qonto did not give the settlement account ({})", ex.javaClass.simpleName)
            return null
        }
        if (account == null) {
            notReady("le compte de règlement (QONTO_BANK_ACCOUNT_ID) est introuvable, fermé, externe ou pas en euros")
            return null
        }
        return Pass(token, account)
    }

    /**
     * The Qonto connection or the settlement account is not usable: nothing is issued, sent nor debited. One subject for
     * every pass: repeated at most once per cooldown and per instance while it lasts, as a reminder.
     */
    fun notReady(event: String) {
        log.warn("Billing pass stopped: Qonto not ready")
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_QONTO_NOT_READY,
            "facturation de CommonLink",
            "$event ; aucune facture n'est émise, envoyée ni prélevée ; prochaine étape : « Connecter Qonto » dans l'espace curateur, ou corriger QONTO_BANK_ACCOUNT_ID",
        )
    }
}
