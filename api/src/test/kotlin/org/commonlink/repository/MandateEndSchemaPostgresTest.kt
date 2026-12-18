package org.commonlink.repository

import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.entity.DirectDebitMandateStatus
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
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * The schema of billing sprint F6 bis (V121, V122) on a real PostgreSQL: the new mandate and invoice columns round-trip,
 * the end reason CHECKs (AUTOMATIC_END withdrawn by V122) and the mandate notices' CHECKs and UNIQUE refuse what they
 * must. Rows deleted after each test
 * (container shared with the other [RealPostgresTest] classes).
 */
class MandateEndSchemaPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var invoiceRepository: BillingInvoiceRepository
    @Autowired private lateinit var mandateRepository: DirectDebitMandateRepository
    @Autowired private lateinit var noticeRepository: DirectDebitMandateNoticeRepository
    @Autowired private lateinit var jdbc: JdbcTemplate

    private val sentAt = Instant.parse("2027-01-01T01:00:00Z")
    private val collectionDate = LocalDate.of(2027, 1, 15)
    private lateinit var associationId: UUID
    private lateinit var userId: UUID
    private lateinit var userEmail: String

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM direct_debit_mandate_notices")
        jdbc.update("DELETE FROM billing_invoices WHERE association_id IN (SELECT id FROM association_profiles WHERE identifier = 'F6BIS-SCHEMA')")
        jdbc.update("DELETE FROM direct_debit_mandates WHERE association_id IN (SELECT id FROM association_profiles WHERE identifier = 'F6BIS-SCHEMA')")
        jdbc.update("DELETE FROM association_profiles WHERE identifier = 'F6BIS-SCHEMA'")
        jdbc.update("DELETE FROM users WHERE email LIKE 'f6bis-schema-%@example.com'")
    }

    private fun association() {
        val user = userRepository.save(TestFixtures.associationUser(email = "f6bis-schema-${UUID.randomUUID()}@example.com"))
        associationId = associationProfileRepository.save(TestFixtures.associationProfile(user, identifier = "F6BIS-SCHEMA")).id!!
        userId = user.id!!
        userEmail = user.email
    }

    private fun mandate(status: DirectDebitMandateStatus = DirectDebitMandateStatus.APPROVED): DirectDebitMandate =
        mandateRepository.saveAndFlush(
            DirectDebitMandate(
                associationId = associationId, status = status, qontoMandateId = "qm-${UUID.randomUUID()}",
                qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = sentAt.minusSeconds(864_000),
                requestedBy = userId, requestedByEmail = userEmail, signerName = "A B", signerRole = "Président",
                authorised = true, requestedAt = sentAt, requestedIp = "127.0.0.1", createdAt = sentAt, updatedAt = sentAt,
            ),
        )

    private fun invoice(): BillingInvoice =
        invoiceRepository.saveAndFlush(
            BillingInvoice(
                id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
                baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
                vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
                status = BillingInvoiceStatus.SENT, qontoInvoiceId = "qi-${UUID.randomUUID()}", qontoInvoiceNumber = "F-2026-12",
                issueDate = LocalDate.of(2027, 1, 1), dueDate = collectionDate, sentAt = sentAt,
                sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
                announcedSettlementDate = collectionDate, issuedAt = sentAt, createdAt = sentAt, updatedAt = sentAt,
            ),
        )

    private fun notice(mandateId: UUID, kind: DirectDebitMandateNoticeKind, invoiceId: UUID? = null) =
        noticeRepository.saveAndFlush(
            DirectDebitMandateNotice(
                id = UUID.randomUUID(), mandateId = mandateId, kind = kind, invoiceId = invoiceId,
                createdAt = sentAt, updatedAt = sentAt,
            ),
        )

    @Test
    fun `new mandate and invoice columns round-trip - null by default, then set`() {
        association()
        val saved = mandate()
        val invoiceId = invoice().id
        val reloaded = mandateRepository.findById(saved.id!!).get()
        assertNull(reloaded.endReason)
        assertNull(reloaded.endReasonRequested)
        assertNull(reloaded.revocationAppliedAt)
        assertNull(reloaded.dueAnnouncedAt)
        assertNull(invoiceRepository.findById(invoiceId).get().announcedMandateId)

        val at = Instant.parse("2027-01-20T10:00:00Z")
        reloaded.status = DirectDebitMandateStatus.CANCELED
        reloaded.endReason = DirectDebitMandateEndReason.REVOKED_BY_BANK
        reloaded.endReasonRequested = DirectDebitMandateEndReason.REVOKED_BY_BANK
        reloaded.revocationAppliedAt = at
        reloaded.dueAnnouncedAt = at
        mandateRepository.saveAndFlush(reloaded)
        val invoice = invoiceRepository.findById(invoiceId).get()
        invoice.announcedMandateId = saved.id
        invoiceRepository.saveAndFlush(invoice)

        val again = mandateRepository.findById(saved.id!!).get()
        assertEquals(DirectDebitMandateEndReason.REVOKED_BY_BANK, again.endReason)
        assertEquals(DirectDebitMandateEndReason.REVOKED_BY_BANK, again.endReasonRequested)
        assertEquals(at, again.revocationAppliedAt)
        assertEquals(at, again.dueAnnouncedAt)
        assertEquals(saved.id, invoiceRepository.findById(invoiceId).get().announcedMandateId)
    }

    @Test
    fun `a mandate notice round-trips and is found by mandate and kind`() {
        association()
        val mandateId = mandate().id!!
        val invoiceId = invoice().id
        val saved = notice(mandateId, DirectDebitMandateNoticeKind.REVOKED, invoiceId)

        val found = noticeRepository.findByMandateIdAndKind(mandateId, DirectDebitMandateNoticeKind.REVOKED)!!
        assertEquals(saved.id, found.id)
        assertEquals(invoiceId, found.invoiceId)
        assertNull(found.collectionDate)
        assertNull(found.sentAt)
        assertNull(noticeRepository.findByMandateIdAndKind(mandateId, DirectDebitMandateNoticeKind.SIGNED_WITH_DUE))
    }

    @Test
    fun `V121, V122 - end reason CHECKs refuse an unknown value and AUTOMATIC_END, accept every enum entry`() {
        association()
        val id = mandate().id!!
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE direct_debit_mandates SET end_reason = 'BOGUS' WHERE id = ?", id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE direct_debit_mandates SET end_reason_requested = 'BOGUS' WHERE id = ?", id)
        }
        // No automatic end (Julian, 15/12/2026, option 2): withdrawn from both CHECKs by V122.
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE direct_debit_mandates SET end_reason = 'AUTOMATIC_END' WHERE id = ?", id)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE direct_debit_mandates SET end_reason_requested = 'AUTOMATIC_END' WHERE id = ?", id)
        }
        DirectDebitMandateEndReason.entries.forEach {
            jdbc.update("UPDATE direct_debit_mandates SET end_reason = ?, end_reason_requested = ? WHERE id = ?", it.name, it.name, id)
        }
    }

    @Test
    fun `V121 - mandate notice CHECKs and UNIQUE refuse what they must`() {
        association()
        val mandateId = mandate().id!!
        val invoiceId = invoice().id
        val revoked = notice(mandateId, DirectDebitMandateNoticeKind.REVOKED).id
        val signed = notice(mandateId, DirectDebitMandateNoticeKind.SIGNED_WITH_DUE).id

        assertThrows<DataIntegrityViolationException> { notice(mandateId, DirectDebitMandateNoticeKind.REVOKED) }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE direct_debit_mandate_notices SET kind = 'BOGUS' WHERE id = ?", revoked)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE direct_debit_mandate_notices SET collection_date = DATE '2027-02-15' WHERE id = ?", revoked)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE direct_debit_mandate_notices SET invoice_id = ? WHERE id = ?", invoiceId, signed)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE direct_debit_mandate_notices SET sent_at = now() WHERE id = ?", signed)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbc.update("UPDATE direct_debit_mandate_notices SET sent_at = now(), canceled_at = now() WHERE id = ?", revoked)
        }
        jdbc.update("UPDATE direct_debit_mandate_notices SET collection_date = DATE '2027-02-15', sent_at = now() WHERE id = ?", signed)
        assertFalse(noticeRepository.findById(signed).get().sentAt == null)
        assertTrue(noticeRepository.findById(revoked).get().canceledAt == null)
    }
}
