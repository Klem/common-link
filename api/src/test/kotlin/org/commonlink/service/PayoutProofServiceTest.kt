package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.AuthProvider
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.Payee
import org.commonlink.entity.Payout
import org.commonlink.entity.PayoutKind
import org.commonlink.entity.PayoutProof
import org.commonlink.entity.PayoutStatus
import org.commonlink.entity.User
import org.commonlink.entity.UserRole
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.PayoutProofErrorCode
import org.commonlink.exception.PayoutProofException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.PayoutProofRepository
import org.commonlink.repository.PayoutProofSummary
import org.commonlink.repository.PayoutRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.mock.web.MockMultipartFile
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/** Unit tests of [PayoutProofService]: PUT semantics of a payout proof, validation, ownership, status, read paths. */
class PayoutProofServiceTest {

    private val proofRepository = mockk<PayoutProofRepository>()
    private val payoutRepository = mockk<PayoutRepository>()
    private val associationProfileRepository = mockk<AssociationProfileRepository>()

    private val now = Instant.parse("2026-11-28T10:15:30.123456789Z")
    private val nowMicros = Instant.parse("2026-11-28T10:15:30.123456Z")

    private val service = PayoutProofService(proofRepository, payoutRepository, associationProfileRepository)
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private val userId = UUID.randomUUID()
    private val otherUserId = UUID.randomUUID()
    private val assocId = UUID.randomUUID()
    private val campaignId = UUID.randomUUID()

    private val assoc = AssociationProfile(
        user = User(email = "a@test.com", role = UserRole.ASSOCIATION, provider = AuthProvider.MAGIC_LINK),
        name = "Asso", identifier = "123456789",
    ).also { setId(it, assocId) }
    private val campaign = Campaign(association = assoc, name = "Camp", emoji = "🌍", description = "desc",
        goal = BigDecimal("10000"), status = CampaignStatus.LIVE).also { setId(it, campaignId) }
    private val payee = Payee(association = assoc, name = "Payee", identifier1 = "123456789")
        .also { setId(it, UUID.randomUUID()) }

    private fun payout(status: PayoutStatus) = Payout(campaign = campaign, payee = payee, payeeIbanId = UUID.randomUUID(),
        payeeIbanValue = "FR7630006000011234567890189", amount = BigDecimal("80"), kind = PayoutKind.EXPENSE,
        typeCode = "606-mat", label = "Achat fournitures", status = status)

    private val confirmed = payout(PayoutStatus.CONFIRMED)
    private val pdfBytes = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D, 0x31)
    private val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01)
    private val pdf = MockMultipartFile("file", "C:\\Users\\me\\facture.pdf", "application/pdf", pdfBytes)

    private fun setId(entity: Any, id: UUID) =
        entity.javaClass.getDeclaredField("id").also { it.isAccessible = true }.set(entity, id)

    private fun storedProof(withFile: Boolean) = PayoutProof(
        payoutId = confirmed.id, proofDate = LocalDate.of(2026, 1, 1), reference = "OLD",
        createdAt = Instant.parse("2026-11-01T00:00:00Z"), updatedAt = Instant.parse("2026-11-01T00:00:00Z"),
        updatedBy = otherUserId,
    ).also { if (withFile) it.attachFile("old.png", "image/png", pngBytes) }

    @BeforeEach
    fun ownedConfirmedPayout() {
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { payoutRepository.findByCampaignIdAndIdAndCampaignAssociationId(campaignId, confirmed.id, assocId) } returns confirmed
        every { payoutRepository.findByIdForUpdate(confirmed.id) } returns confirmed
        every { proofRepository.save(any()) } answers { firstArg() }
        every { proofRepository.delete(any()) } returns Unit
    }

    private fun save(date: LocalDate?, reference: String?, file: MockMultipartFile?, removeFile: Boolean = false) =
        service.saveProof(campaignId, confirmed.id, userId, date, reference, file, removeFile)

    // ── Create ──────────────────────────────────────────────────────────────

    @Test
    fun `creates a proof with a date and a reference only`() {
        every { proofRepository.findByPayoutId(confirmed.id) } returns null
        val saved = slot<PayoutProof>()
        every { proofRepository.save(capture(saved)) } answers { firstArg() }

        val dto = save(LocalDate.of(2026, 11, 20), "  FAC-42  ", null)

        assertThat(saved.captured.payoutId).isEqualTo(confirmed.id)
        assertThat(saved.captured.proofDate).isEqualTo(LocalDate.of(2026, 11, 20))
        assertThat(saved.captured.reference).isEqualTo("FAC-42")
        assertThat(saved.captured.hasFile).isFalse()
        assertThat(saved.captured.content).isNull()
        assertThat(saved.captured.sizeBytes).isNull()
        assertThat(saved.captured.createdAt).isEqualTo(nowMicros)
        assertThat(saved.captured.updatedAt).isEqualTo(nowMicros)
        assertThat(saved.captured.updatedBy).isEqualTo(userId)
        assertThat(dto.id).isEqualTo(confirmed.id)
        assertThat(dto.proof!!.reference).isEqualTo("FAC-42")
        assertThat(dto.proof!!.hasFile).isFalse()
        assertThat(dto.proof!!.fileName).isNull()
    }

    @Test
    fun `creates a proof with a file, stripping the client path and storing the checked type`() {
        every { proofRepository.findByPayoutId(confirmed.id) } returns null
        val saved = slot<PayoutProof>()
        every { proofRepository.save(capture(saved)) } answers { firstArg() }

        val dto = save(null, null, pdf)

        assertThat(saved.captured.fileName).isEqualTo("facture.pdf")
        assertThat(saved.captured.contentType).isEqualTo("application/pdf")
        assertThat(saved.captured.content).isEqualTo(pdfBytes)
        assertThat(saved.captured.sizeBytes).isEqualTo(pdfBytes.size.toLong())
        assertThat(dto.proof!!.hasFile).isTrue()
        assertThat(dto.proof!!.fileName).isEqualTo("facture.pdf")
        assertThat(dto.proof!!.date).isNull()
    }

    // ── Update ──────────────────────────────────────────────────────────────

    @Test
    fun `a new file replaces the stored one`() {
        val existing = storedProof(withFile = true)
        every { proofRepository.findByPayoutId(confirmed.id) } returns existing

        save(null, "NEW", pdf)

        verify { proofRepository.save(existing) }
        assertThat(existing.fileName).isEqualTo("facture.pdf")
        assertThat(existing.contentType).isEqualTo("application/pdf")
        assertThat(existing.content).isEqualTo(pdfBytes)
        assertThat(existing.reference).isEqualTo("NEW")
        assertThat(existing.proofDate).isNull()
        assertThat(existing.updatedBy).isEqualTo(userId)
        assertThat(existing.updatedAt).isEqualTo(nowMicros)
        assertThat(existing.createdAt).isEqualTo(Instant.parse("2026-11-01T00:00:00Z"))
    }

    @Test
    fun `no new file keeps the stored one, date and reference are overwritten`() {
        val existing = storedProof(withFile = true)
        every { proofRepository.findByPayoutId(confirmed.id) } returns existing

        val dto = save(LocalDate.of(2026, 11, 21), null, null)

        verify { proofRepository.save(existing) }
        assertThat(existing.fileName).isEqualTo("old.png")
        assertThat(existing.content).isEqualTo(pngBytes)
        assertThat(existing.reference).isNull()
        assertThat(existing.proofDate).isEqualTo(LocalDate.of(2026, 11, 21))
        assertThat(dto.proof!!.hasFile).isTrue()
    }

    @Test
    fun `an empty file part counts as no file`() {
        val existing = storedProof(withFile = true)
        every { proofRepository.findByPayoutId(confirmed.id) } returns existing

        save(null, "REF", MockMultipartFile("file", "", "application/octet-stream", ByteArray(0)))

        assertThat(existing.fileName).isEqualTo("old.png")
    }

    @Test
    fun `all fields empty with a stored file keeps the proof with its file only`() {
        val existing = storedProof(withFile = true)
        every { proofRepository.findByPayoutId(confirmed.id) } returns existing

        val dto = save(null, "   ", null)

        verify(exactly = 0) { proofRepository.delete(any()) }
        assertThat(existing.reference).isNull()
        assertThat(existing.proofDate).isNull()
        assertThat(dto.proof!!.hasFile).isTrue()
    }

    // ── Remove the file (« Retirer le fichier ») ────────────────────────────

    @Test
    fun `removeFile drops the stored file and keeps the date and the reference`() {
        val existing = storedProof(withFile = true)
        every { proofRepository.findByPayoutId(confirmed.id) } returns existing

        val dto = save(LocalDate.of(2026, 1, 1), "OLD", null, removeFile = true)

        verify { proofRepository.save(existing) }
        verify(exactly = 0) { proofRepository.delete(any()) }
        assertThat(existing.hasFile).isFalse()
        assertThat(existing.fileName).isNull()
        assertThat(existing.contentType).isNull()
        assertThat(existing.content).isNull()
        assertThat(existing.sizeBytes).isNull()
        assertThat(existing.reference).isEqualTo("OLD")
        assertThat(existing.proofDate).isEqualTo(LocalDate.of(2026, 1, 1))
        assertThat(dto.proof!!.hasFile).isFalse()
        assertThat(dto.proof!!.fileName).isNull()
    }

    @Test
    fun `removeFile with the date and the reference empty deletes the proof`() {
        val existing = storedProof(withFile = true)
        every { proofRepository.findByPayoutId(confirmed.id) } returns existing

        val dto = save(null, " ", null, removeFile = true)

        verify { proofRepository.delete(existing) }
        verify(exactly = 0) { proofRepository.save(any()) }
        assertThat(dto.proof).isNull()
    }

    @Test
    fun `removeFile without a stored file is a no-op on the file, so a replay succeeds`() {
        val existing = storedProof(withFile = false)
        every { proofRepository.findByPayoutId(confirmed.id) } returns existing

        val dto = save(null, "OLD", null, removeFile = true)

        verify { proofRepository.save(existing) }
        assertThat(dto.proof!!.reference).isEqualTo("OLD")
        assertThat(dto.proof!!.hasFile).isFalse()

        every { proofRepository.findByPayoutId(confirmed.id) } returns null
        assertThat(save(null, null, null, removeFile = true).proof).isNull()
        verify(exactly = 0) { proofRepository.delete(any()) }
    }

    @Test
    fun `refuses removeFile together with a new file, before touching anything`() {
        val refused = assertThrows<PayoutProofException> { save(null, "REF", pdf, removeFile = true) }

        assertThat(refused.code).isEqualTo(PayoutProofErrorCode.PROOF_REMOVE_AND_REPLACE_FILE)
        assertThat(refused.httpStatus.value()).isEqualTo(422)
        verify(exactly = 0) { proofRepository.findByPayoutId(any()) }
        verify(exactly = 0) { proofRepository.save(any()) }
        verify(exactly = 0) { proofRepository.delete(any()) }
    }

    @Test
    fun `an empty file part with removeFile counts as no file, the stored one is dropped`() {
        val existing = storedProof(withFile = true)
        every { proofRepository.findByPayoutId(confirmed.id) } returns existing

        save(null, "REF", MockMultipartFile("file", "", "application/octet-stream", ByteArray(0)), removeFile = true)

        assertThat(existing.hasFile).isFalse()
        assertThat(existing.reference).isEqualTo("REF")
    }

    // ── Delete ──────────────────────────────────────────────────────────────

    @Test
    fun `all fields empty and no file deletes the proof`() {
        val existing = storedProof(withFile = false)
        every { proofRepository.findByPayoutId(confirmed.id) } returns existing

        val dto = save(null, "", null)

        verify { proofRepository.delete(existing) }
        verify(exactly = 0) { proofRepository.save(any()) }
        assertThat(dto.proof).isNull()
    }

    @Test
    fun `all fields empty without any proof writes nothing`() {
        every { proofRepository.findByPayoutId(confirmed.id) } returns null

        val dto = save(null, null, null)

        verify(exactly = 0) { proofRepository.save(any()) }
        verify(exactly = 0) { proofRepository.delete(any()) }
        assertThat(dto.proof).isNull()
    }

    // ── Refusals ────────────────────────────────────────────────────────────

    @Test
    fun `refuses a reference longer than 100 characters, accepts exactly 100 after trim`() {
        every { proofRepository.findByPayoutId(confirmed.id) } returns null

        val refused = assertThrows<PayoutProofException> { save(null, "x".repeat(101), null) }
        assertThat(refused.code).isEqualTo(PayoutProofErrorCode.PROOF_REFERENCE_TOO_LONG)
        assertThat(refused.httpStatus.value()).isEqualTo(422)
        save(null, " " + "x".repeat(100) + " ", null)
    }

    @Test
    fun `refuses a file type other than PDF, JPEG or PNG`() {
        val refused = assertThrows<PayoutProofException> {
            save(null, null, MockMultipartFile("file", "a.txt", "text/plain", "hello".toByteArray()))
        }
        assertThat(refused.code).isEqualTo(PayoutProofErrorCode.PROOF_FILE_REJECTED)
        // Fixed message: the declared type (client input) is never echoed.
        assertThat(refused.message).doesNotContain("text/plain")
        verify(exactly = 0) { proofRepository.save(any()) }
    }

    @Test
    fun `refuses a file whose bytes do not match its declared type`() {
        val refused = assertThrows<PayoutProofException> {
            save(null, null, MockMultipartFile("file", "fake.pdf", "application/pdf", pngBytes))
        }
        assertThat(refused.code).isEqualTo(PayoutProofErrorCode.PROOF_FILE_REJECTED)
    }

    @Test
    fun `refuses a file over 10 MB`() {
        val big = ByteArray((10 * 1024 * 1024) + 1).also { pdfBytes.copyInto(it) }
        val refused = assertThrows<PayoutProofException> {
            save(null, null, MockMultipartFile("file", "big.pdf", "application/pdf", big))
        }
        assertThat(refused.code).isEqualTo(PayoutProofErrorCode.PROOF_FILE_REJECTED)
    }

    @Test
    fun `404 when the payout is not in this campaign of the user's association`() {
        every { payoutRepository.findByCampaignIdAndIdAndCampaignAssociationId(campaignId, confirmed.id, assocId) } returns null

        assertThrows<NotFoundException> { save(null, "REF", null) }
        verify(exactly = 0) { payoutRepository.findByIdForUpdate(any()) }
    }

    /** Post-sprint Lot 5: the issuance form attaches the proof to a PENDING payout; no status is refused. */
    @Test
    fun `accepts a proof whatever the payout status`() {
        for (status in PayoutStatus.entries) {
            val other = payout(status)
            every { payoutRepository.findByCampaignIdAndIdAndCampaignAssociationId(campaignId, other.id, assocId) } returns other
            every { payoutRepository.findByIdForUpdate(other.id) } returns other
            every { proofRepository.findByPayoutId(other.id) } returns null

            val dto = service.saveProof(campaignId, other.id, userId, null, "REF-$status", pdf, false)

            assertThat(dto.status).isEqualTo(status)
            assertThat(dto.proof!!.reference).isEqualTo("REF-$status")
            assertThat(dto.proof!!.hasFile).isTrue()
        }
        verify(exactly = PayoutStatus.entries.size) { proofRepository.save(any()) }
    }

    // ── Read paths ──────────────────────────────────────────────────────────

    @Test
    fun `downloadFile returns the stored file`() {
        every { proofRepository.findByPayoutId(confirmed.id) } returns storedProof(withFile = true)

        val file = service.downloadFile(campaignId, confirmed.id, userId)

        assertThat(file.fileName).isEqualTo("old.png")
        assertThat(file.contentType).isEqualTo("image/png")
        assertThat(file.content).isEqualTo(pngBytes)
    }

    @Test
    fun `downloadFile is 404 when the proof has no file or there is no proof`() {
        every { proofRepository.findByPayoutId(confirmed.id) } returns storedProof(withFile = false)
        assertThrows<NotFoundException> { service.downloadFile(campaignId, confirmed.id, userId) }

        every { proofRepository.findByPayoutId(confirmed.id) } returns null
        assertThrows<NotFoundException> { service.downloadFile(campaignId, confirmed.id, userId) }
    }

    @Test
    fun `downloadFile is 404 for a payout of another association`() {
        every { payoutRepository.findByCampaignIdAndIdAndCampaignAssociationId(campaignId, confirmed.id, assocId) } returns null

        assertThrows<NotFoundException> { service.downloadFile(campaignId, confirmed.id, userId) }
        verify(exactly = 0) { proofRepository.findByPayoutId(any()) }
    }

    @Test
    fun `proofsByPayoutId maps the file-less projection and never loads an entity`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        every { proofRepository.findSummariesByPayoutIdIn(listOf(a, b)) } returns listOf(
            PayoutProofSummary(a, LocalDate.of(2026, 11, 20), "FAC-1", "f.pdf"),
        )

        val proofs = service.proofsByPayoutId(listOf(a, b))

        assertThat(proofs).containsOnlyKeys(a)
        assertThat(proofs[a]!!.hasFile).isTrue()
        assertThat(proofs[a]!!.reference).isEqualTo("FAC-1")
        verify(exactly = 0) { proofRepository.findByPayoutId(any()) }
    }

    @Test
    fun `proofsByPayoutId issues no query for an empty page`() {
        assertThat(service.proofsByPayoutId(emptyList())).isEmpty()
        verify(exactly = 0) { proofRepository.findSummariesByPayoutIdIn(any()) }
    }

    @Test
    fun `proofOf reports a date-only proof without a file`() {
        every { proofRepository.findSummariesByPayoutIdIn(listOf(confirmed.id)) } returns listOf(
            PayoutProofSummary(confirmed.id, LocalDate.of(2026, 11, 20), null, null),
        )

        val proof = service.proofOf(confirmed.id)!!

        assertThat(proof.hasFile).isFalse()
        assertThat(proof.fileName).isNull()
        assertThat(proof.date).isEqualTo(LocalDate.of(2026, 11, 20))
    }
}
