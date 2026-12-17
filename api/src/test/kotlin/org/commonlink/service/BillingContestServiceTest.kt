package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.AuthProvider
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceContest
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.User
import org.commonlink.entity.UserRole
import org.commonlink.exception.BillingContestErrorCode
import org.commonlink.exception.BillingContestUnprocessableException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.UnprocessableEntityException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceContestRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [BillingContestService] (billing sprint F6, plan F), every collaborator mocked: the list (404, last debit and
 * contestations of each invoice, one query each), the message date and the answer checked before any change, the alert
 * when a contestation is lifted too late, and the pass step canceling the scheduled debit of a
 * contested invoice (canceled, answer lost, already sent, nothing to cancel). The store's transitions are proven on
 * PostgreSQL in [org.commonlink.repository.BillingDebitPostgresTest].
 */
class BillingContestServiceTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val debitRepository = mockk<BillingDebitRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val contestRepository = mockk<BillingInvoiceContestRepository> {
        every { findByInvoiceIdInOrderByContestedAtAscIdAsc(any()) } returns emptyList()
    }
    private val userRepository = mockk<UserRepository>()
    private val contestStore = mockk<BillingContestStore>()
    private val debitStore = mockk<BillingDebitStore>(relaxed = true)
    private val gateway = mockk<QontoGateway>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    /** Monday 11/01/2027, 10:00 in Paris. */
    private val now = Instant.parse("2027-01-11T09:00:00Z")
    private val associationId = UUID.randomUUID()
    private val curatorId = UUID.randomUUID()
    private val pass = BillingQontoContext.Pass(
        "token", QontoBankAccount("ba-1", "FR7616958000010000000000140", "QNTOFRP1XXX", "EUR", "active", main = true, external = false),
    )

    private fun service(at: Instant = now) = BillingContestService(
        invoiceRepository, debitRepository, profileRepository, contestRepository, userRepository, contestStore, debitStore, gateway, alerts,
    ).also { it.clock = Clock.fixed(at, ZoneOffset.UTC) }

    /** A curator known to the user repository. */
    private fun curator(id: UUID, email: String): User = User(id = id, email = email, role = UserRole.CURATOR, provider = AuthProvider.EMAIL)

    private fun invoice(status: BillingInvoiceStatus = BillingInvoiceStatus.DEBITING, month: YearMonth = YearMonth.of(2026, 12)) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = month,
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = status, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        issueDate = LocalDate.of(2027, 1, 1), dueDate = LocalDate.of(2027, 1, 15), sentAt = Instant.parse("2027-01-01T01:00:00Z"),
        sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        announcedSettlementDate = LocalDate.of(2027, 1, 15), issuedAt = Instant.parse("2027-01-01T00:30:00Z"),
        createdAt = Instant.parse("2027-01-01T00:00:00Z"), updatedAt = Instant.parse("2027-01-01T01:00:00Z"),
        contestedAt = now,
    )

    private fun debit(invoice: BillingInvoice, status: BillingDebitStatus, date: LocalDate = LocalDate.of(2027, 1, 15)) = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoice.id, mandateId = UUID.randomUUID(), collectionDate = date,
        amount = BigDecimal("96.00"), reference = "F-2027-001", requestedAt = now, claimedAt = now, createdAt = now, updatedAt = now,
        status = status, qontoSubscriptionId = "qs-1",
    )

    private fun collections(status: String?) = QontoDirectDebitCollectionPage(
        listOfNotNull(status?.let { QontoDirectDebitCollection("qc-1", "qs-1", BigDecimal("96.00"), LocalDate.of(2027, 1, 15), "F-2027-001", it, null, null, null, "RUM-1") }),
        null,
    )

    private fun lastDebit(invoice: BillingInvoice, debit: BillingDebit?) {
        every { debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id) } returns listOfNotNull(debit)
        every { profileRepository.findById(associationId) } returns Optional.empty()
    }

    @Test
    fun `list - 404 for an unknown association, each invoice with its last debit`() {
        every { profileRepository.existsById(associationId) } returns false
        assertThrows<NotFoundException> { service().list(associationId) }

        every { profileRepository.existsById(associationId) } returns true
        val december = invoice()
        val november = invoice(BillingInvoiceStatus.PAID, YearMonth.of(2026, 11))
        every { invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(associationId) } returns listOf(december, november)
        val first = debit(december, BillingDebitStatus.FAILED, LocalDate.of(2027, 1, 15))
        val second = debit(december, BillingDebitStatus.SCHEDULED, LocalDate.of(2027, 1, 21))
        every { debitRepository.findByInvoiceIdInOrderByCreatedAtAsc(listOf(december.id, november.id)) } returns listOf(first, second)

        val list = service().list(associationId)

        assertEquals(listOf("2026-12", "2026-11"), list.map { it.periodMonth })
        assertEquals(BillingDebitStatus.SCHEDULED, list[0].lastDebitStatus)
        assertEquals(LocalDate.of(2027, 1, 21), list[0].lastDebitCollectionDate)
        assertEquals(null, list[1].lastDebitStatus)
        assertEquals(listOf(0, 0), list.map { it.contests.size })
        // No contestation: the users are not read.
        verify(exactly = 0) { userRepository.findAllById(any()) }
    }

    @Test
    fun `list - the contestations of each invoice with their curators and deadlines, two queries whatever the number of invoices`() {
        every { profileRepository.existsById(associationId) } returns true
        val december = invoice()
        val november = invoice(BillingInvoiceStatus.PAID, YearMonth.of(2026, 11))
        val october = invoice(BillingInvoiceStatus.PAID, YearMonth.of(2026, 10))
        every { invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(associationId) } returns listOf(december, november, october)
        every { debitRepository.findByInvoiceIdInOrderByCreatedAtAsc(any()) } returns emptyList()
        val other = UUID.randomUUID()
        val gone = UUID.randomUUID()
        val at = Instant.parse("2026-12-18T09:00:00Z")
        val first = BillingInvoiceContest(
            invoiceId = december.id, messageSentOn = LocalDate.of(2026, 12, 17), contestedAt = at, contestedBy = curatorId,
            liftedAt = at.plusSeconds(60), liftedBy = other, answer = "Montant vérifié",
        )
        val ofNovember = BillingInvoiceContest(
            invoiceId = november.id, messageSentOn = LocalDate.of(2026, 12, 31), contestedAt = at.plusSeconds(90), contestedBy = gone,
        )
        val second = BillingInvoiceContest(
            invoiceId = december.id, messageSentOn = LocalDate.of(2027, 1, 11), contestedAt = now, contestedBy = other,
        )
        every {
            contestRepository.findByInvoiceIdInOrderByContestedAtAscIdAsc(listOf(december.id, november.id, october.id))
        } returns listOf(first, ofNovember, second)
        every { userRepository.findAllById(setOf(curatorId, other, gone)) } returns
            listOf(curator(curatorId, "c1@example.com"), curator(other, "c2@example.com"))

        val list = service().list(associationId)

        val (lifted, inForce) = list[0].contests
        assertEquals(LocalDate.of(2026, 12, 17), lifted.messageSentOn)
        assertEquals(at, lifted.contestedAt)
        assertEquals("c1@example.com", lifted.contestedByEmail)
        assertEquals(at.plusSeconds(60), lifted.liftedAt)
        assertEquals("c2@example.com", lifted.liftedByEmail)
        assertEquals("Montant vérifié", lifted.answer)
        assertEquals(LocalDate.of(2026, 12, 30), lifted.acknowledgeBy)
        assertEquals(LocalDate.of(2027, 2, 17), lifted.answerBy)
        assertEquals("c2@example.com", inForce.contestedByEmail)
        assertEquals(listOf(null, null, null), listOf(inForce.liftedAt, inForce.liftedByEmail, inForce.answer))
        assertEquals(null, list[1].contests.single().contestedByEmail)
        assertEquals(LocalDate.of(2027, 2, 28), list[1].contests.single().answerBy)
        assertTrue(list[2].contests.isEmpty())
        verify(exactly = 1) { contestRepository.findByInvoiceIdInOrderByContestedAtAscIdAsc(any()) }
        verify(exactly = 1) { userRepository.findAllById(any()) }
    }

    @Test
    fun `contest - a message sent today in Paris is accepted, tomorrow is refused before any change`() {
        val invoice = invoice()
        lastDebit(invoice, null)
        // 11/01/2027 at 23:30 UTC is 12/01 in Paris.
        val lateEvening = Instant.parse("2027-01-11T23:30:00Z")
        every { contestStore.contest(associationId, invoice.id, curatorId, LocalDate.of(2027, 1, 12), lateEvening) } returns
            BillingContested(invoice, debitAlreadySent = false)

        val ex = assertThrows<BillingContestUnprocessableException> {
            service(lateEvening).contest(associationId, invoice.id, LocalDate.of(2027, 1, 13), curatorId)
        }
        assertEquals(BillingContestErrorCode.BILLING_CONTEST_MESSAGE_IN_FUTURE, ex.code)
        verify(exactly = 0) { contestStore.contest(any(), any(), any(), any(), any()) }

        assertEquals(invoice.id, service(lateEvening).contest(associationId, invoice.id, LocalDate.of(2027, 1, 12), curatorId).invoice.id)
    }

    @Test
    fun `lift - the answer is stored trimmed, blank or too long refused before any change`() {
        val invoice = invoice(BillingInvoiceStatus.SENT)
        lastDebit(invoice, null)
        listOf("", "  \n ", "x".repeat(501)).forEach { answer ->
            assertThrows<UnprocessableEntityException> { service().lift(associationId, invoice.id, answer, curatorId) }
        }
        verify(exactly = 0) { contestStore.lift(any(), any(), any(), any(), any(), any()) }

        val stored = slot<String>()
        every { contestStore.lift(associationId, invoice.id, curatorId, capture(stored), any(), any()) } returns
            BillingContestLifted(invoice, tooLate = false)
        service().lift(associationId, invoice.id, "  Montant vérifié ", curatorId)
        assertEquals("Montant vérifié", stored.captured)
        service().lift(associationId, invoice.id, " " + "x".repeat(500), curatorId)
        assertEquals(500, stored.captured.length)
    }

    @Test
    fun `lift too late - alert with the debit date and the new presentation, lift in time - no alert`() {
        val invoice = invoice(BillingInvoiceStatus.NOTICE_DUE)
        lastDebit(invoice, null)
        every { contestStore.lift(associationId, invoice.id, curatorId, "Réponse", LocalDate.of(2027, 1, 11), now) } returns
            BillingContestLifted(invoice, tooLate = true)

        service().lift(associationId, invoice.id, "Réponse", curatorId)

        val detail = slot<String>()
        verify {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED,
                match { it.contains("contestation levée trop tard") && it.contains("15/01/2027") },
                capture(detail),
            )
        }
        assertTrue(detail.captured.contains("15/01/2027"))
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))
        assertFalse(detail.captured.contains("virement ou"))

        every { contestStore.lift(associationId, invoice.id, any(), any(), any(), any()) } returns BillingContestLifted(invoice, tooLate = false)
        service().lift(associationId, invoice.id, "Réponse", curatorId)
        verify(exactly = 1) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `contested with a scheduled debit - canceled at Qonto, collection canceled - debit CANCELED, SENT again`() {
        val invoice = invoice()
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)
        lastDebit(invoice, debit)
        every { gateway.cancelDirectDebitSubscription("token", "qs-1") } returns mockk()
        every { gateway.listDirectDebitCollections("token", "qs-1", 1) } returns collections("canceled")
        every { debitStore.cancelForContest(debit.id, now) } returns true

        assertTrue(service().cancelContested(invoice, pass))

        verify { debitStore.cancelForContest(debit.id, now) }
    }

    @Test
    fun `cancellation refused after an answer lost - the canceled collection decides`() {
        val invoice = invoice()
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)
        lastDebit(invoice, debit)
        every { gateway.cancelDirectDebitSubscription("token", "qs-1") } throws QontoRequestRefusedException("POST", 422, "subscription_not_cancelable")
        every { gateway.listDirectDebitCollections("token", "qs-1", 1) } returns collections("canceled")
        every { debitStore.cancelForContest(debit.id, now) } returns true

        assertTrue(service().cancelContested(invoice, pass))
    }

    @Test
    fun `collection already left for the bank - alerted, debit kept`() {
        val invoice = invoice()
        val debit = debit(invoice, BillingDebitStatus.SCHEDULED)
        lastDebit(invoice, debit)
        every { gateway.cancelDirectDebitSubscription("token", "qs-1") } returns mockk()
        every { gateway.listDirectDebitCollections("token", "qs-1", 1) } returns collections("pending")

        assertFalse(service().cancelContested(invoice, pass))

        verify(exactly = 0) { debitStore.cancelForContest(any(), any()) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, match { it.contains("15/01/2027") }, any()) }
    }

    @Test
    fun `collected or being created - nothing to cancel, Qonto not called`() {
        listOf(BillingDebitStatus.COLLECTED, BillingDebitStatus.REQUESTED).forEach { status ->
            val invoice = invoice()
            lastDebit(invoice, debit(invoice, status))

            assertFalse(service().cancelContested(invoice, pass))
        }
        verify(exactly = 0) { gateway.cancelDirectDebitSubscription(any(), any()) }
    }
}
