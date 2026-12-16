package org.commonlink.repository

import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.BillingSuspensionLiftCause
import org.commonlink.exception.BillingSuspensionConflictException
import org.commonlink.exception.BillingSuspensionErrorCode
import org.commonlink.service.BillingSuspensionStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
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
 * The schema of the suspension for non-payment (billing sprint part 2, point 4, V124) on a real PostgreSQL, Flyway from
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
    @Autowired private lateinit var transactions: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate

    private val at = Instant.parse("2027-02-01T09:00:00Z")
    private lateinit var associationId: UUID
    private lateinit var curatorId: UUID

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM billing_suspensions")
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
        BillingSuspension(associationId = associationId, suspendedAt = at, suspendedBy = curatorId, reason = "Impayé").apply {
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

        val suspended = store.suspend(associationId, curatorId, "Facture de décembre impayée", at)
        assertEquals(suspended.id, suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId)?.id)
        assertEquals(
            BillingSuspensionErrorCode.BILLING_ALREADY_SUSPENDED,
            assertThrows<BillingSuspensionConflictException> { store.suspend(associationId, curatorId, "encore", at) }.code,
        )

        store.liftManually(associationId, curatorId, "Échéancier accepté", at.plusSeconds(60))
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
        val suspended = store.suspend(associationId, curatorId, "Impayé", at)

        assertNull(store.liftAutomatically(associationId, at.plusSeconds(60)))

        jdbc.update("UPDATE billing_invoices SET contested_at = now(), contested_by = ? WHERE id = ?", curatorId, invoice.id)
        assertEquals(suspended.id, store.liftAutomatically(associationId, at.plusSeconds(120))?.id)
        val lifted = suspensionRepository.findById(suspended.id).get()
        assertEquals(BillingSuspensionLiftCause.AUTOMATIC, lifted.liftCause)
        assertNull(lifted.liftedBy)
        assertNull(lifted.liftReason)
    }
}
