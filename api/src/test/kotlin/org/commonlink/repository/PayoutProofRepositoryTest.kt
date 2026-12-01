package org.commonlink.repository

import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.PayoutStatus
import org.commonlink.service.PayoutConfirmer
import org.commonlink.service.PayoutProofService
import org.commonlink.service.PayoutService
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * `payout_proofs` (V103) on the real Flyway schema, validated against [org.commonlink.entity.PayoutProof]
 * (`ddl-auto: validate`): the H2 schema of the suite carries neither the CHECK constraint nor the ON DELETE CASCADE.
 * Goes through [PayoutProofService] and [PayoutService] for the round trip, so the projection query and the DTO path
 * run on PostgreSQL too.
 */
class PayoutProofRepositoryTest : RealPostgresTest() {

    @Autowired private lateinit var proofService: PayoutProofService
    @Autowired private lateinit var payoutService: PayoutService
    @Autowired private lateinit var payoutConfirmer: PayoutConfirmer
    @Autowired private lateinit var proofRepository: PayoutProofRepository
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var profileRepository: AssociationProfileRepository
    @Autowired private lateinit var campaignRepository: CampaignRepository
    @Autowired private lateinit var payeeRepository: PayeeRepository
    @Autowired private lateinit var payeeIbanRepository: PayeeIbanRepository
    @Autowired private lateinit var payoutRepository: PayoutRepository
    @Autowired private lateinit var jdbcTemplate: JdbcTemplate
    @Autowired private lateinit var transactionTemplate: TransactionTemplate

    private val pdfBytes = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x34)

    /** An association user, its campaign and one payout in [status]: (userId, campaignId, payoutId). */
    private fun seed(status: PayoutStatus): Triple<UUID, UUID, UUID> {
        val user = userRepository.save(TestFixtures.associationUser(email = "proof-${UUID.randomUUID()}@example.com"))
        val identifier = (100_000_000..999_999_999).random().toString()
        val assoc = profileRepository.save(TestFixtures.associationProfile(user, identifier = identifier))
        val campaign = campaignRepository.save(TestFixtures.campaign(assoc, status = CampaignStatus.LIVE))
        val payee = payeeRepository.save(TestFixtures.payee(assoc))
        val iban = payeeIbanRepository.save(TestFixtures.payeeIban(payee))
        val payout = payoutRepository.save(
            TestFixtures.payout(campaign, payee, iban, status = status)
                .also { if (status == PayoutStatus.CONFIRMED) it.confirmedAt = Instant.now() },
        )
        return Triple(user.id!!, campaign.id!!, payout.id)
    }

    @Test
    fun `round-trips a proof with a file, lists it without its content, then keeps the file on an update`() {
        val (userId, campaignId, payoutId) = seed(PayoutStatus.CONFIRMED)
        val file = MockMultipartFile("file", "facture œuvre.pdf", "application/pdf", pdfBytes)

        val saved = proofService.saveProof(campaignId, payoutId, userId, LocalDate.of(2026, 11, 20), "FAC-42", file, false)
        assertTrue(saved.proof!!.hasFile)

        // Read services rely on open-in-view for lazy payee names: a transaction stands in for the web request here.
        val listed = transactionTemplate.execute {
            payoutService.list(campaignId, userId, PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdAt"))).content.single()
        }!!
        assertEquals(LocalDate.of(2026, 11, 20), listed.proof!!.date)
        assertEquals("FAC-42", listed.proof!!.reference)
        assertEquals("facture œuvre.pdf", listed.proof!!.fileName)
        assertEquals("FAC-42", transactionTemplate.execute { payoutService.get(campaignId, payoutId, userId) }!!.proof!!.reference)

        proofService.saveProof(campaignId, payoutId, userId, null, null, null, false)
        val download = proofService.downloadFile(campaignId, payoutId, userId)
        assertArrayEquals(pdfBytes, download.content)
        assertEquals("application/pdf", download.contentType)
        val summary = proofRepository.findSummariesByPayoutIdIn(listOf(payoutId)).single()
        assertNull(summary.proofDate)
        assertNull(summary.reference)
        assertEquals("facture œuvre.pdf", summary.fileName)
        assertEquals(pdfBytes.size.toLong(), jdbcTemplate.queryForObject(
            "SELECT size_bytes FROM payout_proofs WHERE payout_id = ?", Long::class.java, payoutId,
        ))
    }

    @Test
    fun `a date-only proof is stored without file, then deleted once emptied`() {
        val (userId, campaignId, payoutId) = seed(PayoutStatus.CONFIRMED)

        val saved = proofService.saveProof(campaignId, payoutId, userId, LocalDate.of(2026, 11, 1), null, null, false)
        assertFalse(saved.proof!!.hasFile)
        assertNull(proofRepository.findByPayoutId(payoutId)!!.content)

        val deleted = proofService.saveProof(campaignId, payoutId, userId, null, " ", null, false)
        assertNull(deleted.proof)
        assertNull(proofRepository.findByPayoutId(payoutId))
    }

    /** V103: the four file columns are all set or all null; one proof per payout. */
    @Test
    fun `the file columns are all set or all null, and a payout has at most one proof`() {
        val (userId, _, payoutId) = seed(PayoutStatus.CONFIRMED)
        val insert = "INSERT INTO payout_proofs (id, payout_id, file_name, content_type, content, size_bytes, " +
            "created_at, updated_at, updated_by) VALUES (?, ?, ?, ?, ?, ?, now(), now(), ?)"

        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(insert, UUID.randomUUID(), payoutId, "f.pdf", null, pdfBytes, 8L, userId)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(insert, UUID.randomUUID(), payoutId, null, null, pdfBytes, null, userId)
        }
        jdbcTemplate.update(insert, UUID.randomUUID(), payoutId, null, null, null, null, userId)
        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(insert, UUID.randomUUID(), payoutId, null, null, null, null, userId)
        }
    }

    /** Post-sprint Lot 5: a proof is stored on a payout of any status, and listed with it. */
    @Test
    fun `a proof is stored and listed on PENDING, FAILED and CANCELLED payouts`() {
        for (status in listOf(PayoutStatus.PENDING, PayoutStatus.FAILED, PayoutStatus.CANCELLED)) {
            val (userId, campaignId, payoutId) = seed(status)
            val file = MockMultipartFile("file", "facture.pdf", "application/pdf", pdfBytes)

            val saved = proofService.saveProof(campaignId, payoutId, userId, LocalDate.of(2026, 11, 30), "FAC-$status", file, false)
            assertEquals(status, saved.status)
            assertTrue(saved.proof!!.hasFile)

            val listed = transactionTemplate.execute {
                payoutService.list(campaignId, userId, PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdAt"))).content.single()
            }!!
            assertEquals("FAC-$status", listed.proof!!.reference)
            assertArrayEquals(pdfBytes, proofService.downloadFile(campaignId, payoutId, userId).content)
        }
    }

    /**
     * A PENDING payout Bridge never accepted is discarded ([PayoutConfirmer.discardNeverInitiated]) — now that the
     * issuance form attaches a proof to it first, the discard must still succeed and leave no orphan proof.
     */
    @Test
    fun `discarding a never-initiated PENDING payout deletes its proof`() {
        val (userId, campaignId, payoutId) = seed(PayoutStatus.PENDING)
        val file = MockMultipartFile("file", "facture.pdf", "application/pdf", pdfBytes)
        proofService.saveProof(campaignId, payoutId, userId, null, "FAC-DISCARD", file, false)

        payoutConfirmer.discardNeverInitiated(payoutId)

        assertEquals(0L, jdbcTemplate.queryForObject("SELECT count(*) FROM payouts WHERE id = ?", Long::class.java, payoutId))
        assertEquals(0L, jdbcTemplate.queryForObject(
            "SELECT count(*) FROM payout_proofs WHERE payout_id = ?", Long::class.java, payoutId,
        ))
    }

    @Test
    fun `deleting the payout deletes its proof`() {
        val (userId, campaignId, payoutId) = seed(PayoutStatus.CONFIRMED)
        proofService.saveProof(campaignId, payoutId, userId, null, "FAC-1", null, false)

        jdbcTemplate.update("DELETE FROM payouts WHERE id = ?", payoutId)

        assertEquals(0L, jdbcTemplate.queryForObject(
            "SELECT count(*) FROM payout_proofs WHERE payout_id = ?", Long::class.java, payoutId,
        ))
    }
}
