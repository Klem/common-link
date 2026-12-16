package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.BillingSuspensionLiftCause
import org.commonlink.entity.ComplianceAuditLog
import org.commonlink.entity.ComplianceAuditSubjectType
import org.commonlink.exception.BillingSuspensionConflictException
import org.commonlink.exception.BillingSuspensionErrorCode
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.dao.DataIntegrityViolationException
import java.math.BigDecimal
import java.time.Instant
import java.time.YearMonth
import java.util.UUID

/**
 * [BillingSuspensionStore] (billing sprint part 2, point 4, F9), every collaborator mocked: the conditions of a
 * suspension (association known, none in force, an invoice « à régler par virement », the unique index lost to a
 * concurrent suspension), the manual and the automatic lifting, and the compliance journal entry of each change (event,
 * subject, actor, payload). The SQL, the CHECKs and the unique index are proved on a real PostgreSQL by
 * [org.commonlink.repository.BillingSuspensionSchemaPostgresTest].
 */
class BillingSuspensionStoreTest {

    private val suspensionRepository = mockk<BillingSuspensionRepository>()
    private val profileRepository = mockk<AssociationProfileRepository> { every { existsById(any()) } returns true }
    private val transferDueReader = mockk<BillingTransferDueReader>()
    private val auditLog = mockk<ComplianceAuditLogService>()
    private val store = BillingSuspensionStore(suspensionRepository, profileRepository, transferDueReader, auditLog)

    private val associationId = UUID.randomUUID()
    private val curatorId = UUID.randomUUID()
    private val now = Instant.parse("2027-02-01T09:00:00Z")
    private val transferDueSince = Instant.parse("2027-01-12T08:00:00Z")

    private val payload = slot<Any>()

    init {
        every { auditLog.append(any(), any(), capture(payload), any(), any()) } returns mockk<ComplianceAuditLog>()
    }

    private fun transferDueInvoice() = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 11),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
        status = BillingInvoiceStatus.TRANSFER_DUE, qontoInvoiceNumber = "F-2026-011",
        transferReason = BillingInvoiceTransferReason.POSTPONEMENT_FAILED, toPayByTransferSince = transferDueSince,
        createdAt = now, updatedAt = now,
    )

    private fun inForce() = BillingSuspension(associationId = associationId, suspendedAt = now, suspendedBy = curatorId, reason = "Impayé")

    @Test
    fun `suspend - writes the suspension, then journals the curator, the reason and the invoices due`() {
        val invoice = transferDueInvoice()
        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns null
        every { transferDueReader.invoicesToPayByTransfer(associationId) } returns listOf(invoice)
        val saved = slot<BillingSuspension>()
        every { suspensionRepository.saveAndFlush(capture(saved)) } answers { saved.captured }

        val suspension = store.suspend(associationId, curatorId, "Facture de novembre impayée", now)

        assertSame(saved.captured, suspension)
        assertEquals(associationId, suspension.associationId)
        assertEquals(now, suspension.suspendedAt)
        assertEquals(curatorId, suspension.suspendedBy)
        assertEquals("Facture de novembre impayée", suspension.reason)
        assertNull(suspension.liftedAt)
        verify {
            auditLog.append(
                ComplianceAuditLogService.BILLING_SUSPENSION_DECIDED, ComplianceAuditSubjectType.ASSOCIATION, any(), associationId, curatorId,
            )
        }
        assertEquals(
            mapOf(
                "suspensionId" to suspension.id.toString(),
                "reason" to "Facture de novembre impayée",
                "invoices" to listOf(
                    mapOf("id" to invoice.id.toString(), "number" to "F-2026-011", "toPayByTransferSince" to transferDueSince.toString()),
                ),
            ),
            payload.captured,
        )
    }

    @Test
    fun `suspend - 409 BILLING_NOTHING_TO_PAY_BY_TRANSFER when no invoice is to pay by transfer, nothing written`() {
        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns null
        every { transferDueReader.invoicesToPayByTransfer(associationId) } returns emptyList()

        val ex = assertThrows<BillingSuspensionConflictException> { store.suspend(associationId, curatorId, "motif", now) }

        assertEquals(BillingSuspensionErrorCode.BILLING_NOTHING_TO_PAY_BY_TRANSFER, ex.code)
        verify(exactly = 0) { suspensionRepository.saveAndFlush(any()) }
        verify(exactly = 0) { auditLog.append(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `suspend - 409 BILLING_ALREADY_SUSPENDED when one is in force, or when a concurrent one wins the unique index`() {
        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns inForce()
        assertEquals(
            BillingSuspensionErrorCode.BILLING_ALREADY_SUSPENDED,
            assertThrows<BillingSuspensionConflictException> { store.suspend(associationId, curatorId, "motif", now) }.code,
        )

        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns null
        every { transferDueReader.invoicesToPayByTransfer(associationId) } returns listOf(transferDueInvoice())
        every { suspensionRepository.saveAndFlush(any<BillingSuspension>()) } throws DataIntegrityViolationException("uq_billing_suspensions_active")
        assertEquals(
            BillingSuspensionErrorCode.BILLING_ALREADY_SUSPENDED,
            assertThrows<BillingSuspensionConflictException> { store.suspend(associationId, curatorId, "motif", now) }.code,
        )
        verify(exactly = 0) { auditLog.append(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `suspend and lift - 404 for an unknown association`() {
        every { profileRepository.existsById(associationId) } returns false
        assertThrows<NotFoundException> { store.suspend(associationId, curatorId, "motif", now) }
        assertThrows<NotFoundException> { store.liftManually(associationId, curatorId, "motif", now) }
    }

    @Test
    fun `liftManually - lifts the suspension in force under its lock with the curator and the reason, journaled`() {
        val suspension = inForce()
        every { suspensionRepository.findInForceForUpdate(associationId) } returns suspension

        store.liftManually(associationId, curatorId, "Échéancier accepté", now)

        assertEquals(now, suspension.liftedAt)
        assertEquals(BillingSuspensionLiftCause.MANUAL, suspension.liftCause)
        assertEquals(curatorId, suspension.liftedBy)
        assertEquals("Échéancier accepté", suspension.liftReason)
        verify {
            auditLog.append(
                ComplianceAuditLogService.BILLING_SUSPENSION_LIFTED, ComplianceAuditSubjectType.ASSOCIATION, any(), associationId, curatorId,
            )
        }
        assertEquals(mapOf("suspensionId" to suspension.id.toString(), "cause" to "MANUAL", "reason" to "Échéancier accepté"), payload.captured)
    }

    @Test
    fun `liftManually - 409 BILLING_NOT_SUSPENDED when none is in force`() {
        every { suspensionRepository.findInForceForUpdate(associationId) } returns null
        val ex = assertThrows<BillingSuspensionConflictException> { store.liftManually(associationId, curatorId, "motif", now) }
        assertEquals(BillingSuspensionErrorCode.BILLING_NOT_SUSPENDED, ex.code)
        verify(exactly = 0) { auditLog.append(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `liftAutomatically - lifted without curator nor reason once nothing is to pay by transfer, journaled without actor`() {
        val suspension = inForce()
        every { suspensionRepository.findInForceForUpdate(associationId) } returns suspension
        every { transferDueReader.hasInvoiceToPayByTransfer(associationId) } returns false

        assertSame(suspension, store.liftAutomatically(associationId, now))

        assertEquals(now, suspension.liftedAt)
        assertEquals(BillingSuspensionLiftCause.AUTOMATIC, suspension.liftCause)
        assertNull(suspension.liftedBy)
        assertNull(suspension.liftReason)
        verify {
            auditLog.append(
                ComplianceAuditLogService.BILLING_SUSPENSION_LIFTED, ComplianceAuditSubjectType.ASSOCIATION, any(), associationId, null,
            )
        }
        assertEquals(mapOf("suspensionId" to suspension.id.toString(), "cause" to "AUTOMATIC", "reason" to null), payload.captured)
    }

    @Test
    fun `liftAutomatically - nothing while an invoice is still to pay by transfer, or when none is in force`() {
        val suspension = inForce()
        every { suspensionRepository.findInForceForUpdate(associationId) } returns suspension
        every { transferDueReader.hasInvoiceToPayByTransfer(associationId) } returns true
        assertNull(store.liftAutomatically(associationId, now))
        assertNull(suspension.liftedAt)

        every { suspensionRepository.findInForceForUpdate(associationId) } returns null
        assertNull(store.liftAutomatically(associationId, now))

        verify(exactly = 0) { auditLog.append(any(), any(), any(), any(), any()) }
    }
}
