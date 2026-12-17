package org.commonlink.repository

import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceContest
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.BillingSuspensionLiftCause
import org.commonlink.entity.BillingSuspensionNotice
import org.commonlink.entity.BillingSuspensionNoticeKind
import org.commonlink.exception.BillingSuspensionConflictException
import org.commonlink.exception.BillingSuspensionErrorCode
import org.commonlink.service.BillingSuspensionNoticeStore
import org.commonlink.service.BillingSuspensionStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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
 * The schema of the suspension for non-payment (billing sprint part 2, point 4, V124, and V125: formal notice date and
 * the suspension e-mails' table, its CHECKs, UNIQUE and native UPDATEs; and the other table of V125, the history of the
 * invoice contestations: round-trip, CHECK, one in force per invoice, order) on a real PostgreSQL, Flyway from
 * V1 and `ddl-auto: validate`: the suspension and the new invoice column round-trip, the CHECKs refuse an unknown lift
 * cause and an incoherent lifting, the partial unique index allows one suspension in force per association (a new one
 * once it is lifted), the repository reads take what they must, and [BillingSuspensionStore] suspends and lifts with the
 * real SQL (a duplicate refused with `BILLING_ALREADY_SUSPENDED`). Rows deleted after each test (container shared with
 * the other [RealPostgresTest] classes; the compliance journal is append-only and keeps its entries).
 */
class BillingSuspensionSchemaPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var invoiceRepository: BillingInvoiceRepository
    @Autowired private lateinit var suspensionRepository: BillingSuspensionRepository
    @Autowired private lateinit var store: BillingSuspensionStore
    @Autowired private lateinit var noticeRepository: BillingSuspensionNoticeRepository
    @Autowired private lateinit var noticeStore: BillingSuspensionNoticeStore
    @Autowired private lateinit var contestRepository: BillingInvoiceContestRepository
    @Autowired private lateinit var transactions: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate

    private val at = Instant.parse("2027-02-01T09:00:00Z")
    private val noticeOn = LocalDate.of(2027, 1, 12)
    private lateinit var associationId: UUID
    private lateinit var curatorId: UUID

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM billing_suspension_notices")
        jdbc.update("DELETE FROM billing_suspensions")
        jdbc.update("DELETE FROM billing_invoice_contests")
        jdbc.update("DELETE FROM billing_invoices WHERE association_id IN (SELECT id FROM association_profiles WHERE identifier = 'F9PG-SCHEMA')")
        jdbc.update("DELETE FROM association_profiles WHERE identifier = 'F9PG-SCHEMA'")
        jdbc.update("DELETE FROM users WHERE email LIKE 'f9pg-schema-%@example.com'")
    }

    private fun association() {
        val user = userRepository.save(TestFixtures.associationUser(email = "f9pg-schema-${UUID.randomUUID()}@example.com"))
        associationId = associationProfileRepository.save(TestFixtures.associationProfile(user, identifier = "F9PG-SCHEMA")).id!!
        curatorId = user.id!!
    }

    private fun suspension(liftedAt: Instant? = null, cause: BillingSuspensionLiftCause? = null) = suspensionRepository.saveAndFlush(
        BillingSuspension(
            associationId = associationId, suspendedAt = at, suspendedBy = curatorId, reason = "Impayé", formalNoticeSentOn = noticeOn,
        ).apply {
            this.liftedAt = liftedAt
            this.liftCause = cause
            if (cause == BillingSuspensionLiftCause.MANUAL) {
                liftedBy = curatorId
                liftReason = "Échéancier"
            }
        },
    )

    private fun transferDueInvoice(): BillingInvoice = invoiceRepository.saveAndFlush(
        BillingInvoice(
            id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
            baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
            vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
            status = BillingInvoiceStatus.TRANSFER_DUE, qontoInvoiceId = "qi-${UUID.randomUUID()}", qontoInvoiceNumber = "F-2027-001",
            issueDate = LocalDate.of(2027, 1, 1), dueDate = LocalDate.of(2027, 1, 15), sentAt = at.minusSeconds(2_592_000),
            sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
            announcedSettlementDate = LocalDate.of(2027, 1, 15), issuedAt = at.minusSeconds(2_592_000),
            transferReason = BillingInvoiceTransferReason.POSTPONEMENT_FAILED, toPayByTransferSince = at.minusSeconds(864_000),
            createdAt = at.minusSeconds(2_592_000), updatedAt = at,
        ),
    )

    @Test
    fun `round-trip - a suspension in force, then lifted by hand, and the invoice's to_pay_by_transfer_since`() {
        association()
        val saved = suspension()
        val reloaded = suspensionRepository.findById(saved.id).get()
        assertEquals(associationId, reloaded.associationId)
        assertEquals(at, reloaded.suspendedAt)
        assertEquals(curatorId, reloaded.suspendedBy)
        assertEquals("Impayé", reloaded.reason)
        assertEquals(noticeOn, reloaded.formalNoticeSentOn)
        assertNull(reloaded.liftedAt)
        assertNull(reloaded.liftCause)

        reloaded.liftedAt = at.plusSeconds(3600)
        reloaded.liftCause = BillingSuspensionLiftCause.MANUAL
        reloaded.liftedBy = curatorId
        reloaded.liftReason = "Échéancier"
        suspensionRepository.saveAndFlush(reloaded)
        val lifted = suspensionRepository.findById(saved.id).get()
        assertEquals(BillingSuspensionLiftCause.MANUAL, lifted.liftCause)
        assertEquals("Échéancier", lifted.liftReason)

        val invoice = transferDueInvoice()
        assertEquals(at.minusSeconds(864_000), invoiceRepository.findById(invoice.id).get().toPayByTransferSince)
        jdbc.update("UPDATE billing_invoices SET to_pay_by_transfer_since = NULL WHERE id = ?", invoice.id)
        assertNull(invoiceRepository.findById(invoice.id).get().toPayByTransferSince)
    }

    @Test
    fun `V124 - the CHECKs refuse an unknown cause and an incoherent lifting`() {
        association()
        val id = suspension().id
        listOf(
            "UPDATE billing_suspensions SET lifted_at = now(), lift_cause = 'OTHER' WHERE id = ?",
            "UPDATE billing_suspensions SET lifted_at = now() WHERE id = ?",
            "UPDATE billing_suspensions SET lift_cause = 'AUTOMATIC' WHERE id = ?",
            "UPDATE billing_suspensions SET lifted_at = now(), lift_cause = 'MANUAL' WHERE id = ?",
            "UPDATE billing_suspensions SET lifted_at = now(), lift_cause = 'AUTOMATIC', lift_reason = 'x' WHERE id = ?",
            "UPDATE billing_suspensions SET lift_reason = 'x' WHERE id = ?",
        ).forEach { sql -> assertThrows<DataIntegrityViolationException>(sql) { jdbc.update(sql, id) } }

        jdbc.update("UPDATE billing_suspensions SET lifted_at = now(), lift_cause = 'AUTOMATIC' WHERE id = ?", id)
        assertEquals(BillingSuspensionLiftCause.AUTOMATIC, suspensionRepository.findById(id).get().liftCause)
    }

    @Test
    fun `V124 - one suspension in force per association, a new one allowed once it is lifted, and the reads take it`() {
        association()
        val first = suspension()
        assertThrows<DataIntegrityViolationException> { suspension() }

        assertEquals(first.id, suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId)?.id)
        assertEquals(listOf(associationId), suspensionRepository.findAssociationIdsInForce())
        assertEquals(first.id, transactions.execute { suspensionRepository.findInForceForUpdate(associationId)?.id })

        jdbc.update("UPDATE billing_suspensions SET lifted_at = now(), lift_cause = 'AUTOMATIC' WHERE id = ?", first.id)
        assertNull(suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId))
        assertTrue(suspensionRepository.findAssociationIdsInForce().isEmpty())
        assertNull(transactions.execute { suspensionRepository.findInForceForUpdate(associationId) })

        val second = suspension()
        assertEquals(second.id, suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId)?.id)
    }

    @Test
    fun `store - suspends on an invoice to pay by transfer, refuses a second one, lifts by hand then refuses a second lifting`() {
        association()
        transferDueInvoice()

        val suspended = store.suspend(associationId, curatorId, "Facture de décembre impayée", noticeOn, at)
        assertEquals(suspended.id, suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId)?.id)
        assertEquals(
            BillingSuspensionErrorCode.BILLING_ALREADY_SUSPENDED,
            assertThrows<BillingSuspensionConflictException> { store.suspend(associationId, curatorId, "encore", noticeOn, at) }.code,
        )

        val queued = noticeRepository.findBySuspensionIdAndKind(suspended.id, BillingSuspensionNoticeKind.SUSPENDED)!!
        assertEquals(at, queued.createdAt)
        assertNull(queued.sentAt)
        assertNull(noticeRepository.findBySuspensionIdAndKind(suspended.id, BillingSuspensionNoticeKind.LIFTED))

        store.liftManually(associationId, curatorId, "Échéancier accepté", at.plusSeconds(60))
        assertEquals(
            listOf(BillingSuspensionNoticeKind.SUSPENDED, BillingSuspensionNoticeKind.LIFTED),
            noticeRepository.findToSend(at.plusSeconds(120)).map { it.kind },
        )
        val lifted = suspensionRepository.findById(suspended.id).get()
        assertEquals(BillingSuspensionLiftCause.MANUAL, lifted.liftCause)
        assertEquals(curatorId, lifted.liftedBy)
        assertEquals(
            BillingSuspensionErrorCode.BILLING_NOT_SUSPENDED,
            assertThrows<BillingSuspensionConflictException> { store.liftManually(associationId, curatorId, "encore", at) }.code,
        )
        assertEquals(
            1,
            jdbc.queryForObject(
                "SELECT count(*) FROM compliance_audit_log WHERE event_type = 'BILLING_SUSPENSION_DECIDED' AND subject_id = ?",
                Int::class.java, associationId,
            ),
        )
    }

    @Test
    fun `store - the automatic lifting waits while an invoice is to pay by transfer, then lifts once it is contested`() {
        association()
        val invoice = transferDueInvoice()
        val suspended = store.suspend(associationId, curatorId, "Impayé", noticeOn, at)

        assertNull(store.liftAutomatically(associationId, at.plusSeconds(60)))

        jdbc.update("UPDATE billing_invoices SET contested_at = now(), contested_by = ? WHERE id = ?", curatorId, invoice.id)
        assertEquals(suspended.id, store.liftAutomatically(associationId, at.plusSeconds(120))?.id)
        val lifted = suspensionRepository.findById(suspended.id).get()
        assertEquals(BillingSuspensionLiftCause.AUTOMATIC, lifted.liftCause)
        assertNull(lifted.liftedBy)
        assertNull(lifted.liftReason)
        assertEquals(at.plusSeconds(120), noticeRepository.findBySuspensionIdAndKind(suspended.id, BillingSuspensionNoticeKind.LIFTED)?.createdAt)
    }

    @Test
    fun `V125 - formal_notice_sent_on is mandatory`() {
        association()
        val id = suspension().id
        assertThrows<DataIntegrityViolationException> { jdbc.update("UPDATE billing_suspensions SET formal_notice_sent_on = NULL WHERE id = ?", id) }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update(
                "INSERT INTO billing_suspensions (id, association_id, suspended_at, suspended_by, reason, lifted_at, lift_cause) " +
                    "VALUES (?, ?, now(), ?, 'x', now(), 'AUTOMATIC')",
                UUID.randomUUID(), associationId, curatorId,
            )
        }
    }

    private fun contest(invoiceId: UUID, contestedAt: Instant) = contestRepository.saveAndFlush(
        BillingInvoiceContest(
            invoiceId = invoiceId, messageSentOn = LocalDate.of(2027, 1, 30), contestedAt = contestedAt, contestedBy = curatorId,
        ),
    )

    @Test
    fun `V125 - a contestation round-trips, one in force per invoice, a new one once lifted, listed oldest first`() {
        association()
        val invoice = transferDueInvoice()
        // Saved first but more recent: the order is the contestation's, not the insertion's.
        val recent = contest(invoice.id, at.plusSeconds(3600))
        assertThrows<DataIntegrityViolationException> { contest(invoice.id, at) }
        assertEquals(recent.id, contestRepository.findFirstByInvoiceIdAndLiftedAtIsNull(invoice.id)?.id)

        recent.liftedAt = at.plusSeconds(7200)
        recent.liftedBy = curatorId
        recent.answer = "é".repeat(500)
        contestRepository.saveAndFlush(recent)
        assertNull(contestRepository.findFirstByInvoiceIdAndLiftedAtIsNull(invoice.id))
        val older = contest(invoice.id, at)

        val (first, second) = contestRepository.findByInvoiceIdInOrderByContestedAtAscIdAsc(listOf(invoice.id, UUID.randomUUID()))
        assertEquals(listOf(older.id, recent.id), listOf(first.id, second.id))
        assertEquals(invoice.id, first.invoiceId)
        assertEquals(LocalDate.of(2027, 1, 30), first.messageSentOn)
        assertEquals(at, first.contestedAt)
        assertEquals(curatorId, first.contestedBy)
        assertEquals(listOf(null, null, null), listOf(first.liftedAt, first.liftedBy, first.answer))
        assertEquals(at.plusSeconds(7200), second.liftedAt)
        assertEquals(curatorId, second.liftedBy)
        assertEquals("é".repeat(500), second.answer)
    }

    @Test
    fun `V125 - the CHECK refuses a partial lifting, the columns and keys what they must`() {
        association()
        val id = contest(transferDueInvoice().id, at).id
        listOf(
            "lifted_at = now()",
            "answer = 'x'",
            "lifted_by = contested_by",
            "lifted_at = now(), lifted_by = contested_by",
            "lifted_at = now(), answer = 'x'",
            "lifted_by = contested_by, answer = 'x'",
            "message_sent_on = NULL",
            "contested_by = NULL",
            "contested_by = gen_random_uuid()",
            "invoice_id = gen_random_uuid()",
            "lifted_at = now(), lifted_by = contested_by, answer = repeat('x', 501)",
        ).forEach { set ->
            assertThrows<DataIntegrityViolationException>(set) { jdbc.update("UPDATE billing_invoice_contests SET $set WHERE id = ?", id) }
        }
        assertEquals(1, jdbc.update("UPDATE billing_invoice_contests SET lifted_at = now(), lifted_by = contested_by, answer = 'x' WHERE id = ?", id))
    }

    private fun notice(suspensionId: UUID, kind: BillingSuspensionNoticeKind, createdAt: Instant = at) =
        noticeRepository.saveAndFlush(
            BillingSuspensionNotice(suspensionId = suspensionId, kind = kind, createdAt = createdAt, updatedAt = createdAt),
        )

    @Test
    fun `V125 - a notice round-trips, one per suspension and kind, the CHECKs refuse an unknown kind and a notice both sent and canceled`() {
        association()
        val suspensionId = suspension().id
        val saved = notice(suspensionId, BillingSuspensionNoticeKind.SUSPENDED)
        jdbc.update("UPDATE billing_suspension_notices SET claimed_at = ?::timestamptz, canceled_at = ?::timestamptz WHERE id = ?",
            "2027-02-01T09:05:00Z", "2027-02-01T09:06:00Z", saved.id)
        val reloaded = noticeRepository.findBySuspensionIdAndKind(suspensionId, BillingSuspensionNoticeKind.SUSPENDED)!!
        assertEquals(saved.id, reloaded.id)
        assertEquals(at, reloaded.createdAt)
        assertEquals(at, reloaded.updatedAt)
        assertEquals(Instant.parse("2027-02-01T09:05:00Z"), reloaded.claimedAt)
        assertEquals(Instant.parse("2027-02-01T09:06:00Z"), reloaded.canceledAt)
        assertNull(reloaded.sentAt)

        assertThrows<DataIntegrityViolationException> { notice(suspensionId, BillingSuspensionNoticeKind.SUSPENDED) }
        assertThrows<DataIntegrityViolationException> { notice(UUID.randomUUID(), BillingSuspensionNoticeKind.SUSPENDED) }
        assertThrows<DataIntegrityViolationException> { jdbc.update("UPDATE billing_suspension_notices SET sent_at = now() WHERE id = ?", saved.id) }
        assertThrows<DataIntegrityViolationException> { jdbc.update("UPDATE billing_suspension_notices SET kind = 'OTHER' WHERE id = ?", saved.id) }
    }

    @Test
    fun `V125 - notices to send - oldest first, one lease at a time, released, then closed once as sent or canceled`() {
        association()
        val suspensionId = suspension().id
        val lifted = notice(suspensionId, BillingSuspensionNoticeKind.LIFTED, at.plusSeconds(60))
        val suspended = notice(suspensionId, BillingSuspensionNoticeKind.SUSPENDED)
        val now = at.plusSeconds(600)
        val cutoff = now.minusSeconds(600)
        assertEquals(listOf(suspended.id, lifted.id), noticeRepository.findToSend(cutoff).map { it.id })

        assertTrue(noticeStore.claim(suspended.id, now, cutoff))
        assertFalse(noticeStore.claim(suspended.id, now, cutoff))
        assertEquals(listOf(lifted.id), noticeRepository.findToSend(cutoff).map { it.id })
        // The lease of an instance that stopped ends on its own; a released one is free at once.
        assertEquals(listOf(suspended.id, lifted.id), noticeRepository.findToSend(now.plusSeconds(1)).map { it.id })
        noticeStore.release(suspended.id, now)
        assertTrue(noticeStore.claim(suspended.id, now, cutoff))

        assertTrue(noticeStore.markSent(suspended.id, now))
        assertFalse(noticeStore.markSent(suspended.id, now))
        assertFalse(noticeStore.cancel(suspended.id, now))
        assertFalse(noticeStore.claim(suspended.id, now, now.plusSeconds(1)))
        assertTrue(noticeStore.cancel(lifted.id, now))
        assertFalse(noticeStore.markSent(lifted.id, now))
        assertTrue(noticeRepository.findToSend(now.plusSeconds(1)).isEmpty())
        assertEquals(now, noticeRepository.findById(suspended.id).get().sentAt)
        assertNull(noticeRepository.findById(suspended.id).get().claimedAt)
        assertEquals(now, noticeRepository.findById(lifted.id).get().canceledAt)
    }
}
