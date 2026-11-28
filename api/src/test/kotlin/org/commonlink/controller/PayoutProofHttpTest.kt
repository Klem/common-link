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

    @Test
    fun `a multipart PUT carries date, reference and file to the proof, then downloads it`() {
        val user = userRepository.save(TestFixtures.associationUser(email = "proof-http-${UUID.randomUUID()}@example.com"))
        val assoc = profileRepository.save(
            TestFixtures.associationProfile(user, identifier = (100_000_000..999_999_999).random().toString()),
        )
        val campaign = campaignRepository.save(TestFixtures.campaign(assoc, status = CampaignStatus.LIVE))
        val payee = payeeRepository.save(TestFixtures.payee(assoc))
        val iban = payeeIbanRepository.save(TestFixtures.payeeIban(payee))
        val payout = payoutRepository.save(
            TestFixtures.payout(campaign, payee, iban, status = PayoutStatus.CONFIRMED).also { it.confirmedAt = Instant.now() },
        )
        val token = jwtService.generateAccessToken(user)
        val url = "http://localhost:$port/api/campaigns/${campaign.id}/payments/${payout.id}/proof"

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
        val stored = proofRepository.findByPayoutId(payout.id)!!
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
        val replaced = proofRepository.findByPayoutId(payout.id)!!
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
}
