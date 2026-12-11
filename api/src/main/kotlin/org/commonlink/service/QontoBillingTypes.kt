package org.commonlink.service

import java.math.BigDecimal
import java.time.LocalDate

// Billing calls of the Qonto gateway (billing sprint F1): clients, bank accounts, client invoices, attachments, SEPA
// direct debit subscriptions and collections. Field names follow Qonto's documentation, read on 2026-12-07 (links in
// .tasks/todo.md « F1.0 »). These are API views, never JPA entities. Amounts are BigDecimal at scale 2, read from
// Qonto's decimal strings, never Double. Statuses stay strings: business enums come with F5, and an unknown status
// never fails a read. Raw answers are not kept for billing calls (decision 21 of the billing sprint).

/** Currency of every invoice and direct debit (Qonto accepts only EUR for direct debits). */
const val QONTO_CURRENCY = "EUR"

/**
 * A billing address of a Qonto client (`billing_address`; the root fields `address`, `city`, `zip_code`, `country_code`
 * are deprecated at Qonto).
 *
 * @param streetAddress Street and number, at most 250 characters.
 * @param city At most 50 characters.
 * @param zipCode At most 20 characters.
 * @param countryCode ISO 3166 alpha-2 code (`FR`).
 */
data class QontoAddress(val streetAddress: String, val city: String, val zipCode: String, val countryCode: String) {
    init {
        require(streetAddress.isNotBlank() && streetAddress.length <= 250) { "street_address must be 1 to 250 characters" }
        require(city.isNotBlank() && city.length <= 50) { "city must be 1 to 50 characters" }
        require(zipCode.isNotBlank() && zipCode.length <= 20) { "zip_code must be 1 to 20 characters" }
        require(countryCode.length == 2) { "country_code must be an ISO 3166 alpha-2 code" }
    }

    /** Only the country: an address is not diagnostic data. */
    override fun toString(): String = "QontoAddress(countryCode=$countryCode)"
}

/**
 * The fields of a Qonto client CommonLink changes (`PATCH /v2/clients/{id}`). Qonto changes only the fields sent: a
 * null field is not sent, so it stays as it is at Qonto. A field named in [clear] is sent as JSON `null`, which erases
 * it at Qonto (sandbox, 2026-12-08, R3: `null` and `""` both erase `vat_number` and `e_invoicing_address`). At least
 * one field must be set or cleared.
 *
 * @param name Name of the association, at most 250 characters.
 * @param email Contact e-mail of the association (where Qonto would write; CommonLink never asks Qonto to).
 * @param billingAddress Billing address (`billing_address`).
 * @param taxIdentificationNumber SIREN (9 digits) or SIRET (14 digits), at most 20 characters.
 * @param vatNumber Intra-community VAT number (`FR` + key + SIREN), at most 20 characters.
 * @param eInvoicingAddress E-invoicing address (`siren`, `siren_siret`… format); must exist in the Annuaire.
 * @param currency ISO 4217 currency, `EUR` (needed by an invoice that carries none).
 * @param locale Language of the client's documents (`fr`).
 * @param clear JSON names of fields to erase, among [CLEARABLE_FIELDS]; none of them may also be set.
 */
class QontoClientUpdate(
    val name: String? = null,
    val email: String? = null,
    val billingAddress: QontoAddress? = null,
    val taxIdentificationNumber: String? = null,
    val vatNumber: String? = null,
    val eInvoicingAddress: String? = null,
    val currency: String? = null,
    val locale: String? = null,
    val clear: Set<String> = emptySet(),
) {
    companion object {
        /**
         * The fields CommonLink may erase: the e-invoicing address, set only for an association with a SIREN and erased
         * otherwise, so that a stale address never survives at Qonto (tried in the sandbox, R3). `vat_number` is never
         * sent nor erased (Julian, J16).
         */
        val CLEARABLE_FIELDS = setOf("e_invoicing_address")
    }

    init {
        require(fields().isNotEmpty() || clear.isNotEmpty()) { "a client update needs at least one field" }
        require(CLEARABLE_FIELDS.containsAll(clear)) { "only $CLEARABLE_FIELDS can be cleared" }
        require(clear.none { it in fields() }) { "a field cannot be both set and cleared" }
        require(name == null || name.length in 1..250) { "name must be 1 to 250 characters" }
        require(taxIdentificationNumber == null || taxIdentificationNumber.length in 1..20) {
            "tax_identification_number must be 1 to 20 characters"
        }
        require(vatNumber == null || vatNumber.length in 1..20) { "vat_number must be 1 to 20 characters" }
    }

    /** JSON names of the fields set, in the order they are sent. */
    fun fields(): List<String> = listOfNotNull(
        name?.let { "name" },
        email?.let { "email" },
        locale?.let { "locale" },
        currency?.let { "currency" },
        billingAddress?.let { "billing_address" },
        taxIdentificationNumber?.let { "tax_identification_number" },
        vatNumber?.let { "vat_number" },
        eInvoicingAddress?.let { "e_invoicing_address" },
    )

    /** The names of the fields set and cleared only: no e-mail, no address, no identifier. */
    override fun toString(): String = "QontoClientUpdate(fields=${fields()}, clear=${clear.sorted()})"
}

/**
 * A Qonto client as CommonLink reads it (`client` object of `GET` / `PATCH /v2/clients/{id}`).
 *
 * @param id Qonto id of the client.
 * @param eInvoicingReachable `e_invoicing_reachable`: the client's e-invoicing address is active in both the French
 *   Annuaire and Peppol; null when Qonto's answer has none.
 */
data class QontoClientInfo(val id: String, val eInvoicingReachable: Boolean?)

/**
 * One of CommonLink's own Qonto bank accounts (`organization.bank_accounts[]` of `GET /v2/organization`). Its IBAN is
 * **ours**: printable on an invoice and in the transfer e-mail (billing invariant on IBANs), never logged.
 *
 * @param id Qonto id of the account: the `bank_account_id` of a direct debit subscription.
 * @param iban IBAN of the account: the `payment_methods.iban` of an invoice. Never logged.
 * @param bic BIC of the account. Never logged.
 * @param currency ISO 4217 currency of the account.
 * @param status `active` or `closed`.
 * @param main The account Qonto uses for billing (one per organization).
 * @param external `is_external_account`: an account at another bank, connected to Qonto.
 */
class QontoBankAccount(
    val id: String,
    val iban: String?,
    val bic: String?,
    val currency: String?,
    val status: String?,
    val main: Boolean,
    val external: Boolean,
) {
    /** True when CommonLink can be paid on this account: active, held at Qonto, in euros. */
    val usableForSettlement: Boolean
        get() = status == "active" && !external && currency == QONTO_CURRENCY && !iban.isNullOrBlank()

    /** Never prints the IBAN nor the BIC. */
    override fun toString(): String = "QontoBankAccount(id=$id, main=$main, status=$status)"
}

/**
 * One line of an invoice (one entry of `items`), validated against Qonto's documented limits.
 *
 * @param title At most 40 characters.
 * @param description At most 300 characters (Qonto's text says 300, its schema 1800: the stricter one is kept).
 * @param quantity Positive quantity, sent as a decimal string.
 * @param unitPrice Unit price excluding VAT, in euros, at scale 2, positive.
 * @param vatRate VAT rate as a fraction (`0.2` for 20 %), between 0 and 1.
 */
data class QontoInvoiceItem(
    val title: String,
    val description: String,
    val quantity: BigDecimal,
    val unitPrice: BigDecimal,
    val vatRate: BigDecimal,
) {
    init {
        require(title.isNotBlank() && title.length <= 40) { "item title must be 1 to 40 characters" }
        require(description.length <= 300) { "item description must be at most 300 characters" }
        require(quantity.signum() > 0) { "item quantity must be positive" }
        require(unitPrice.scale() == 2 && unitPrice.signum() > 0) { "item unit price must be positive, at scale 2" }
        require(vatRate.signum() >= 0 && vatRate <= BigDecimal.ONE) { "item VAT rate must be a fraction between 0 and 1" }
    }

    /** The title only: neither the amount nor the description (which holds the period and the base). */
    override fun toString(): String = "QontoInvoiceItem(title=$title)"
}

/**
 * What CommonLink sends to create a client invoice (`POST /v2/client_invoices`): status `unpaid`, currency `EUR`, paid
 * by transfer to [iban], nature "services" (`settings.transaction_type`, a constant of [QontoClient]). Never a `number`
 * (Qonto numbers it), never `payment_methods.direct_debit` (decision 25), never followed by `/send` (decision 10).
 *
 * @param clientId Qonto id of the client (the association).
 * @param issueDate Issue date printed on the invoice.
 * @param dueDate Due date.
 * @param performanceStart First day of the billed period (`performance_start_date`).
 * @param performanceEnd Last day of the billed period (`performance_end_date`), not before [performanceStart].
 * @param iban IBAN of CommonLink's receiving account (`payment_methods.iban`), read from Qonto
 *   ([QontoGateway.findSettlementAccount]). Never logged.
 * @param items The lines of the invoice, in the order printed (billing sprint F4: one per line of our invoice, oldest
 *   source month first); at least one.
 * @param header Free text above the lines; not sent when null (F4 sends none, C9).
 * @param footer Free text at the bottom; not sent when null (F4 sends none, C9).
 * @param termsAndConditions Terms printed on the invoice, at most 525 characters; not sent when null (F4 sends none).
 */
class QontoInvoiceDraft(
    val clientId: String,
    val issueDate: LocalDate,
    val dueDate: LocalDate,
    val performanceStart: LocalDate,
    val performanceEnd: LocalDate,
    val iban: String,
    val items: List<QontoInvoiceItem>,
    val header: String? = null,
    val footer: String? = null,
    val termsAndConditions: String? = null,
) {
    init {
        require(clientId.isNotBlank()) { "client id is required" }
        require(iban.isNotBlank()) { "receiving IBAN is required" }
        require(items.isNotEmpty()) { "an invoice needs at least one item" }
        require(!performanceEnd.isBefore(performanceStart)) { "performance end must not be before its start" }
        require(termsAndConditions == null || termsAndConditions.length <= 525) {
            "terms and conditions must be at most 525 characters"
        }
    }

    /** Never prints the IBAN nor any amount. */
    override fun toString(): String =
        "QontoInvoiceDraft(clientId=$clientId, issueDate=$issueDate, dueDate=$dueDate, " +
            "period=$performanceStart..$performanceEnd)"
}

/**
 * A client invoice as Qonto describes it (`client_invoice` object).
 *
 * @param id Qonto id of the invoice.
 * @param number Number Qonto gave it (the `reference` of its direct debit); null on a draft.
 * @param status Qonto's status, a free string (`draft`, `unpaid`, `paid`, `canceled` documented).
 * @param totalAmount Total including VAT (`total_amount.value`), scale 2.
 * @param vatAmount VAT amount (`vat_amount.value`), scale 2.
 * @param issueDate Issue date.
 * @param dueDate Due date.
 * @param paidAt `paid_at` as Qonto sends it (a date-time in the documentation); null while unpaid.
 * @param attachmentId Id of the invoice's PDF; null while Qonto still generates it (the field is then absent).
 * @param clientId `client.id`.
 * @param paymentIban IBAN of `payment_methods[0]` (ours). Never logged.
 * @param paymentBic BIC of `payment_methods[0]` (ours). Never logged.
 * @param performanceStart `performance_start_date`.
 * @param performanceEnd `performance_end_date`.
 */
class QontoInvoice(
    val id: String,
    val number: String?,
    val status: String?,
    val totalAmount: BigDecimal?,
    val vatAmount: BigDecimal?,
    val issueDate: LocalDate?,
    val dueDate: LocalDate?,
    val paidAt: String?,
    val attachmentId: String?,
    val clientId: String?,
    val paymentIban: String?,
    val paymentBic: String?,
    val performanceStart: LocalDate?,
    val performanceEnd: LocalDate?,
) {
    /** Never prints the IBAN. */
    override fun toString(): String = "QontoInvoice(id=$id, number=$number, status=$status)"
}

/**
 * One page of client invoices.
 *
 * @param nextPage Next page (`meta.next_page`) when it is after the page read; null on the last page.
 */
class QontoInvoicePage(val invoices: List<QontoInvoice>, val nextPage: Int?)

/**
 * An attachment (`attachment` object of `GET /v2/attachments/{id}`): for a client invoice, its PDF.
 *
 * @param id Qonto id of the attachment.
 * @param fileName File name.
 * @param contentType `file_content_type` (`application/pdf` expected for an invoice).
 * @param url Pre-signed download link, valid 30 minutes, on another host than the API. Access to the file: never
 *   logged.
 */
class QontoAttachment(val id: String, val fileName: String?, val contentType: String?, val url: String?) {
    /** Never prints the download link. */
    override fun toString(): String = "QontoAttachment(id=$id, contentType=$contentType)"
}

/**
 * What CommonLink sends to create a one-off SEPA direct debit (`POST /v2/sepa/direct_debit_subscriptions`,
 * `schedule_type: one_off`, `send_mandate_signature_email: false`).
 *
 * @param clientId Qonto id of the debtor client (the association).
 * @param mandateId Qonto id of its approved mandate (without it, Qonto would create a new mandate).
 * @param bankAccountId Qonto id of CommonLink's receiving account.
 * @param collectionDate `initial_collection_date`: the day of the debit.
 * @param amount Amount debited, in euros, positive, scale 2.
 * @param reference Remittance information sent to the debtor's bank: the invoice number.
 * @param notifyClient `notify_client`; false (decision 29): CommonLink sends its own e-mails.
 */
class QontoDirectDebitDraft(
    val clientId: String,
    val mandateId: String,
    val bankAccountId: String,
    val collectionDate: LocalDate,
    val amount: BigDecimal,
    val reference: String,
    val notifyClient: Boolean = false,
) {
    init {
        require(clientId.isNotBlank() && mandateId.isNotBlank() && bankAccountId.isNotBlank()) {
            "client, mandate and bank account ids are required"
        }
        require(reference.isNotBlank()) { "reference is required" }
        require(amount.scale() == 2 && amount.signum() > 0) { "amount must be positive, at scale 2" }
    }

    /** Neither the amount nor the reference (the invoice number adds nothing to an HTTP diagnosis). */
    override fun toString(): String =
        "QontoDirectDebitDraft(clientId=$clientId, mandateId=$mandateId, collectionDate=$collectionDate)"
}

/**
 * A SEPA direct debit subscription as Qonto describes it (`direct_debit_subscription` object). It carries no client id.
 *
 * @param id Qonto id of the subscription.
 * @param mandateId `direct_debit_mandate_id`.
 * @param bankAccountId `bank_account_id` (CommonLink's receiving account).
 * @param initialCollectionDate `initial_collection_date`.
 * @param amount `amount.value`, scale 2.
 * @param reference `reference` (the invoice number).
 * @param status Qonto's status, a free string (`pending_mandate_signature`, `scheduled`, `in_progress`, `completed`,
 *   `canceled` documented).
 * @param nextCollectionDate `schedule_next_collection_date`; absent once completed or canceled.
 * @param createdAt `created_at` as sent.
 */
class QontoDirectDebitSubscription(
    val id: String,
    val mandateId: String?,
    val bankAccountId: String?,
    val initialCollectionDate: LocalDate?,
    val amount: BigDecimal?,
    val reference: String?,
    val status: String?,
    val nextCollectionDate: LocalDate?,
    val createdAt: String?,
) {
    /** Neither the amount nor the reference. */
    override fun toString(): String = "QontoDirectDebitSubscription(id=$id, status=$status)"

    companion object {
        /**
         * The only statuses the list endpoint filters on (`status[]`): the subscriptions that may still debit.
         * A subscription just created is `scheduled`.
         */
        val LISTABLE_STATUSES = listOf("pending_mandate_signature", "scheduled", "in_progress")

        /**
         * Refuses, before any call, a list filter Qonto cannot apply: [statuses] empty or holding a status outside
         * [LISTABLE_STATUSES] (Qonto documents no other value; an empty filter would list every subscription).
         *
         * @throws IllegalArgumentException on such a filter.
         */
        fun requireListable(statuses: List<String>) {
            require(statuses.isNotEmpty() && LISTABLE_STATUSES.containsAll(statuses)) {
                "subscriptions can be listed by $LISTABLE_STATUSES only, got $statuses"
            }
        }
    }
}

/**
 * One page of direct debit subscriptions.
 *
 * @param nextPage Next page (`meta.next_page`) when it is after the page read; null on the last page.
 */
class QontoDirectDebitSubscriptionPage(val subscriptions: List<QontoDirectDebitSubscription>, val nextPage: Int?)

/**
 * One collection of a subscription (`direct_debit_collection` object): the debit actually presented. Read only.
 *
 * @param id Qonto id of the collection.
 * @param subscriptionId `direct_debit_subscription_id`.
 * @param amount `amount.value`, scale 2.
 * @param collectionDate `collection_date`.
 * @param reference The subscription's reference.
 * @param status Fine-grained status, a free string (`pending`, `on_hold`, `completed`, `declined`, `rejected`,
 *   `canceled`, `returned`, `refunded` documented).
 * @param statusReason Free text of the reason, when one applies.
 * @param statusReasonCode ISO 20022 reason code (`AC01`, `MD01`…), when one applies.
 * @param statusReasonGroup Stable group of the reason (`insufficient_funds`, `no_mandate`…): what F5 and F6 read.
 * @param uniqueMandateReference RUM of the mandate debited.
 */
class QontoDirectDebitCollection(
    val id: String,
    val subscriptionId: String?,
    val amount: BigDecimal?,
    val collectionDate: LocalDate?,
    val reference: String?,
    val status: String?,
    val statusReason: String?,
    val statusReasonCode: String?,
    val statusReasonGroup: String?,
    val uniqueMandateReference: String?,
) {
    /** Neither the amount nor the reference. */
    override fun toString(): String =
        "QontoDirectDebitCollection(id=$id, status=$status, statusReasonGroup=$statusReasonGroup)"
}

/**
 * One page of collections.
 *
 * @param nextPage Next page (`meta.next_page`) when it is after the page read; null on the last page.
 */
class QontoDirectDebitCollectionPage(val collections: List<QontoDirectDebitCollection>, val nextPage: Int?)
