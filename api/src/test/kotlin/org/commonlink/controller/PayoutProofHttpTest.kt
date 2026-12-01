package org.commonlink.controller

import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.PayoutStatus
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.PayeeIbanRepository
import org.commonlink.repository.PayeeRepository
import org.commonlink.repository.PayoutProofRepository
import org.commonlink.repository.PayoutRepository
import org.commonlink.repository.RealPostgresTest
import org.commonlink.repository.TestFixtures
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtService
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.TestPropertySource
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The proof endpoints through a real servlet container: MockMvc never parses a multipart body, so only a real Tomcat
 * proves that the text parts of a multipart **PUT** (not POST) reach the controller — a dropped `date`/`reference`
 * would read as "all empty" and delete the proof without any error.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
// Plain HTTP: the dev TLS certificate (application.yml) is a local convenience, staging and prod run without it.
@TestPropertySource(properties = ["server.ssl.enabled=false"])
class PayoutProofHttpTest : RealPostgresTest() {

    @LocalServerPort private var port: Int = 0

    @Autowired private lateinit var jwtService: JwtService
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var profileRepository: AssociationProfileRepository
    @Autowired private lateinit var campaignRepository: CampaignRepository
    @Autowired private lateinit var payeeRepository: PayeeRepository
    @Autowired private lateinit var payeeIbanRepository: PayeeIbanRepository
    @Autowired private lateinit var payoutRepository: PayoutRepository
    @Autowired private lateinit var proofRepository: PayoutProofRepository

    private val http = HttpClient.newHttpClient()
    private val boundary = "proof-boundary"
    private val pdfBytes = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x34)

    /** One part of a multipart body: a text field, or a file when [fileName] is given. */
    private class Part(val name: String, val value: ByteArray, val fileName: String? = null, val type: String? = null)

    private fun multipart(parts: List<Part>): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) {
            out.write("--$boundary\r\n".toByteArray())
            val disposition = "Content-Disposition: form-data; name=\"${part.name}\"" +
                (part.fileName?.let { "; filename=\"$it\"" } ?: "")
            out.write("$disposition\r\n".toByteArray())
            part.type?.let { out.write("Content-Type: $it\r\n".toByteArray()) }
            out.write("\r\n".toByteArray())
            out.write(part.value)
            out.write("\r\n".toByteArray())
        }
        out.write("--$boundary--\r\n".toByteArray())
        return out.toByteArray()
    }

    /**
     * A payout of a fresh association in [status] (CONFIRMED by default), ready to carry a proof.
     *
     * @property token Access token of the association's user.
     * @property url Proof endpoint of the payout.
     * @property payoutId The payout.
     */
    private class ProofTarget(val token: String, val url: String, val payoutId: UUID)

    private fun proofTarget(status: PayoutStatus = PayoutStatus.CONFIRMED): ProofTarget {
        val user = userRepository.save(TestFixtures.associationUser(email = "proof-http-${UUID.randomUUID()}@example.com"))
        val assoc = profileRepository.save(
            TestFixtures.associationProfile(user, identifier = (100_000_000..999_999_999).random().toString()),
        )
        val campaign = campaignRepository.save(TestFixtures.campaign(assoc, status = CampaignStatus.LIVE))
        val payee = payeeRepository.save(TestFixtures.payee(assoc))
        val iban = payeeIbanRepository.save(TestFixtures.payeeIban(payee))
        val payout = payoutRepository.save(
            TestFixtures.payout(campaign, payee, iban, status = status)
                .also { if (status == PayoutStatus.CONFIRMED) it.confirmedAt = Instant.now() },
        )
        return ProofTarget(
            token = jwtService.generateAccessToken(user),
            url = "http://localhost:$port/api/campaigns/${campaign.id}/payments/${payout.id}/proof",
            payoutId = payout.id,
        )
    }

    @Test
    fun `a multipart PUT carries date, reference and file to the proof, then downloads it`() {
        val target = proofTarget()
        val token = target.token
        val url = target.url

        // Text parts only: they must survive the PUT, or the call would delete instead of create.
        val put = http.send(
            HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(multipart(listOf(
                    Part("date", "2026-11-20".toByteArray()),
                    Part("reference", "FAC-HTTP-1".toByteArray()),
                )))).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(200, put.statusCode(), put.body())
        assertTrue(put.body().contains("\"reference\":\"FAC-HTTP-1\""), put.body())
        val stored = proofRepository.findByPayoutId(target.payoutId)!!
        assertEquals(LocalDate.of(2026, 11, 20), stored.proofDate)
        assertEquals("FAC-HTTP-1", stored.reference)

        // A file part on top: the text parts still arrive alongside it.
        val withFile = http.send(
            HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(multipart(listOf(
                    Part("reference", "FAC-HTTP-2".toByteArray()),
                    Part("file", pdfBytes, fileName = "facture.pdf", type = "application/pdf"),
                )))).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(200, withFile.statusCode(), withFile.body())
        val replaced = proofRepository.findByPayoutId(target.payoutId)!!
        assertEquals("FAC-HTTP-2", replaced.reference)
        assertEquals("facture.pdf", replaced.fileName)

        val download = http.send(
            HttpRequest.newBuilder(URI.create("$url/file")).header("Authorization", "Bearer $token").GET().build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )
        assertEquals(200, download.statusCode())
        assertEquals("application/pdf", download.headers().firstValue("Content-Type").orElse(null))
        assertTrue(download.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment;"))
        assertArrayEquals(pdfBytes, download.body())
    }

    /**
     * Post-sprint Lot 5: the issuance form sends the proof right after issuing the payout, still PENDING — and the
     * journal offers it on FAILED payouts too. Both are accepted (no 409 any more).
     */
    @Test
    fun `a proof with a file is accepted on a PENDING and on a FAILED payout`() {
        for (status in listOf(PayoutStatus.PENDING, PayoutStatus.FAILED)) {
            val target = proofTarget(status)
            val put = http.send(
                HttpRequest.newBuilder(URI.create(target.url))
                    .header("Authorization", "Bearer ${target.token}")
                    .header("Content-Type", "multipart/form-data; boundary=$boundary")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(multipart(listOf(
                        Part("reference", "FAC-$status".toByteArray()),
                        Part("file", pdfBytes, fileName = "facture.pdf", type = "application/pdf"),
                    )))).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(200, put.statusCode(), put.body())
            assertTrue(put.body().contains("\"status\":\"$status\""), put.body())
            val stored = proofRepository.findByPayoutId(target.payoutId)!!
            assertEquals("FAC-$status", stored.reference)
            assertEquals("facture.pdf", stored.fileName)
        }
    }

    /**
     * « Retirer le fichier »: the `removeFile` text part of a multipart PUT reaches the controller — the file is dropped
     * while date and reference stay; a second call with everything empty deletes the proof row.
     */
    @Test
    fun `removeFile drops the stored file, then an empty removeFile call deletes the proof`() {
        val target = proofTarget()
        fun put(parts: List<Part>) = http.send(
            HttpRequest.newBuilder(URI.create(target.url))
                .header("Authorization", "Bearer ${target.token}")
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(multipart(parts))).build(),
            HttpResponse.BodyHandlers.ofString(),
        )

        val stored = put(listOf(
            Part("reference", "FAC-RM".toByteArray()),
            Part("file", pdfBytes, fileName = "facture.pdf", type = "application/pdf"),
        ))
        assertEquals(200, stored.statusCode(), stored.body())
        assertEquals("facture.pdf", proofRepository.findByPayoutId(target.payoutId)!!.fileName)

        val removed = put(listOf(
            Part("date", "2026-11-20".toByteArray()),
            Part("reference", "FAC-RM".toByteArray()),
            Part("removeFile", "true".toByteArray()),
        ))
        assertEquals(200, removed.statusCode(), removed.body())
        assertTrue(removed.body().contains("\"hasFile\":false"), removed.body())
        val kept = proofRepository.findByPayoutId(target.payoutId)!!
        assertEquals(null, kept.fileName)
        assertEquals(null, kept.sizeBytes)
        assertEquals("FAC-RM", kept.reference)
        assertEquals(LocalDate.of(2026, 11, 20), kept.proofDate)

        val deleted = put(listOf(Part("reference", ByteArray(0)), Part("removeFile", "true".toByteArray())))
        assertEquals(200, deleted.statusCode(), deleted.body())
        assertEquals(null, proofRepository.findByPayoutId(target.payoutId))
    }

    /**
     * The multipart limit itself (`spring.servlet.multipart.max-file-size: 10MB`): an 11 MB file is refused by the
     * container's multipart parsing (`MaxUploadSizeExceededException`, mapped by the `ResponseEntityExceptionHandler`
     * that `GlobalExceptionHandler` extends) with a 413 Problem Detail, before the controller — nothing is stored.
     */
    @Test
    fun `an 11 MB file is refused with 413 before reaching the controller`() {
        val target = proofTarget()
        val elevenMb = ByteArray(11 * 1024 * 1024).also { pdfBytes.copyInto(it) }

        val put = http.send(
            HttpRequest.newBuilder(URI.create(target.url))
                .header("Authorization", "Bearer ${target.token}")
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(multipart(listOf(
                    Part("reference", "FAC-BIG".toByteArray()),
                    Part("file", elevenMb, fileName = "big.pdf", type = "application/pdf"),
                )))).build(),
            HttpResponse.BodyHandlers.ofString(),
        )

        assertEquals(413, put.statusCode(), put.body())
        assertEquals(null, proofRepository.findByPayoutId(target.payoutId))
    }
}
