package org.commonlink.repository

import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * The schema of billing sprint F6 (V120, and V123 for the `RETRY` notice) on a real PostgreSQL: the new invoice columns
 * round-trip, the new CHECKs and the notices' UNIQUE refuse what they must, a `RETRY` without a debit round-trips, and the F6 selection queries (transfer re-read, unmark, contested debits,
 * invoices announced on a date, notices to send, contested invoices never debited nor reminded) take what they must.
 * Rows deleted after each test (container shared with the other [RealPostgresTest] classes).
 */
class BillingRetriesSchemaPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var invoiceRepository: BillingInvoiceRepository
    @Autowired private lateinit var debitRepository: BillingDebitRepository
    @Autowired private lateinit var noticeRepository: BillingInvoiceNoticeRepository
    @Autowired private lateinit var mandateRepository: DirectDebitMandateRepository
    @Autowired private lateinit var transactions: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate

    private val sentAt = Instant.parse("2027-01-01T01:00:00Z")
    private val collectionDate = LocalDate.of(2027, 1, 15)
    private lateinit var associationId: UUID
    private lateinit var userId: UUID
    private lateinit var mandateId: UUID

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM billing_invoice_notices")
        jdbc.update("DELETE FROM billing_debits")
        jdbc.update("DELETE FROM billing_invoices")
        jdbc.update("DELETE FROM direct_debit_mandates WHERE association_id IN (SELECT id FROM association_profiles WHERE identifier = 'F6PG-SCHEMA')")
        jdbc.update("DELETE FROM association_profiles WHERE identifier = 'F6PG-SCHEMA'")
        jdbc.update("DELETE FROM users WHERE email LIKE 'f6pg-schema-%@example.com'")
    }

    private fun association() {
        val user = userRepository.save(TestFixtures.associationUser(email = "f6pg-schema-${UUID.randomUUID()}@example.com"))
        val profile = associationProfileRepository.save(TestFixtures.associationProfile(user, identifier = "F6PG-SCHEMA"))
        associationId = profile.id!!
        userId = user.id!!
        mandateId = mandateRepository.save(
            DirectDebitMandate(
                associationId = associationId, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = "qm-${UUID.randomUUID()}",
                qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = sentAt.minusSeconds(864_000),
                requestedBy = userId, requestedByEmail = user.email, signerName = "A B", signerRole = "Président",
                authorised = true, requestedAt = sentAt, requestedIp = "127.0.0.1", createdAt = sentAt, updatedAt = sentAt,
            ),
        ).id!!
    }

    private fun invoice(month: YearMonth, status: BillingInvoiceStatus = BillingInvoiceStatus.SENT, init: BillingInvoice.() -> Unit = {}): BillingInvoice =
        invoiceRepository.saveAndFlush(
            BillingInvoice(
                id = UUID.randomUUID(), associationId = associationId, periodMonth = month,
                baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
                vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
                status = status, qontoInvoiceId = "qi-${UUID.randomUUID()}", qontoInvoiceNumber = "F-$month",
                issueDate = LocalDate.of(2027, 1, 1), dueDate = collectionDate, sentAt = sentAt,
                sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
                announcedSettlementDate = collectionDate, issuedAt = sentAt, createdAt = sentAt, updatedAt = sentAt,
            ).apply(init),
        )

    private fun debit(invoice: BillingInvoice, date: LocalDate = collectionDate): BillingDebit = debitRepository.saveAndFlush(
        BillingDebit(
            id = UUID.randomUUID(), invoiceId = invoice.id, mandateId = mandateId, collectionDate = date,
            amount = BigDecimal("96.00"), reference = invoice.qontoInvoiceNumber!!, requestedAt = sentAt, claimedAt = null,
            createdAt = sentAt, updatedAt = sentAt,
        ),
    )

    private fun notice(invoice: BillingInvoice, debit: BillingDebit?, kind: BillingInvoiceNoticeKind = BillingInvoiceNoticeKind.REFUSED, date: LocalDate? = null) =
        noticeRepository.saveAndFlush(
            BillingInvoiceNotice(
                id = UUID.randomUUID(), invoiceId = invoice.id, debitId = debit?.id, kind = kind, presentation = 2,
                collectionDate = date, createdAt = sentAt, updatedAt = sentAt,
            ),
        )

    @Test
    fun `new invoice columns round-trip - defaults then set values`() {
        association()
        val saved = invoice(YearMonth.of(2026, 12))
        val reloaded = invoiceRepository.findById(saved.id).get()
        assertEquals(1.toShort(), reloaded.presentation)
        assertNull(reloaded.noticeSentAt)
        assertNull(reloaded.transferReason)
        assertNull(reloaded.contestedAt)
        assertNull(reloaded.qontoCheckedAt)
        assertEquals(sentAt, reloaded.announcedAt())

        val noticeAt = Instant.parse("2027-01-20T10:00:00Z")
        reloaded.status = BillingInvoiceStatus.TRANSFER_DUE
        reloaded.presentation = 3
        reloaded.noticeSentAt = noticeAt
        reloaded.transferReason = BillingInvoiceTransferReason.POSTPONEMENT_FAILED
        reloaded.contestedAt = noticeAt
        reloaded.contestedBy = userId
        reloaded.qontoCheckedAt = noticeAt
        invoiceRepository.saveAndFlush(reloaded)

        val again = invoiceRepository.findById(saved.id).get()
        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, again.status)
        assertEquals(3.toShort(), again.presentation)
        assertEquals(noticeAt, again.announcedAt())
        assertEquals(BillingInvoiceTransferReason.POSTPONEMENT_FAILED, again.transferReason)
        assertEquals(userId, again.contestedBy)
        assertEquals(noticeAt, again.qontoCheckedAt)
    }

    @Test
    fun `V120 - CHECKs and the notice UNIQUE refuse what they must`() {
        association()
        val id = invoice(YearMonth.of(2026, 12)).id
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoices SET status = 'TRANSFER_DUE' WHERE id = ?", id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoices SET presentation = 4 WHERE id = ?", id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoices SET contested_at = now() WHERE id = ?", id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoices SET status = 'NOTICE_DUE', announced_settlement = 'TRANSFER' WHERE id = ?", id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoices SET transfer_reason = 'SOMETHING' WHERE id = ?", id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoices SET status = 'SETTLEMENT_FAILED', settlement_problem = 'UNKNOWN' WHERE id = ?", id)
        }
        // Accepted: the new values (CONTEST_LIFTED_TOO_LATE, added by V120, is withdrawn by V123: see below).
        jdbc.update("UPDATE billing_invoices SET status = 'SETTLEMENT_FAILED', settlement_problem = 'DEBIT_REVERSED' WHERE id = ?", id)
        jdbc.update("UPDATE billing_invoices SET status = 'NOTICE_DUE', settlement_problem = NULL, presentation = 2 WHERE id = ?", id)

        val invoice = invoiceRepository.findById(id).get()
        val debit = debit(invoice)
        notice(invoice, debit)
        assertThrows<DataIntegrityViolationException> { notice(invoice, debit, BillingInvoiceNoticeKind.POSTPONED) }
        val other = debit(invoice, collectionDate.plusDays(14))
        assertThrows<DataIntegrityViolationException> {
            notice(invoice, other, BillingInvoiceNoticeKind.TRANSFER, collectionDate)
        }
        val undated = notice(invoice, other)
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoice_notices SET sent_at = now() WHERE id = ?", undated.id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoice_notices SET collection_date = ?, sent_at = now(), canceled_at = now() WHERE id = ?", collectionDate, undated.id)
        }
    }

    @Test
    fun `V123 - RETRY notices without a debit round-trip, debit UNIQUE kept, settlement problems reduced to the Kotlin enum`() {
        association()
        val invoice = invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.NOTICE_DUE)

        // Two RETRY notices without a debit on one invoice: both accepted (several NULLs pass the UNIQUE), read back null.
        val first = notice(invoice, null, BillingInvoiceNoticeKind.RETRY)
        val second = notice(invoice, null, BillingInvoiceNoticeKind.RETRY)
        listOf(first, second).forEach {
            val reloaded = noticeRepository.findById(it.id).get()
            assertEquals(BillingInvoiceNoticeKind.RETRY, reloaded.kind)
            assertNull(reloaded.debitId)
        }
        // A RETRY on a debit: still one notice per debit.
        val debit = debit(invoice)
        assertEquals(debit.id, noticeRepository.findById(notice(invoice, debit, BillingInvoiceNoticeKind.RETRY).id).get().debitId)
        assertThrows<DataIntegrityViolationException> { notice(invoice, debit, BillingInvoiceNoticeKind.REFUSED) }
        // A sent RETRY needs its date, like the other presentation notices.
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoice_notices SET sent_at = now() WHERE id = ?", first.id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE billing_invoice_notices SET kind = 'OTHER' WHERE id = ?", first.id)
        }

        // The CHECK is exactly the Kotlin enum: every entry accepted, the withdrawn values refused.
        val id = invoice(YearMonth.of(2026, 11)).id
        BillingInvoiceSettlementProblem.entries.forEach {
            jdbc.update("UPDATE billing_invoices SET status = 'SETTLEMENT_FAILED', settlement_problem = ? WHERE id = ?", it.name, id)
        }
        listOf("TOO_LATE_TO_PRESENT", "DEBIT_REFUSED_BY_QONTO", "AMOUNT_MISMATCH", "DEBIT_FAILED", "CONTEST_LIFTED_TOO_LATE").forEach { withdrawn ->
            assertThrows<DataIntegrityViolationException> {
                jdbc.update("UPDATE billing_invoices SET settlement_problem = ? WHERE id = ?", withdrawn, id)
            }
        }
        assertEquals(
            listOf("chk_billing_invoice_notices_kind"),
            jdbc.queryForList(
                "SELECT conname FROM pg_constraint WHERE conrelid = 'billing_invoice_notices'::regclass AND conname LIKE '%kind%'",
                String::class.java,
            ),
        )
    }

    @Test
    fun `F6 queries - transfer re-read, unmark, contested, announced on a date, contested never debited nor reminded`() {
        association()
        val cutoff = Instant.parse("2027-01-12T09:00:00Z")
        val sent = invoice(YearMonth.of(2026, 10))
        val checkedRecently = invoice(YearMonth.of(2026, 11), BillingInvoiceStatus.TRANSFER_DUE) {
            transferReason = BillingInvoiceTransferReason.POSTPONEMENT_FAILED
            qontoCheckedAt = cutoff.plusSeconds(60)
        }
        val reversedMarked = invoice(YearMonth.of(2026, 9), BillingInvoiceStatus.NOTICE_DUE) { qontoMarkedPaidAt = sentAt }
        val paid = invoice(YearMonth.of(2026, 8), BillingInvoiceStatus.PAID) { paidAt = sentAt; qontoMarkedPaidAt = sentAt }
        val contested = invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.DEBITING) { contestedAt = sentAt; contestedBy = userId }
        val contestedSent = invoice(YearMonth.of(2026, 7)) { contestedAt = sentAt; contestedBy = userId }

        assertEquals(setOf(sent.id, contested.id, contestedSent.id), invoiceRepository.findToCheckAtQonto(cutoff).map { it.id }.toSet())
        assertEquals(listOf(reversedMarked.id), invoiceRepository.findToUnmarkPaid().map { it.id })
        assertEquals(listOf(contested.id), invoiceRepository.findContestedDebiting().map { it.id })
        assertEquals(setOf(contested.id, contestedSent.id), invoiceRepository.findAnnouncedOn(associationId, collectionDate, sent.id).map { it.id }.toSet())
        assertEquals(listOf(sent.id), invoiceRepository.findToDebit(collectionDate).map { it.id })
        assertEquals(listOf(sent.id), invoiceRepository.findToRemind(collectionDate, collectionDate).map { it.id })
        assertEquals(paid.id, invoiceRepository.findById(paid.id).get().id)

        // Notices: the one of a contested invoice waits; claim, then cancel.
        val pending = notice(sent, debit(sent))
        notice(contested, debit(contested))
        val now = Instant.parse("2027-01-20T10:00:00Z")
        assertEquals(listOf(pending.id), noticeRepository.findToSend(now).map { it.id })
        assertEquals(1, transactions.execute { noticeRepository.claim(pending.id, now, now.minusSeconds(600)) })
        assertEquals(0, transactions.execute { noticeRepository.claim(pending.id, now, now.minusSeconds(600)) })
        assertEquals(emptyList<UUID>(), noticeRepository.findToSend(now.minusSeconds(60)).map { it.id })
        assertEquals(1, transactions.execute { noticeRepository.cancelPending(sent.id, now) })
        assertEquals(emptyList<UUID>(), noticeRepository.findToSend(now.plusSeconds(3600)).map { it.id })
        assertEquals(checkedRecently.id, invoiceRepository.findById(checkedRecently.id).get().id)
    }
}
