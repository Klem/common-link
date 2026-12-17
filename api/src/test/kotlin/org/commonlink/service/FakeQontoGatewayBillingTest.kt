package org.commonlink.service

import com.fasterxml.jackson.databind.ObjectMapper
import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoApiErrors
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Demo mode of the billing calls ([FakeQontoGateway], billing sprint F1): the shapes and statuses of Qonto's
 * documentation, the refusals the sandbox answered on 2026-12-08 (the others assumed), the asynchronous PDF id, totals
 * computed on the line, `mark_as_paid` replayable, cancellation then 422, the bank's answer played by
 * [FakeQontoGateway.settleCollection], and the searches after an uncertain outcome (default methods of [QontoGateway]).
 */
class FakeQontoGatewayBillingTest {

    private val mapper = ObjectMapper().findAndRegisterModules()
    private val now = Instant.parse("2027-01-01T08:00:00Z")
    private val gateway = FakeQontoGateway(
        QontoProperties(mock = true, redirectUri = "https://localhost:8080/api/public/webhooks/qonto"),
        mapper,
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private val december = LocalDate.parse("2026-12-01") to LocalDate.parse("2026-12-31")

    /** A client as created at the mandate signature: no SIREN, no address (Qonto refuses to invoice it, R2). */
    private fun newBareClient(): String = gateway.createClient("at", QontoClientDraft("Les Restos", "c@asso.example", null)).id

    /** A client Qonto can invoice: address and identifier set, as [QontoBillingClientService] does before an invoice. */
    private fun newClient(): String = newBareClient().also {
        gateway.updateClient(
            "at", it,
            QontoClientUpdate(billingAddress = QontoAddress("42 RUE DE CLICHY", "PARIS", "75009", "FR"), taxIdentificationNumber = "W751234567"),
        )
    }

    private fun approvedMandate(clientId: String): QontoMandate {
        val mandate = gateway.createMandate("at", clientId).mandate
        assertTrue(gateway.sign(mandate.id))
        return mandate
    }

    private fun draft(
        clientId: String,
        unitPrice: String,
        period: Pair<LocalDate, LocalDate> = december,
        issueDate: String = "2027-01-01",
    ) = QontoInvoiceDraft(
        clientId = clientId,
        issueDate = LocalDate.parse(issueDate),
        dueDate = LocalDate.parse("2027-01-15"),
        performanceStart = period.first,
        performanceEnd = period.second,
        iban = FakeQontoGateway.DEMO_SETTLEMENT_IBAN,
        items = listOf(QontoInvoiceItem("Commission CommonLink", "8 % HT", BigDecimal.ONE, BigDecimal(unitPrice), BigDecimal("0.2"))),
    )

    private fun debit(clientId: String, mandateId: String, reference: String, date: String = "2027-01-15") = QontoDirectDebitDraft(
        clientId = clientId,
        mandateId = mandateId,
        bankAccountId = FakeQontoGateway.DEMO_BANK_ACCOUNT_ID,
        collectionDate = LocalDate.parse(date),
        amount = BigDecimal("96.00"),
        reference = reference,
    )

    @Test
    fun `client update - fields merged, reachable only once an e-invoicing address was sent, unknown client 404`() {
        val clientId = newClient()

        assertEquals(QontoClientInfo(clientId, false), gateway.getClient("at", clientId))
        assertEquals(QontoClientInfo(clientId, false), gateway.updateClient("at", clientId, QontoClientUpdate(currency = "EUR")))
        assertEquals(QontoClientInfo(clientId, true), gateway.updateClient("at", clientId, QontoClientUpdate(eInvoicingAddress = "775671356")))
        val ex = assertThrows(QontoRequestRefusedException::class.java) { gateway.getClient("at", "unknown") }
        assertEquals(404, ex.status)
        assertEquals(QontoApiErrors.CLIENT_NOT_FOUND, ex.errorCode)
    }

    @Test
    fun `client update - every field merged, readable through clientSnapshot, the SIREN of the creation kept`() {
        val clientId = gateway.createClient("at", QontoClientDraft("Les Restos", "c@asso.example", "404833048")).id
        val address = QontoAddress("42 RUE DE CLICHY", "PARIS", "75009", "FR")

        gateway.updateClient(
            "at", clientId,
            QontoClientUpdate(
                name = "Les Restos du Coeur", email = "new@asso.example", billingAddress = address,
                vatNumber = "FR83404833048", currency = "EUR", locale = "fr",
            ),
        )

        val snapshot = gateway.clientSnapshot(clientId)!!
        assertEquals("Les Restos du Coeur", snapshot.name)
        assertEquals("new@asso.example", snapshot.email)
        assertEquals("404833048", snapshot.taxIdentificationNumber)
        assertEquals(address, snapshot.billingAddress)
        assertEquals("FR83404833048", snapshot.vatNumber)
        assertEquals("EUR", snapshot.currency)
        assertEquals("fr", snapshot.locale)
        assertNull(snapshot.eInvoicingAddress)
        assertNull(gateway.clientSnapshot("unknown"))
    }

    @Test
    fun `client update - the e-invoicing address cleared is erased, as Qonto does with null (R3), then unreachable`() {
        val clientId = newClient()
        val reachable = gateway.updateClient("at", clientId, QontoClientUpdate(eInvoicingAddress = "404833048"))
        assertEquals(QontoClientInfo(clientId, true), reachable)

        val info = gateway.updateClient(
            "at", clientId, QontoClientUpdate(currency = "EUR", clear = setOf("e_invoicing_address")),
        )

        assertEquals(QontoClientInfo(clientId, false), info)
        assertNull(gateway.clientSnapshot(clientId)!!.eInvoicingAddress)
        assertEquals("EUR", gateway.clientSnapshot(clientId)!!.currency)
    }

    @Test
    fun `client update - an e-invoicing address absent from the Annuaire is kept and unreachable (R1), no VAT key check (R4)`() {
        val clientId = newClient()

        val info = gateway.updateClient(
            "at", clientId,
            QontoClientUpdate(eInvoicingAddress = FakeQontoGateway.DEMO_UNLISTED_E_INVOICING_ADDRESS, vatNumber = "FR00000000000"),
        )

        assertEquals(QontoClientInfo(clientId, false), info)
        assertEquals(FakeQontoGateway.DEMO_UNLISTED_E_INVOICING_ADDRESS, gateway.clientSnapshot(clientId)!!.eInvoicingAddress)
        assertEquals("FR00000000000", gateway.clientSnapshot(clientId)!!.vatNumber)
    }

    @Test
    fun `invoice - a client without billing address, then without identifier, refused 422 required as in the sandbox (R2)`() {
        val clientId = newBareClient()

        val noAddress = assertThrows(QontoRequestRefusedException::class.java) { gateway.createInvoice("at", draft(clientId, "80.00")) }
        assertEquals(422, noAddress.status)
        assertEquals(QontoApiErrors.REQUIRED, noAddress.errorCode)
        assertEquals("/data/attributes/customer/billing_address", noAddress.errorPointer)

        gateway.updateClient("at", clientId, QontoClientUpdate(billingAddress = QontoAddress("42 RUE DE CLICHY", "PARIS", "75009", "FR")))
        val noTin = assertThrows(QontoRequestRefusedException::class.java) { gateway.createInvoice("at", draft(clientId, "80.00")) }
        assertEquals(422, noTin.status)
        assertEquals(QontoApiErrors.REQUIRED, noTin.errorCode)
        assertEquals("/data/attributes/customer/tin_number", noTin.errorPointer)

        gateway.updateClient("at", clientId, QontoClientUpdate(taxIdentificationNumber = "W751234567"))
        assertEquals("unpaid", gateway.createInvoice("at", draft(clientId, "80.00")).status)
    }

    @Test
    fun `bank account - one main active EUR account, the configured id when set, usable for settlement`() {
        val configured = FakeQontoGateway(QontoProperties(mock = true, bankAccountId = "ba-configured"), mapper)

        val account = gateway.findSettlementAccount("at", "")
        assertNotNull(account)
        assertEquals(FakeQontoGateway.DEMO_BANK_ACCOUNT_ID, account!!.id)
        assertEquals(FakeQontoGateway.DEMO_SETTLEMENT_IBAN, account.iban)
        assertEquals("ba-configured", configured.findSettlementAccount("at", "ba-configured")?.id)
        assertNull(configured.findSettlementAccount("at", "another-account"))
    }

    @Test
    fun `invoice - unpaid, DEMO number, totals 80,00 to 96,00 and 0,13 to 0,16, attachment id absent then present`() {
        val clientId = newClient()

        val created = gateway.createInvoice("at", draft(clientId, "80.00"))
        val small = gateway.createInvoice("at", draft(clientId, "0.13"))

        assertEquals("unpaid", created.status)
        assertEquals("DEMO-2027-0001", created.number)
        assertEquals(BigDecimal("96.00"), created.totalAmount)
        assertEquals(BigDecimal("16.00"), created.vatAmount)
        assertEquals(BigDecimal("0.16"), small.totalAmount)
        assertEquals(BigDecimal("0.03"), small.vatAmount)
        assertNull(created.attachmentId, "absent in the creation answer, as at Qonto")
        val reread = gateway.getInvoice("at", created.id)
        assertNotNull(reread.attachmentId)
        assertEquals(FakeQontoGateway.DEMO_SETTLEMENT_IBAN, reread.paymentIban)
        assertEquals(clientId, reread.clientId)
        val ex = assertThrows(QontoRequestRefusedException::class.java) { gateway.createInvoice("at", draft("unknown", "1.00")) }
        assertEquals(404, ex.status)
        assertEquals(QontoApiErrors.CUSTOMER_NOT_FOUND, ex.errorCode, "the sandbox's code, not not_found")
    }

    @Test
    fun `invoice - an issue date after today refused 422 issue_date_in_future, a second invoice for the period accepted`() {
        val clientId = newClient()
        val tomorrow = draft(clientId, "80.00", issueDate = "2027-01-02")

        val future = assertThrows(QontoRequestRefusedException::class.java) { gateway.createInvoice("at", tomorrow) }
        val first = gateway.createInvoice("at", draft(clientId, "80.00"))
        val second = gateway.createInvoice("at", draft(clientId, "80.00"))

        assertEquals(422, future.status)
        assertEquals(QontoApiErrors.ISSUE_DATE_IN_FUTURE, future.errorCode)
        assertNotEquals(first.id, second.id, "Qonto does not refuse a duplicate: the caller avoids it")
    }

    @Test
    fun `invoice - an IBAN that is not the demo account's refused 422, the BIC read back is the account's`() {
        val clientId = newClient()
        val foreign = QontoInvoiceDraft(
            clientId, LocalDate.parse("2027-01-01"), LocalDate.parse("2027-01-15"), december.first, december.second,
            "FR7630006000011234567890189",
            listOf(QontoInvoiceItem("Commission CommonLink", "8 % HT", BigDecimal.ONE, BigDecimal("80.00"), BigDecimal("0.2"))),
        )

        val refused = assertThrows(QontoRequestRefusedException::class.java) { gateway.createInvoice("at", foreign) }
        val invoice = gateway.createInvoice("at", draft(clientId, "80.00"))

        assertEquals(422, refused.status)
        assertEquals(QontoApiErrors.INVALID, refused.errorCode)
        assertEquals("/payment_methods/iban", refused.errorPointer)
        assertEquals(gateway.getBankAccounts("at").single().bic, invoice.paymentBic)
    }

    /** Two lines of base 1,00 (HT 0,08 each): VAT rounded on each line then added (0,04), not on the total (0,03). */
    @Test
    fun `invoice - two items, VAT rounded on each line then added - 0,16 HT, 0,04 VAT, 0,20 total`() {
        val clientId = newClient()
        val item = QontoInvoiceItem("Commission CommonLink 8 % HT", "base : 1,00 €", BigDecimal.ONE, BigDecimal("0.08"), BigDecimal("0.2"))
        val twoLines = QontoInvoiceDraft(
            clientId, LocalDate.parse("2027-01-01"), LocalDate.parse("2027-01-15"), december.first, december.second,
            FakeQontoGateway.DEMO_SETTLEMENT_IBAN, listOf(item, item),
        )

        val invoice = gateway.createInvoice("at", twoLines)

        assertEquals(BigDecimal("0.04"), invoice.vatAmount)
        assertEquals(BigDecimal("0.20"), invoice.totalAmount)
        val pdf = gateway.downloadAttachment(gateway.getAttachment("at", gateway.getInvoice("at", invoice.id).attachmentId!!))
        assertTrue(String(pdf.copyOfRange(0, 5), Charsets.US_ASCII) == "%PDF-")
    }

    @Test
    fun `send by e-invoice - accepted and replayable without effect, unknown invoice 404, 403 when not activated`() {
        val invoice = gateway.createInvoice("at", draft(newClient(), "80.00"))
        assertFalse(gateway.eInvoiceRequested(invoice.id))

        gateway.sendInvoiceByEInvoice("at", invoice.id)
        gateway.sendInvoiceByEInvoice("at", invoice.id)

        assertTrue(gateway.eInvoiceRequested(invoice.id))
        val unknown = assertThrows(QontoRequestRefusedException::class.java) { gateway.sendInvoiceByEInvoice("at", "unknown") }
        assertEquals(404, unknown.status)
        assertEquals(QontoApiErrors.NOT_FOUND, unknown.errorCode)
        val other = gateway.createInvoice("at", draft(newClient(), "80.00"))
        gateway.eInvoicingActivated = false
        val forbidden = assertThrows(QontoRequestRefusedException::class.java) { gateway.sendInvoiceByEInvoice("at", other.id) }
        assertEquals(403, forbidden.status)
        assertEquals(QontoApiErrors.INSUFFICIENT_PERMISSIONS, forbidden.errorCode, "the sandbox's answer of 2026-12-09")
        assertFalse(gateway.eInvoiceRequested(other.id))
    }

    @Test
    fun `list subscriptions - only the listable statuses are accepted, as by the real client`() {
        assertThrows(IllegalArgumentException::class.java) { gateway.listDirectDebitSubscriptions("at", listOf("completed"), 1) }
        assertThrows(IllegalArgumentException::class.java) { gateway.listDirectDebitSubscriptions("at", emptyList(), 1) }
        assertTrue(gateway.listDirectDebitSubscriptions("at", listOf("scheduled"), 1).subscriptions.isEmpty())
    }

    @Test
    fun `mark as paid - unpaid to paid, replayable with a new date, refused in the future`() {
        val invoice = gateway.createInvoice("at", draft(newClient(), "80.00"))

        val paid = gateway.markInvoiceAsPaid("at", invoice.id, LocalDate.parse("2027-01-01"))
        val again = gateway.markInvoiceAsPaid("at", invoice.id, LocalDate.parse("2026-12-31"))

        assertEquals("paid", paid.status)
        assertEquals("2027-01-01T00:00:00Z", paid.paidAt)
        assertEquals("2026-12-31T00:00:00Z", again.paidAt)
        val future = assertThrows(QontoRequestRefusedException::class.java) {
            gateway.markInvoiceAsPaid("at", invoice.id, LocalDate.parse("2027-01-02"))
        }
        assertEquals(422, future.status)
    }

    @Test
    fun `attachment - PDF link of the demo, downloaded as a real PDF, an unknown link refused`() {
        val invoice = gateway.createInvoice("at", draft(newClient(), "80.00"))
        val attachmentId = gateway.getInvoice("at", invoice.id).attachmentId!!

        val attachment = gateway.getAttachment("at", attachmentId)
        val bytes = gateway.downloadAttachment(attachment)

        assertEquals("application/pdf", attachment.contentType)
        assertEquals("${invoice.number}.pdf", attachment.fileName)
        assertTrue(String(bytes.copyOfRange(0, 5), Charsets.US_ASCII) == "%PDF-")
        assertThrows(QontoUnavailableException::class.java) {
            gateway.downloadAttachment(QontoAttachment("x", "x.pdf", "application/pdf", "https://elsewhere.example/x"))
        }
    }

    @Test
    fun `subscription - scheduled with one pending collection, refused 400 invalid on a canceled mandate as in the sandbox`() {
        val clientId = newClient()
        val mandate = approvedMandate(clientId)
        val canceled = approvedMandate(clientId).also { gateway.cancelMandate("at", it.id) }

        val subscription = gateway.createDirectDebitSubscription("at", debit(clientId, mandate.id, "DEMO-2027-0001"))
        val collections = gateway.listDirectDebitCollections("at", subscription.id, 1)

        assertEquals("scheduled", subscription.status)
        assertEquals(LocalDate.parse("2027-01-15"), subscription.initialCollectionDate)
        val collection = collections.collections.single()
        assertEquals("pending", collection.status)
        assertEquals(BigDecimal("96.00"), collection.amount)
        assertEquals("DEMO-2027-0001", collection.reference)
        assertEquals(mandate.uniqueMandateReference, collection.uniqueMandateReference)
        assertNull(collections.nextPage)
        val refused = assertThrows(QontoRequestRefusedException::class.java) {
            gateway.createDirectDebitSubscription("at", debit(clientId, canceled.id, "DEMO-2027-0002"))
        }
        assertEquals(400, refused.status, "the sandbox answers 400 on a canceled mandate, not 422")
        assertEquals(QontoApiErrors.INVALID, refused.errorCode)
        assertNull(refused.errorPointer, "no pointer in the sandbox's answer")
        assertTrue(refused.responseBody!!.contains("mandate status not allowed"))
    }

    @Test
    fun `subscription - assumed refusals - pending, unknown or another client's mandate, foreign receiving account`() {
        val clientId = newClient()
        val mandate = approvedMandate(clientId)
        val pending = gateway.createMandate("at", clientId).mandate
        val otherClientMandate = approvedMandate(newClient())

        fun refusal(draft: QontoDirectDebitDraft) =
            assertThrows(QontoRequestRefusedException::class.java) { gateway.createDirectDebitSubscription("at", draft) }

        // Assumed: Qonto's documented example answers a `pending_mandate_signature` subscription instead (not tried).
        val onPending = refusal(debit(clientId, pending.id, "DEMO-2027-0001"))
        val onUnknown = refusal(debit(clientId, "unknown-mandate", "DEMO-2027-0002"))
        val onOtherClient = refusal(debit(clientId, otherClientMandate.id, "DEMO-2027-0003"))
        val onOtherAccount = refusal(
            QontoDirectDebitDraft(clientId, mandate.id, "other", LocalDate.parse("2027-01-15"), BigDecimal("96.00"), "DEMO-2027-0004"),
        )

        listOf(onPending, onUnknown, onOtherClient).forEach {
            assertEquals(400, it.status)
            assertEquals(QontoApiErrors.INVALID, it.errorCode)
            assertNull(it.errorPointer)
        }
        assertEquals(400, onOtherAccount.status)
        assertEquals(QontoApiErrors.INVALID, onOtherAccount.errorCode)
        assertEquals("/direct_debit_subscription/bank_account_id", onOtherAccount.errorPointer)
    }

    @Test
    fun `cancel - scheduled to canceled with its collection, then 422 subscription_not_cancelable`() {
        val clientId = newClient()
        val subscription = gateway.createDirectDebitSubscription("at", debit(clientId, approvedMandate(clientId).id, "DEMO-2027-0001"))

        val canceled = gateway.cancelDirectDebitSubscription("at", subscription.id)

        assertEquals("canceled", canceled.status)
        assertNull(canceled.nextCollectionDate)
        val collection = gateway.listDirectDebitCollections("at", subscription.id, 1).collections.single()
        assertEquals("canceled", collection.status)
        assertEquals("user_requested", collection.statusReason, "as in the sandbox")
        assertEquals("undisclosed", collection.statusReasonGroup)
        val again = assertThrows(QontoRequestRefusedException::class.java) { gateway.cancelDirectDebitSubscription("at", subscription.id) }
        assertEquals(422, again.status)
        assertEquals(QontoApiErrors.SUBSCRIPTION_NOT_CANCELABLE, again.errorCode)
        val unknown = assertThrows(QontoRequestRefusedException::class.java) { gateway.getDirectDebitSubscription("at", "unknown") }
        assertEquals(404, unknown.status)
        assertEquals(QontoApiErrors.NOT_FOUND, unknown.errorCode)
        assertTrue(unknown.responseBody!!.contains("Subscription not found"), "the sandbox's detail")
    }

    @Test
    fun `settle collection - bank answers played on the collection, the one-off subscription follows`() {
        val clientId = newClient()
        val mandateId = approvedMandate(clientId).id
        val collected = gateway.createDirectDebitSubscription("at", debit(clientId, mandateId, "DEMO-2027-0001"))
        val rejected = gateway.createDirectDebitSubscription("at", debit(clientId, mandateId, "DEMO-2027-0002"))
        val collectedId = gateway.listDirectDebitCollections("at", collected.id, 1).collections.single().id
        val rejectedId = gateway.listDirectDebitCollections("at", rejected.id, 1).collections.single().id

        assertTrue(gateway.settleCollection(collectedId, "on_hold"))
        assertEquals("in_progress", gateway.getDirectDebitSubscription("at", collected.id).status)
        assertTrue(gateway.settleCollection(collectedId, "completed"))
        assertTrue(gateway.settleCollection(rejectedId, "rejected", "insufficient_funds"))

        assertEquals("completed", gateway.getDirectDebitCollection("at", collectedId).status)
        assertEquals("completed", gateway.getDirectDebitSubscription("at", collected.id).status)
        val rejection = gateway.getDirectDebitCollection("at", rejectedId)
        assertEquals("rejected", rejection.status)
        assertEquals("insufficient_funds", rejection.statusReasonGroup)
        assertFalse(gateway.settleCollection("unknown", "completed"))
        assertThrows(QontoRequestRefusedException::class.java) { gateway.cancelDirectDebitSubscription("at", collected.id) }
    }

    @Test
    fun `find subscriptions - same reference on another mandate or another date left out`() {
        val clientId = newClient()
        val mandate = approvedMandate(clientId).id
        val otherMandate = approvedMandate(clientId).id
        val first = gateway.createDirectDebitSubscription("at", debit(clientId, mandate, "DEMO-2027-0001", "2027-01-15"))
        val second = gateway.createDirectDebitSubscription("at", debit(clientId, mandate, "DEMO-2027-0001", "2027-02-01"))
        gateway.createDirectDebitSubscription("at", debit(clientId, otherMandate, "DEMO-2027-0001", "2027-01-15"))
        gateway.createDirectDebitSubscription("at", debit(clientId, mandate, "DEMO-2027-0009", "2027-01-15"))

        val found = gateway.findSubscriptions("at", "DEMO-2027-0001", mandate, LocalDate.parse("2027-01-15"))
        val secondPresentation = gateway.findSubscriptions("at", "DEMO-2027-0001", mandate, LocalDate.parse("2027-02-01"))

        assertEquals(listOf(first.id), found.map { it.id })
        assertEquals(listOf(second.id), secondPresentation.map { it.id })
        gateway.cancelDirectDebitSubscription("at", first.id)
        assertTrue(
            gateway.findSubscriptions("at", "DEMO-2027-0001", mandate, LocalDate.parse("2027-01-15")).isEmpty(),
            "canceled ones are not listable",
        )
    }

    @Test
    fun `find invoices for a period - same client and exact period, other client, other month and canceled left out`() {
        val clientId = newClient()
        val otherClient = newClient()
        val wanted = gateway.createInvoice("at", draft(clientId, "80.00"))
        gateway.createInvoice("at", draft(otherClient, "80.00"))
        gateway.createInvoice("at", draft(clientId, "80.00", LocalDate.parse("2026-11-01") to LocalDate.parse("2026-11-30")))

        val found = gateway.findInvoicesForPeriod("at", clientId, december.first, december.second, now.minusSeconds(60))

        assertEquals(listOf(wanted.id), found.map { it.id })
        assertTrue(
            gateway.findInvoicesForPeriod("at", clientId, december.first, december.second, now.plusSeconds(1)).isEmpty(),
            "created before createdFrom",
        )
    }

    @Test
    fun `search defaults walk every page until the last one`() {
        val pages = mapOf(
            1 to QontoDirectDebitSubscriptionPage(listOf(sub("s-1", "R-1"), sub("s-2", "R-2")), 2),
            2 to QontoDirectDebitSubscriptionPage(listOf(sub("s-3", "R-1")), 3),
            3 to QontoDirectDebitSubscriptionPage(listOf(sub("s-4", "R-1")), null),
        )
        val invoicePages = mapOf(
            1 to QontoInvoicePage(listOf(inv("i-1", "cl-1", "canceled")), 2),
            2 to QontoInvoicePage(listOf(inv("i-2", "cl-1", "unpaid"), inv("i-3", "cl-2", "unpaid")), 2),
        )
        val paged = object : QontoGateway by gateway {
            val pagesRead = mutableListOf<Int>()
            override fun listDirectDebitSubscriptions(accessToken: String, statuses: List<String>, page: Int) =
                pages.getValue(page).also { pagesRead += page }
            override fun listInvoices(accessToken: String, createdFrom: Instant, page: Int) = invoicePages.getValue(page)

            // Delegation would forward the searches to the fake itself: call the interface's own implementations.
            override fun findSubscriptions(accessToken: String, reference: String, mandateId: String, collectionDate: LocalDate) =
                super<QontoGateway>.findSubscriptions(accessToken, reference, mandateId, collectionDate)

            override fun findInvoicesForPeriod(
                accessToken: String,
                clientId: String,
                periodStart: LocalDate,
                periodEnd: LocalDate,
                createdFrom: Instant,
            ) = super<QontoGateway>.findInvoicesForPeriod(accessToken, clientId, periodStart, periodEnd, createdFrom)
        }

        val found = paged.findSubscriptions("at", "R-1", "m-1", LocalDate.parse("2027-01-15"))
        val invoices = paged.findInvoicesForPeriod("at", "cl-1", december.first, december.second, now)

        assertEquals(listOf("s-1", "s-3", "s-4"), found.map { it.id })
        assertEquals(listOf(1, 2, 3), paged.pagesRead)
        assertEquals(listOf("i-2"), invoices.map { it.id }, "a next page not after the current one ends the walk")
    }

    private fun sub(id: String, reference: String) =
        QontoDirectDebitSubscription(id, "m-1", "ba-1", LocalDate.parse("2027-01-15"), BigDecimal("96.00"), reference, "scheduled", null, null)

    private fun inv(id: String, clientId: String, status: String) = QontoInvoice(
        id, "N-$id", status, BigDecimal("96.00"), BigDecimal("16.00"), null, null, null, null, clientId, null, null,
        december.first, december.second,
    )
}
