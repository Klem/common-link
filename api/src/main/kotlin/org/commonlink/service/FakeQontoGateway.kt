package org.commonlink.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.lowagie.text.Document
import com.lowagie.text.PageSize
import com.lowagie.text.Paragraph
import com.lowagie.text.pdf.PdfWriter
import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoApiErrors
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Qonto demo mode (`app.qonto.mock=true`, decision n°32 of the SEPA mandate sprint): answers like Qonto without any
 * network call, so the whole journey runs locally and in tests before the sandbox is usable. Never loaded under the
 * `prod` profile ([org.commonlink.config.QontoMockGuard] also refuses to start there with the flag on).
 *
 * - Authorization: [QontoConnectionService] hands out our own callback with a code starting with [MOCK_CODE_PREFIX];
 *   any other code is refused like an expired one.
 * - Tokens: random values, 1 hour, every configured scope granted. A refresh token is single use, as at Qonto.
 * - Organization: the expected one ([getOrganization]), so the organization check passes.
 * - Webhook subscriptions: kept in memory.
 * - Clients and SEPA direct debit mandates: kept in memory for the run, with bodies shaped like Qonto's documented
 *   ones. A created mandate is `pending_signature`; its `sign_url` is [devSignUrl], the demo endpoint that signs it
 *   ([sign]: `approved`, signature date, demo IBAN). Cancellation follows Qonto's rule (`mandate_not_cancelable`, HTTP
 *   422, once in a final state).
 * - Billing (billing sprint F1), in memory for the run: client updates, one receiving account ([getBankAccounts]),
 *   `unpaid` invoices numbered `DEMO-<year>-NNNN` whose PDF id appears after creation and whose PDF is generated on
 *   the spot, totals computed line by line (F4), sending by e-invoice accepted and replayable (F4, 403 when
 *   [eInvoicingActivated] is false), one-off direct debits on an approved mandate with one collection each, cancellation as documented, and
 *   [settleCollection] to play the bank's answer (tests only: F5 follows debits by re-reading, no webhook, no dev route). Its refusals
 *   include those the sandbox answered on 2026-12-08 (`customer_not_found`, `issue_date_in_future`, 422 `required` for
 *   a client without billing address or `tax_identification_number`, 400 `invalid`
 *   « mandate status not allowed » on a canceled mandate, 404 « Subscription not found », `subscription_not_cancelable`);
 *   the others are marked as assumed where thrown.
 */
@Component
@Profile("!prod")
@ConditionalOnProperty(prefix = "app.qonto", name = ["mock"], havingValue = "true")
class FakeQontoGateway(
    private val properties: QontoProperties,
    private val objectMapper: ObjectMapper,
) : QontoGateway {
    private val log = LoggerFactory.getLogger(javaClass)

    private val usedRefreshTokens = ConcurrentHashMap.newKeySet<String>()
    private val subscriptions = ConcurrentHashMap<String, QontoWebhookSubscription>()
    private val clients = ConcurrentHashMap<String, FakeClient>()
    private val mandates = ConcurrentHashMap<String, FakeMandate>()
    private val references = AtomicLong()
    private val invoices = ConcurrentHashMap<String, FakeInvoice>()
    private val invoiceNumbers = AtomicLong()
    private val directDebits = ConcurrentHashMap<String, FakeSubscription>()
    private val collections = ConcurrentHashMap<String, FakeCollection>()

    /**
     * A client of the demo run. [updateClient] merges every field sent into it, as Qonto's `PATCH` does, and erases the
     * fields cleared (sandbox R3).
     */
    private class FakeClient(
        @Volatile var name: String,
        @Volatile var email: String?,
        @Volatile var taxIdentificationNumber: String? = null,
        @Volatile var eInvoicingAddress: String? = null,
        @Volatile var billingAddress: QontoAddress? = null,
        @Volatile var vatNumber: String? = null,
        @Volatile var currency: String? = null,
        @Volatile var locale: String? = null,
    )

    /**
     * What a client of the demo run holds, for tests that check what CommonLink sent. Holds an e-mail and an address:
     * [toString] prints neither.
     */
    class ClientSnapshot(
        val name: String,
        val email: String?,
        val taxIdentificationNumber: String?,
        val eInvoicingAddress: String?,
        val billingAddress: QontoAddress?,
        val vatNumber: String?,
        val currency: String?,
        val locale: String?,
    ) {
        /** Currency and locale only: the other fields carry the association's identity and address. */
        override fun toString(): String = "ClientSnapshot(currency=$currency, locale=$locale)"
    }

    /**
     * A client invoice of the demo run; its PDF id is hidden from the creation answer only. [eInvoiceRequested] is set
     * by the first accepted [sendInvoiceByEInvoice].
     */
    private class FakeInvoice(
        val id: String,
        val number: String,
        val clientId: String,
        val draft: QontoInvoiceDraft,
        val netAmount: BigDecimal,
        val vatAmount: BigDecimal,
        val totalAmount: BigDecimal,
        val attachmentId: String,
        val createdAt: Instant,
        @Volatile var status: String = "unpaid",
        @Volatile var paidAt: String? = null,
        @Volatile var eInvoiceRequested: Boolean = false,
    )

    /** A one-off direct debit of the demo run. */
    private class FakeSubscription(val id: String, val draft: QontoDirectDebitDraft, val createdAt: Instant, @Volatile var status: String)

    /**
     * The single collection of a one-off direct debit of the demo run; [statusReason] is set by a cancellation only
     * (`user_requested`, as in the sandbox).
     */
    private class FakeCollection(
        val id: String,
        val subscriptionId: String,
        val uniqueMandateReference: String,
        @Volatile var status: String = "pending",
        @Volatile var statusReason: String? = null,
        @Volatile var statusReasonGroup: String? = null,
        @Volatile var statusReasonCode: String? = null,
    )

    /** Clock of the simulated signature dates; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /**
     * Whether CommonLink's demo organization has e-invoicing activated: true by default; a test sets it to false to play
     * Qonto's 403 on [sendInvoiceByEInvoice] (e-invoicing not activated, or SIREN absent from the Annuaire).
     */
    @Volatile
    var eInvoicingActivated: Boolean = true

    /** A mandate of the demo run. */
    private class FakeMandate(
        val id: String,
        val clientId: String,
        val reference: String,
        @Volatile var status: String,
        @Volatile var signatureDate: String? = null,
        @Volatile var iban: String? = null,
    )

    companion object {
        /** Prefix of the authorization codes the demo mode accepts. */
        const val MOCK_CODE_PREFIX = "mock-code-"

        private const val MOCK_REFRESH_PREFIX = "mock-refresh-"

        private const val ACCESS_TOKEN_SECONDS = 3600L

        /** IBAN of every signed demo mandate: the example of Qonto's mandate documentation. */
        const val DEMO_IBAN = "FR7630006000011234567890189"

        /** Organization id of the demo when `app.qonto.expected-organization-id` is blank (local). */
        const val DEMO_ORGANIZATION_ID = "00000000-0000-4000-8000-00000000c0de"

        /** Legal name of the demo organization. */
        const val DEMO_ORGANIZATION_LEGAL_NAME = "CommonLink (demo)"

        /** Qonto statuses from which a mandate can no longer be canceled. */
        private val FINAL_STATUSES = setOf("canceled", "expired", "declined")

        /** Id of the demo receiving account when `app.qonto.bank-account-id` is blank (local). */
        const val DEMO_BANK_ACCOUNT_ID = "00000000-0000-4000-8000-0000000ba000"

        /** IBAN of the demo receiving account: Qonto's bank code (16958), valid check digits, not a real account. */
        const val DEMO_SETTLEMENT_IBAN = "FR7616958000010000000000140"

        /** BIC of Qonto. */
        const val DEMO_SETTLEMENT_BIC = "QNTOFRP1XXX"

        /** `beneficiary_name` of the demo invoices' payment method. */
        private const val DEMO_BENEFICIARY = "CommonLink (demo)"

        /** Scheme and path of the demo attachment links: no network behind them. */
        const val DEMO_ATTACHMENT_URL = "demo://attachments/"

        /**
         * An e-invoicing address the demo treats as absent from the Annuaire: kept, with `e_invoicing_reachable: false`,
         * as Qonto answered for such a SIREN in the sandbox (2026-12-08, R1: accepted, never refused). Any other address
         * is reachable in the demo, so that F4 can try both the network and the e-mail path.
         */
        const val DEMO_UNLISTED_E_INVOICING_ADDRESS = "000000000"

        /** Page size of the demo lists, as [QontoClient.BILLING_PER_PAGE]. */
        private const val PAGE_SIZE = 100

        /** Statuses from which a subscription can be canceled, as documented. */
        private val CANCELABLE_SUBSCRIPTION_STATUSES = setOf("pending_mandate_signature", "scheduled", "in_progress")
    }

    init {
        log.warn("Qonto DEMO MODE: no call to Qonto, every answer is simulated")
    }

    /** Accepts a code issued by the demo authorization only. */
    override fun exchangeCode(code: String): QontoTokens {
        if (!code.startsWith(MOCK_CODE_PREFIX)) throw QontoUnauthorizedException("token authorization_code", 400, "invalid_grant")
        return issue()
    }

    /** Accepts a demo refresh token once, as Qonto does (a restart forgets which ones were used). */
    override fun refreshTokens(refreshToken: String): QontoTokens {
        if (!refreshToken.startsWith(MOCK_REFRESH_PREFIX) || !usedRefreshTokens.add(refreshToken)) throw QontoUnauthorizedException("token refresh_token", 400, "invalid_grant")
        return issue()
    }

    /**
     * The demo organization: its id is `app.qonto.expected-organization-id`, so the demo connection always passes the
     * organization check, or [DEMO_ORGANIZATION_ID] when that property is blank.
     */
    override fun getOrganization(accessToken: String): QontoOrganization =
        QontoOrganization(properties.expectedOrganizationId.trim().ifEmpty { DEMO_ORGANIZATION_ID }, DEMO_ORGANIZATION_LEGAL_NAME)

    /** The subscriptions created in this run. */
    override fun listWebhookSubscriptions(accessToken: String): List<QontoWebhookSubscription> = subscriptions.values.toList()

    /** Records the subscription and returns a random id. */
    override fun createWebhookSubscription(
        accessToken: String,
        callbackUrl: String,
        types: List<String>,
        secret: String,
    ): String {
        val id = UUID.randomUUID().toString()
        subscriptions[id] = QontoWebhookSubscription(id, callbackUrl, types)
        return id
    }

    /** Forgets the subscription. */
    override fun deleteWebhookSubscription(accessToken: String, subscriptionId: String) {
        subscriptions.remove(subscriptionId)
    }

    /**
     * Records the client (name, e-mail, SIREN, locale) and returns `{"client": {…}}` with a random id, HTTP 200 as in the
     * sandbox (2026-12-08).
     */
    override fun createClient(accessToken: String, client: QontoClientDraft): QontoCreatedClient {
        val id = UUID.randomUUID().toString()
        clients[id] = FakeClient(
            client.name, client.email,
            taxIdentificationNumber = client.taxIdentificationNumber,
            locale = QontoClient.CLIENT_LOCALE,
        )
        val body = json(mapOf("client" to mapOf("id" to id, "kind" to "company", "name" to client.name)))
        return QontoCreatedClient(QontoRawResponse(200, body), id)
    }

    /** The client's mandates of this run, on a single page. */
    override fun listMandates(accessToken: String, clientId: String, page: Int): QontoMandatePage {
        val items = mandates.values.filter { it.clientId == clientId && page == 1 }
        val body = json(
            mapOf(
                "direct_debit_mandates" to items.map { jsonOf(it) },
                "meta" to mapOf(
                    "current_page" to page, "next_page" to null, "prev_page" to null,
                    "total_pages" to 1, "total_count" to items.size, "per_page" to 100,
                ),
            ),
        )
        return QontoMandatePage(QontoRawResponse(200, body), items.map { mandateOf(it) }, null)
    }

    /** The mandate as it stands in this run; unknown → HTTP 404 `not_found`, as at Qonto. */
    override fun getMandate(accessToken: String, mandateId: String): QontoMandateResult {
        val mandate = find("GET /v2/sepa/direct_debit_mandates/{id}", mandateId)
        return QontoMandateResult(QontoRawResponse(200, json(mapOf("direct_debit_mandate" to jsonOf(mandate)))), mandateOf(mandate))
    }

    /**
     * A new `pending_signature` mandate whose `sign_url` is the demo signing endpoint (HTTP 201, as at Qonto); a client
     * unknown to this run → HTTP 422 `not_found`, as the sandbox answers for a deleted client (2026-12-17).
     */
    override fun createMandate(accessToken: String, clientId: String): QontoMandateResult {
        if (!clients.containsKey(clientId)) throw refusal("POST /v2/sepa/direct_debit_mandates", 422, QontoApiErrors.NOT_FOUND, null)
        val id = UUID.randomUUID().toString()
        val mandate = FakeMandate(id, clientId, "CLDEMO%08d".format(references.incrementAndGet()), "pending_signature")
        mandates[id] = mandate
        return QontoMandateResult(QontoRawResponse(201, json(mapOf("direct_debit_mandate" to jsonOf(mandate)))), mandateOf(mandate))
    }

    /** Cancels a pending or signed mandate; a final one → HTTP 422 `mandate_not_cancelable`, as at Qonto. */
    override fun cancelMandate(accessToken: String, mandateId: String): QontoRawResponse {
        val operation = "POST /v2/sepa/direct_debit_mandates/{id}/cancel"
        val mandate = find(operation, mandateId)
        if (mandate.status in FINAL_STATUSES) {
            val body = json(mapOf("errors" to listOf(mapOf("code" to "mandate_not_cancelable", "detail" to "Mandate cannot be canceled"))))
            throw QontoRequestRefusedException(operation, 422, "mandate_not_cancelable", body)
        }
        mandate.status = "canceled"
        return QontoRawResponse(200, "{}")
    }

    /**
     * Demo signature of [mandateId] (what the association would do on Qonto's page): `approved`, signature date now,
     * [DEMO_IBAN]. Returns false when the mandate is unknown or not awaiting its signature.
     */
    fun sign(mandateId: String): Boolean {
        val mandate = mandates[mandateId] ?: return false
        if (mandate.status != "pending_signature") return false
        mandate.signatureDate = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
        mandate.iban = DEMO_IBAN
        mandate.status = "approved"
        log.info("Qonto DEMO MODE: mandate {} signed", mandateId)
        return true
    }

    /**
     * Where a demo mandate is signed: the dev endpoint of this API, on the host of [QontoProperties.redirectUri] (set
     * in demo mode, since "Connecter Qonto" already needs it).
     */
    fun devSignUrl(mandateId: String): String =
        "${properties.redirectUri.substringBefore("/api/public/")}/api/public/dev/qonto/mandates/$mandateId/sign"

    // ── Billing (billing sprint F1) ─────────────────────────────────────────────────────────────────────────────

    /**
     * The client of this run; unknown → HTTP 404 `client_not_found` (sandbox, 2026-12-17). `e_invoicing_reachable`
     * follows [updateClient]'s rule.
     */
    override fun getClient(accessToken: String, clientId: String): QontoClientInfo =
        clientInfoOf(clientId, clientOf("GET /v2/clients/{id}", clientId))

    /**
     * Merges every field sent into the client of this run and erases the fields of [QontoClientUpdate.clear], as Qonto
     * does (sandbox R3, 2026-12-08); unknown client → HTTP 404 `client_not_found` (assumed, as [getClient]). No
     * field is checked: Qonto checks neither the VAT number's key (R4) nor the e-invoicing address against the Annuaire
     * (R1: kept, answered unreachable). Demo rule, so that F4 can try both paths: `e_invoicing_reachable` is true once an
     * `e_invoicing_address` is set, except [DEMO_UNLISTED_E_INVOICING_ADDRESS] (kept, unreachable); false without one
     * (never set, or cleared). [QontoBillingClientService] sets it only for an association with a SIREN, so in the demo
     * an association known by its RNA alone is reached by e-mail, one with a SIREN by the network.
     */
    override fun updateClient(accessToken: String, clientId: String, update: QontoClientUpdate): QontoClientInfo {
        val client = clientOf("PATCH /v2/clients/{id}", clientId)
        update.name?.let { client.name = it }
        update.email?.let { client.email = it }
        update.locale?.let { client.locale = it }
        update.currency?.let { client.currency = it }
        update.billingAddress?.let { client.billingAddress = it }
        update.taxIdentificationNumber?.let { client.taxIdentificationNumber = it }
        update.vatNumber?.let { client.vatNumber = it }
        update.eInvoicingAddress?.let { client.eInvoicingAddress = it }
        if ("e_invoicing_address" in update.clear) client.eInvoicingAddress = null
        return clientInfoOf(clientId, client)
    }

    /** What the client [clientId] of this run holds; null when unknown. For tests only. */
    fun clientSnapshot(clientId: String): ClientSnapshot? = clients[clientId]?.let {
        ClientSnapshot(
            name = it.name,
            email = it.email,
            taxIdentificationNumber = it.taxIdentificationNumber,
            eInvoicingAddress = it.eInvoicingAddress,
            billingAddress = it.billingAddress,
            vatNumber = it.vatNumber,
            currency = it.currency,
            locale = it.locale,
        )
    }

    /**
     * One demo account: `main`, `active`, EUR, Qonto's BIC, [DEMO_SETTLEMENT_IBAN]; its id is
     * `app.qonto.bank-account-id`, or [DEMO_BANK_ACCOUNT_ID] when that property is blank.
     */
    override fun getBankAccounts(accessToken: String): List<QontoBankAccount> = listOf(demoAccount())

    /**
     * A new `unpaid` invoice numbered `DEMO-<issue year>-NNNN`; totals computed line by line as Qonto does ("somme des
     * arrondis", help article read on 2026-12-09): on each item, `quantity × unit_price` then its VAT, each rounded
     * half-up to the cent, then added up (two items of 0,08 → VAT 0,04, total 0,20). As in the sandbox: unknown client →
     * HTTP 404 `customer_not_found`;
     * a client without `billing_address`, then without `tax_identification_number` → HTTP 422 `required` with the
     * sandbox's `source.pointer` (R2, 2026-12-08); an issue date after today ([clock]) → HTTP 422 `issue_date_in_future`; a second invoice for the same client and
     * period is accepted. A payment IBAN that is not the demo account's → HTTP 422 `invalid` (assumed: Qonto requires an
     * IBAN of the organization's own accounts, not tried in the sandbox). Its `attachment_id` is absent from this answer
     * and present from the next read, as Qonto generates the PDF asynchronously; the BIC read back is the demo account's.
     */
    override fun createInvoice(accessToken: String, draft: QontoInvoiceDraft): QontoInvoice {
        val operation = "POST /v2/client_invoices"
        val client = clients[draft.clientId] ?: throw refusal(operation, 404, QontoApiErrors.CUSTOMER_NOT_FOUND, null)
        if (client.billingAddress == null) {
            throw refusal(
                operation, 422, QontoApiErrors.REQUIRED, "`billing_address` must have a value",
                "/data/attributes/customer/billing_address",
            )
        }
        if (client.taxIdentificationNumber == null) {
            throw refusal(
                operation, 422, QontoApiErrors.REQUIRED, "`tin_number` must have a value",
                "/data/attributes/customer/tin_number",
            )
        }
        if (draft.issueDate.isAfter(LocalDate.now(clock))) {
            throw refusal(operation, 422, QontoApiErrors.ISSUE_DATE_IN_FUTURE, "Issue date cannot be later than today")
        }
        if (draft.iban != demoAccount().iban) {
            throw refusal(operation, 422, QontoApiErrors.INVALID, "IBAN is not a Qonto account of the organization", "/payment_methods/iban")
        }
        val nets = draft.items.map { it.quantity.multiply(it.unitPrice).setScale(2, RoundingMode.HALF_UP) }
        val net = nets.fold(BigDecimal("0.00"), BigDecimal::add)
        val vat = draft.items.zip(nets) { item, lineNet -> lineNet.multiply(item.vatRate).setScale(2, RoundingMode.HALF_UP) }
            .fold(BigDecimal("0.00"), BigDecimal::add)
        val invoice = FakeInvoice(
            id = UUID.randomUUID().toString(),
            number = "DEMO-%d-%04d".format(draft.issueDate.year, invoiceNumbers.incrementAndGet()),
            clientId = draft.clientId,
            draft = draft,
            netAmount = net,
            vatAmount = vat,
            totalAmount = net.add(vat),
            attachmentId = UUID.randomUUID().toString(),
            createdAt = clock.instant(),
        )
        invoices[invoice.id] = invoice
        log.info("Qonto DEMO MODE: invoice {} created", invoice.number)
        return invoiceOf(invoice, withAttachment = false)
    }

    /** The invoice of this run, its `attachment_id` present; unknown → HTTP 404 `not_found` (assumed, not tried in the sandbox). */
    override fun getInvoice(accessToken: String, invoiceId: String): QontoInvoice =
        invoiceOf(invoiceOf("GET /v2/client_invoices/{id}", invoiceId), withAttachment = true)

    /**
     * Accepts invoice [invoiceId] for the e-invoicing network and marks it ([eInvoiceRequested]); a second call is
     * accepted without any other effect, as Qonto documents. Unknown invoice → HTTP 404 `not_found` (assumed, not tried
     * in the sandbox); [eInvoicingActivated] false → HTTP 403 `insufficient_permissions` without detail, the sandbox's
     * answer of 2026-12-09 (the sandbox does not offer e-invoicing; Qonto documents one 403 body for every cause).
     */
    override fun sendInvoiceByEInvoice(accessToken: String, invoiceId: String) {
        val operation = "POST /v2/client_invoices/{id}/send_by_einvoice"
        val invoice = invoiceOf(operation, invoiceId)
        if (!eInvoicingActivated) throw refusal(operation, 403, QontoApiErrors.INSUFFICIENT_PERMISSIONS, null)
        if (!invoice.eInvoiceRequested) log.info("Qonto DEMO MODE: invoice {} sent by e-invoice", invoice.number)
        invoice.eInvoiceRequested = true
    }

    /** Whether invoice [invoiceId] of this run was accepted by [sendInvoiceByEInvoice]; false when unknown. For tests. */
    fun eInvoiceRequested(invoiceId: String): Boolean = invoices[invoiceId]?.eInvoiceRequested == true

    /** The number of invoices created in this run for client [clientId]. For tests (one Qonto invoice per invoice of ours). */
    fun invoiceCount(clientId: String): Int = invoices.values.count { it.clientId == clientId }

    /** The invoices of this run created since [createdFrom], newest first, 100 per page. */
    override fun listInvoices(accessToken: String, createdFrom: Instant, page: Int): QontoInvoicePage {
        val all = invoices.values.filter { !it.createdAt.isBefore(createdFrom) }.sortedByDescending { it.createdAt }
        val (items, next) = pageOf(all, page)
        return QontoInvoicePage(items.map { invoiceOf(it, withAttachment = true) }, next)
    }

    /**
     * `unpaid` → `paid` on [paidAt]; an invoice already paid gets its `paid_at` updated (replayable, as documented).
     * A `paid_at` in the future, or a `draft` / `canceled` invoice → HTTP 422 `invalid` (assumed, not tried in the
     * sandbox).
     */
    override fun markInvoiceAsPaid(accessToken: String, invoiceId: String, paidAt: LocalDate): QontoInvoice {
        val operation = "POST /v2/client_invoices/{id}/mark_as_paid"
        val invoice = invoiceOf(operation, invoiceId)
        if (invoice.status !in setOf("unpaid", "paid") || paidAt.isAfter(LocalDate.now(clock))) {
            throw refusal(operation, 422, QontoApiErrors.INVALID, "Invoice cannot be marked as paid")
        }
        invoice.status = "paid"
        invoice.paidAt = paidAt.atStartOfDay(ZoneOffset.UTC).toInstant().toString()
        return invoiceOf(invoice, withAttachment = true)
    }

    /** `paid` → `unpaid`, `paid_at` cleared; any other status → HTTP 422 `invalid` (assumed, not tried in the sandbox). */
    override fun unmarkInvoiceAsPaid(accessToken: String, invoiceId: String): QontoInvoice {
        val operation = "POST /v2/client_invoices/{id}/unmark_as_paid"
        val invoice = invoiceOf(operation, invoiceId)
        if (invoice.status != "paid") throw refusal(operation, 422, QontoApiErrors.INVALID, "Invoice is not paid")
        invoice.status = "unpaid"
        invoice.paidAt = null
        return invoiceOf(invoice, withAttachment = true)
    }

    /**
     * The PDF of an invoice of this run: `application/pdf`, link `demo://attachments/{id}`; unknown → HTTP 404
     * `not_found` (assumed, not tried in the sandbox).
     */
    override fun getAttachment(accessToken: String, attachmentId: String): QontoAttachment {
        val invoice = invoiceByAttachment(attachmentId)
            ?: throw refusal("GET /v2/attachments/{id}", 404, "not_found", "Object not found")
        return QontoAttachment(attachmentId, "${invoice.number}.pdf", MediaType.APPLICATION_PDF_VALUE, "$DEMO_ATTACHMENT_URL$attachmentId")
    }

    /**
     * A small PDF generated on the spot (OpenPDF), no network: the invoice number, the nature « prestations de
     * services », each line (title, description, amount excl. VAT), the totals and the due date. A link this run did not
     * hand out → [QontoUnavailableException], as the real client does for an unusable link.
     */
    override fun downloadAttachment(attachment: QontoAttachment): ByteArray {
        val invoice = attachment.url?.takeIf { it.startsWith(DEMO_ATTACHMENT_URL) }
            ?.let { invoiceByAttachment(it.removePrefix(DEMO_ATTACHMENT_URL)) }
            ?: throw QontoUnavailableException("GET attachment download")
        val output = ByteArrayOutputStream()
        val document = Document(PageSize.A4)
        PdfWriter.getInstance(document, output)
        document.open()
        document.add(Paragraph("Facture ${invoice.number} (démonstration, sans valeur)"))
        document.add(Paragraph("Nature : prestations de services"))
        invoice.draft.items.forEach { item ->
            document.add(Paragraph("${item.title} : ${item.description} : ${item.quantity.multiply(item.unitPrice).setScale(2, RoundingMode.HALF_UP)} EUR HT"))
        }
        document.add(Paragraph("Total HT : ${invoice.netAmount} EUR ; TVA : ${invoice.vatAmount} EUR ; total TTC : ${invoice.totalAmount} EUR"))
        document.add(Paragraph("Échéance : ${invoice.draft.dueDate}"))
        document.close()
        return output.toByteArray()
    }

    /**
     * A one-off subscription, `scheduled`, with one `pending` collection on its date. A canceled (or any final) mandate
     * → HTTP 400 `invalid` « mandate status not allowed », no pointer, as in the sandbox. The same answer for a mandate
     * pending signature is assumed (Qonto's documented example answers a `pending_mandate_signature` subscription
     * instead), and for a mandate unknown or of another client (assumed, not tried). A receiving account that is not the
     * demo one → HTTP 400 `invalid` with its pointer (assumed, shaped like the sandbox's refusal of a too long
     * reference).
     */
    override fun createDirectDebitSubscription(accessToken: String, draft: QontoDirectDebitDraft): QontoDirectDebitSubscription {
        val operation = "POST /v2/sepa/direct_debit_subscriptions"
        val mandate = mandates[draft.mandateId]
        if (mandate == null || mandate.status != "approved" || mandate.clientId != draft.clientId) {
            throw refusal(operation, 400, QontoApiErrors.INVALID, "mandate status not allowed")
        }
        if (draft.bankAccountId != demoBankAccountId()) {
            throw refusal(operation, 400, QontoApiErrors.INVALID, "Bank account not found", "/direct_debit_subscription/bank_account_id")
        }
        val subscription = FakeSubscription(UUID.randomUUID().toString(), draft, clock.instant(), "scheduled")
        directDebits[subscription.id] = subscription
        val collection = FakeCollection(UUID.randomUUID().toString(), subscription.id, mandate.reference)
        collections[collection.id] = collection
        log.info("Qonto DEMO MODE: direct debit {} scheduled", subscription.id)
        return subscriptionOf(subscription)
    }

    /** The subscription of this run; unknown → HTTP 404 `not_found` « Subscription not found », as in the sandbox. */
    override fun getDirectDebitSubscription(accessToken: String, subscriptionId: String): QontoDirectDebitSubscription =
        subscriptionOf(subscriptionOf("GET /v2/sepa/direct_debit_subscriptions/{id}", subscriptionId))

    /**
     * The subscriptions of this run in [statuses], newest first, 100 per page; a filter Qonto cannot apply is refused
     * before anything, as [QontoClient] does ([QontoDirectDebitSubscription.requireListable]).
     */
    override fun listDirectDebitSubscriptions(
        accessToken: String,
        statuses: List<String>,
        page: Int,
    ): QontoDirectDebitSubscriptionPage {
        QontoDirectDebitSubscription.requireListable(statuses)
        val all = directDebits.values.filter { it.status in statuses }.sortedByDescending { it.createdAt }
        val (items, next) = pageOf(all, page)
        return QontoDirectDebitSubscriptionPage(items.map { subscriptionOf(it) }, next)
    }

    /**
     * `pending_mandate_signature`, `scheduled` or `in_progress` → `canceled`, its `pending` collection canceled too
     * (`status_reason` `user_requested`, group `undisclosed`, as in the sandbox); otherwise HTTP 422
     * `subscription_not_cancelable` « subscription status does not allow cancellation », as in the sandbox.
     */
    override fun cancelDirectDebitSubscription(accessToken: String, subscriptionId: String): QontoDirectDebitSubscription {
        val operation = "POST /v2/sepa/direct_debit_subscriptions/{id}/cancel"
        val subscription = subscriptionOf(operation, subscriptionId)
        if (subscription.status !in CANCELABLE_SUBSCRIPTION_STATUSES) {
            throw refusal(operation, 422, QontoApiErrors.SUBSCRIPTION_NOT_CANCELABLE, "subscription status does not allow cancellation")
        }
        subscription.status = "canceled"
        collections.values.filter { it.subscriptionId == subscriptionId && it.status == "pending" }.forEach {
            it.status = "canceled"
            it.statusReason = "user_requested"
            it.statusReasonGroup = "undisclosed"
        }
        return subscriptionOf(subscription)
    }

    /** The collection of this run; unknown → HTTP 404 `not_found` (assumed, not tried in the sandbox). */
    override fun getDirectDebitCollection(accessToken: String, collectionId: String): QontoDirectDebitCollection {
        val collection = collections[collectionId]
            ?: throw refusal("GET /v2/sepa/direct_debit_collections/{id}", 404, "not_found", "Object not found")
        return collectionOf(collection)
    }

    /** The collections of subscription [subscriptionId] in this run (one per one-off subscription). */
    override fun listDirectDebitCollections(accessToken: String, subscriptionId: String, page: Int): QontoDirectDebitCollectionPage {
        val (items, next) = pageOf(collections.values.filter { it.subscriptionId == subscriptionId }, page)
        return QontoDirectDebitCollectionPage(items.map { collectionOf(it) }, next)
    }

    /**
     * Demo outcome of collection [collectionId] (what the debtor's bank would do), for tests (no dev route: F5 follows
     * the debits by re-reading them, without webhook): sets its [status] (`on_hold`, `completed`, `declined`,
     * `rejected`, `returned`, `refunded`…), [statusReasonGroup] and the ISO 20022 [statusReasonCode]. Its one-off subscription follows: `pending` → `scheduled`, `on_hold` → `in_progress`,
     * `canceled` → `canceled`, any other → `completed` (the schedule has run). Assumed, to align on the sandbox (Q1).
     *
     * @return false when the collection is unknown.
     */
    fun settleCollection(
        collectionId: String,
        status: String,
        statusReasonGroup: String? = null,
        statusReasonCode: String? = null,
    ): Boolean {
        val collection = collections[collectionId] ?: return false
        collection.status = status
        collection.statusReasonGroup = statusReasonGroup
        collection.statusReasonCode = statusReasonCode
        directDebits[collection.subscriptionId]?.status = when (status) {
            "pending" -> "scheduled"
            "on_hold" -> "in_progress"
            "canceled" -> "canceled"
            else -> "completed"
        }
        log.info("Qonto DEMO MODE: collection {} is now {}", collectionId, status)
        return true
    }

    /** Id of the demo receiving account. */
    private fun demoBankAccountId(): String = properties.bankAccountId.trim().ifEmpty { DEMO_BANK_ACCOUNT_ID }

    /** The single demo account: `main`, `active`, EUR, [DEMO_SETTLEMENT_IBAN], Qonto's BIC. */
    private fun demoAccount() =
        QontoBankAccount(demoBankAccountId(), DEMO_SETTLEMENT_IBAN, DEMO_SETTLEMENT_BIC, QONTO_CURRENCY, "active", main = true, external = false)

    /** The client of this run, or HTTP 404 `client_not_found`. */
    private fun clientOf(operation: String, clientId: String): FakeClient =
        clients[clientId] ?: throw refusal(operation, 404, QontoApiErrors.CLIENT_NOT_FOUND, null)

    /** [client] as the gateway returns it, `e_invoicing_reachable` following [updateClient]'s demo rule. */
    private fun clientInfoOf(id: String, client: FakeClient) = QontoClientInfo(
        id,
        client.eInvoicingAddress.let { it != null && it != DEMO_UNLISTED_E_INVOICING_ADDRESS },
    )

    /** The invoice of this run, or HTTP 404 `not_found`. */
    private fun invoiceOf(operation: String, invoiceId: String): FakeInvoice =
        invoices[invoiceId] ?: throw refusal(operation, 404, "not_found", "Object not found")

    /** The invoice whose PDF is [attachmentId]; null when unknown. */
    private fun invoiceByAttachment(attachmentId: String): FakeInvoice? = invoices.values.firstOrNull { it.attachmentId == attachmentId }

    /** [i] as the gateway returns it; `attachmentId` only when [withAttachment] (not in the creation answer). */
    private fun invoiceOf(i: FakeInvoice, withAttachment: Boolean) = QontoInvoice(
        id = i.id,
        number = i.number,
        status = i.status,
        totalAmount = i.totalAmount,
        vatAmount = i.vatAmount,
        issueDate = i.draft.issueDate,
        dueDate = i.draft.dueDate,
        paidAt = i.paidAt,
        attachmentId = if (withAttachment) i.attachmentId else null,
        clientId = i.clientId,
        paymentIban = i.draft.iban,
        paymentBic = demoAccount().bic,
        performanceStart = i.draft.performanceStart,
        performanceEnd = i.draft.performanceEnd,
    )

    /** The subscription of this run, or HTTP 404 `not_found` « Subscription not found », the sandbox's answer. */
    private fun subscriptionOf(operation: String, subscriptionId: String): FakeSubscription =
        directDebits[subscriptionId] ?: throw refusal(operation, 404, QontoApiErrors.NOT_FOUND, "Subscription not found")

    /** [s] as the gateway returns it; no next collection date once completed or canceled, as documented. */
    private fun subscriptionOf(s: FakeSubscription) = QontoDirectDebitSubscription(
        id = s.id,
        mandateId = s.draft.mandateId,
        bankAccountId = s.draft.bankAccountId,
        initialCollectionDate = s.draft.collectionDate,
        amount = s.draft.amount,
        reference = s.draft.reference,
        status = s.status,
        nextCollectionDate = if (s.status in CANCELABLE_SUBSCRIPTION_STATUSES) s.draft.collectionDate else null,
        createdAt = s.createdAt.toString(),
    )

    /** [c] as the gateway returns it, amount, date and reference taken from its subscription. */
    private fun collectionOf(c: FakeCollection): QontoDirectDebitCollection {
        val draft = directDebits.getValue(c.subscriptionId).draft
        return QontoDirectDebitCollection(
            id = c.id,
            subscriptionId = c.subscriptionId,
            amount = draft.amount,
            collectionDate = draft.collectionDate,
            reference = draft.reference,
            status = c.status,
            statusReason = c.statusReason,
            statusReasonCode = c.statusReasonCode,
            statusReasonGroup = c.statusReasonGroup,
            uniqueMandateReference = c.uniqueMandateReference,
        )
    }

    /** Page [page] (from 1) of [all], [PAGE_SIZE] per page, and the next page number, null on the last one. */
    private fun <T> pageOf(all: List<T>, page: Int): Pair<List<T>, Int?> {
        val items = all.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE)
        val next = if (page * PAGE_SIZE < all.size) page + 1 else null
        return items to next
    }

    /**
     * A Qonto refusal with its error body: `errors[0].code`, then `detail` and `source.pointer` when given (the sandbox's
     * `customer_not_found` has no `detail`).
     */
    private fun refusal(operation: String, status: Int, code: String, detail: String?, pointer: String? = null): QontoRequestRefusedException {
        val error = linkedMapOf<String, Any>("code" to code)
        detail?.let { error["detail"] = it }
        pointer?.let { error["source"] = mapOf("pointer" to it) }
        return QontoRequestRefusedException(operation, status, code, json(mapOf("errors" to listOf(error))), pointer)
    }

    /** The mandate of this run, or HTTP 404 `not_found` as at Qonto. */
    private fun find(operation: String, mandateId: String): FakeMandate =
        mandates[mandateId] ?: throw QontoRequestRefusedException(
            operation, 404, "not_found",
            json(mapOf("errors" to listOf(mapOf("code" to "not_found", "detail" to "Object not found")))),
        )

    /** The documented fields of a mandate; `sign_url` only while awaiting the signature, as at Qonto. */
    private fun jsonOf(m: FakeMandate): Map<String, Any?> = linkedMapOf(
        "id" to m.id,
        "unique_mandate_reference" to m.reference,
        "client_id" to m.clientId,
        "status" to m.status,
        "is_cancelable" to (m.status !in FINAL_STATUSES),
        "mandate_signature_date" to m.signatureDate,
        "sign_url" to if (m.status == "pending_signature") devSignUrl(m.id) else null,
        "iban" to m.iban,
    )

    /** [m] as the gateway returns it; `signUrl` only while awaiting the signature, as at Qonto. */
    private fun mandateOf(m: FakeMandate) = QontoMandate(
        id = m.id,
        clientId = m.clientId,
        uniqueMandateReference = m.reference,
        status = m.status,
        signatureDate = m.signatureDate,
        signUrl = if (m.status == "pending_signature") devSignUrl(m.id) else null,
        iban = m.iban,
    )

    /** [value] serialised as the raw body a Qonto answer would carry. */
    private fun json(value: Any): String = objectMapper.writeValueAsString(value)

    /** A fresh fake pair: random access token, `mock-refresh-` refresh token, every configured scope granted. */
    private fun issue(): QontoTokens {
        val refresh = "$MOCK_REFRESH_PREFIX${UUID.randomUUID()}"
        return QontoTokens("mock-access-${UUID.randomUUID()}", refresh, ACCESS_TOKEN_SECONDS, properties.scopes)
    }
}
