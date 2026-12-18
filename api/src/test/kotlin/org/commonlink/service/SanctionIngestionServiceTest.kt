package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.config.SanctionsProperties
import org.commonlink.entity.SanctionedEntity
import org.commonlink.entity.SanctionedNature
import org.commonlink.exception.SanctionPublicationRejectedException
import org.commonlink.repository.SanctionedEntityRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.LocalDate
import kotlin.io.path.createTempFile
import kotlin.io.path.writeText

/**
 * [SanctionIngestionService] on doubtful publications: a wrongly removed measure is a missed freeze, so an empty, stale,
 * undated, truncated, partly unreadable or tampered file never removes one. Every name is fictional; the files follow the
 * structure of `fixtures/sanctions-test.xml`.
 */
class SanctionIngestionServiceTest {

    @TempDir
    lateinit var dir: Path

    private val repository = mockk<SanctionedEntityRepository>()
    private val saved = mutableListOf<SanctionedEntity>()
    private val storedDate = LocalDate.of(2026, 12, 9)

    @BeforeEach
    fun setUp() {
        every { repository.findMaxPublicationDate() } returns storedDate
        every { repository.findByIdRegistre(any()) } returns null
        every { repository.save(any<SanctionedEntity>()) } answers { firstArg<SanctionedEntity>().also { saved += it } }
        every { repository.findByIdRegistreNotIn(any()) } returns emptyList()
        every { repository.count() } returns 100
        every { repository.deleteAll(any<List<SanctionedEntity>>()) } returns Unit
    }

    private fun entry(id: String, name: String = "FICTIVUS $id", nature: String = "Personne physique") =
        "<PublicationDetail><IdRegistre>$id</IdRegistre><Nature>$nature</Nature><Nom>$name</Nom></PublicationDetail>"

    private fun publication(vararg entries: String, date: String? = "2026-12-10T00:00:00", prolog: String = ""): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>$prolog<Publications>" +
            date?.let { "<DatePublication>$it</DatePublication>" }.orEmpty() + entries.joinToString("") + "</Publications>"

    private fun ingest(xml: String): SanctionIngestionResult {
        val file = createTempFile(dir, "register", ".xml").also { it.writeText(xml) }
        return SanctionIngestionService(repository, SanctionsProperties(registryUrl = file.toUri().toString())).ingest()
    }

    private fun stored(count: Int) = (1..count).map {
        SanctionedEntity(
            idRegistre = 1000 + it, nature = SanctionedNature.PHYSICAL_PERSON, nom = "STORED $it",
            normalizedNames = listOf("STORED $it"), publicationDate = storedDate,
        )
    }

    private fun assertRefused(xml: String, reason: String) {
        val ex = assertThrows<SanctionPublicationRejectedException> { ingest(xml) }
        assertTrue(ex.message!!.contains(reason), ex.message)
        assertTrue(saved.isEmpty(), "nothing is applied")
        verify(exactly = 0) { repository.deleteAll(any<List<SanctionedEntity>>()) }
    }

    @Test
    fun `sound publication - entries applied, lifted measures removed up to the limit`() {
        val lifted = stored(10)
        every { repository.findByIdRegistreNotIn(setOf(1, 2)) } returns lifted

        val result = ingest(publication(entry("1"), entry("2")))

        assertEquals(SanctionIngestionResult(LocalDate.of(2026, 12, 10), 0), result)
        assertEquals(listOf(1, 2), saved.map { it.idRegistre })
        verify(exactly = 1) { repository.deleteAll(lifted) }
    }

    @Test
    fun `same publication date as the stored register - applied again`() {
        assertEquals(storedDate, ingest(publication(entry("1"), date = "2026-12-09T00:00:00")).publicationDate)
    }

    @Test
    fun `publication without any entry - refused`() = assertRefused(publication(), "no readable entry")

    @Test
    fun `truncated publication, more than 10 percent to remove - refused`() {
        every { repository.findByIdRegistreNotIn(any()) } returns stored(11)

        assertRefused(publication(entry("1")), "would remove 11 of the 100")
    }

    @Test
    fun `publication older than the stored register, such as a restored backup - refused`() =
        assertRefused(publication(entry("1"), date = "2026-12-08T00:00:00"), "older than the stored register")

    @Test
    fun `publication dated in the future - refused`() =
        assertRefused(publication(entry("1"), date = LocalDate.now().plusDays(2).toString()), "in the future")

    @Test
    fun `publication without a readable date - refused, never dated today`() {
        assertRefused(publication(entry("1"), date = null), "no readable publication date")
        assertRefused(publication(entry("1"), date = "soon"), "no readable publication date")
    }

    @Test
    fun `unreadable entries - the others applied, nothing removed, the count returned`() {
        every { repository.findByIdRegistreNotIn(any()) } returns stored(2)

        val result = ingest(publication(entry("1"), entry("not-a-number"), entry("3", nature = "Inconnue"), entry("4", name = " ")))

        assertEquals(3, result.unreadableEntries)
        assertEquals(listOf(1), saved.map { it.idRegistre })
        verify(exactly = 0) { repository.deleteAll(any<List<SanctionedEntity>>()) }
    }

    @Test
    fun `external entity - the local file is never read`() {
        val secret = createTempFile(dir, "secret", ".txt").also { it.writeText("TOP SECRET") }
        val prolog = "<!DOCTYPE Publications [<!ENTITY leak SYSTEM \"${secret.toUri()}\">]>"

        val result = ingest(publication(entry("1"), entry("2", name = "&leak;"), prolog = prolog))

        assertEquals(1, result.unreadableEntries, "the entity is dropped, which leaves no name")
        assertTrue(saved.none { it.nom.contains("SECRET") })
    }
}
