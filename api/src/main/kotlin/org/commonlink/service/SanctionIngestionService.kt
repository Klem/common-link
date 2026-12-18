package org.commonlink.service

import org.commonlink.config.SanctionsProperties
import org.commonlink.entity.SanctionedEntity
import org.commonlink.entity.SanctionedNature
import org.commonlink.exception.SanctionPublicationRejectedException
import org.commonlink.repository.SanctionedEntityRepository
import org.commonlink.util.NameNormalizer
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.w3c.dom.Element
import java.io.InputStream
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Outcome of an applied register publication.
 *
 * @property publicationDate   Publication date of the ingested register.
 * @property unreadableEntries Entries of the publication that could not be read. Above 0, no measure was removed.
 */
data class SanctionIngestionResult(val publicationDate: LocalDate, val unreadableEntries: Int)

/**
 * Ingests the national asset-freeze register published by the Direction générale du Trésor.
 *
 * The register is fetched as XML from the DG Trésor public API and parsed into [SanctionedEntity]
 * rows. Each ingestion is a full re-synchronisation:
 *  - Existing entries are **upserted** (updated in place if the content changed).
 *  - Entries absent from the new publication are **deleted** (the measure has been lifted).
 *
 * A wrongly removed measure is a missed freeze, so a doubtful publication never removes anything:
 *  - no entry, no readable publication date, a date older than the stored register or in the future, or more than
 *    [SanctionsProperties.maxRemovalRatio] of the stored register to remove → the whole publication is refused
 *    ([SanctionPublicationRejectedException]);
 *  - some entries unreadable → the readable ones are applied, nothing is deleted
 *    ([SanctionIngestionResult.unreadableEntries]).
 *
 * **Log hygiene** — this service never logs individual subject names or the content of
 * matched entries. Only aggregate counts and the publication date are emitted. Per-screening
 * traces belong in the compliance audit log (prompt 12), not in application logs.
 */
@Service
class SanctionIngestionService(
    private val repository: SanctionedEntityRepository,
    private val props: SanctionsProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
        private val READ_TIMEOUT: Duration = Duration.ofSeconds(60)
    }

    /**
     * Downloads the latest publication and applies it to the stored register (see the class description).
     *
     * @throws SanctionPublicationRejectedException when the publication cannot be trusted; nothing is applied.
     */
    @Transactional
    fun ingest(): SanctionIngestionResult {
        val (publicationDate, entries, unreadable) = loadAndParse()
        requireTrustedPublication(publicationDate, entries)

        val lifted = if (unreadable > 0) emptyList() else findLifted(entries)
        var created = 0
        var updated = 0

        for (entry in entries) {
            val existing = repository.findByIdRegistre(entry.idRegistre)
            if (existing != null) {
                existing.nature = entry.nature
                existing.nom = entry.nom
                existing.normalizedNames = entry.normalizedNames
                existing.dateOfBirth = entry.dateOfBirth
                existing.legalReference = entry.legalReference
                existing.publicationDate = entry.publicationDate
                existing.ingestedAt = entry.ingestedAt
                repository.save(existing)
                updated++
            } else {
                repository.save(entry)
                created++
            }
        }

        if (unreadable > 0) {
            log.warn("LCB-FT sanctions: {} unreadable entries in the publication — no measure removed", unreadable)
        }
        if (lifted.isNotEmpty()) {
            repository.deleteAll(lifted)
        }

        log.info(
            "LCB-FT sanctions: ingestion complete — publication {}, {} active measures ({} created, {} updated, {} lifted)",
            publicationDate,
            entries.size,
            created,
            updated,
            lifted.size,
        )
        return SanctionIngestionResult(publicationDate, unreadable)
    }

    /** Refuses an empty publication, one older than the stored register, and one dated after tomorrow. */
    private fun requireTrustedPublication(publicationDate: LocalDate, entries: List<SanctionedEntity>) {
        if (entries.isEmpty()) throw SanctionPublicationRejectedException("The publication has no readable entry")
        // A future date would make every later publication look older than the stored register.
        if (publicationDate.isAfter(LocalDate.now().plusDays(1))) {
            throw SanctionPublicationRejectedException("The publication is dated in the future ($publicationDate)")
        }
        val stored = repository.findMaxPublicationDate()
        if (stored != null && publicationDate.isBefore(stored)) {
            throw SanctionPublicationRejectedException("The publication ($publicationDate) is older than the stored register ($stored)")
        }
    }

    /** The stored entries absent from the publication; refuses the publication when they are too many. */
    private fun findLifted(entries: List<SanctionedEntity>): List<SanctionedEntity> {
        val lifted = repository.findByIdRegistreNotIn(entries.map { it.idRegistre }.toSet())
        if (lifted.isEmpty()) return lifted
        val stored = repository.count()
        if (lifted.size > stored * props.maxRemovalRatio) {
            throw SanctionPublicationRejectedException(
                "The publication would remove ${lifted.size} of the $stored stored measures (limit ${props.maxRemovalRatio})",
            )
        }
        return lifted
    }

    private fun loadAndParse(): ParsedRegister {
        val stream: InputStream = if (props.useTestData) {
            javaClass.getResourceAsStream("/fixtures/sanctions-test.xml")
                ?: error("Test fixture not found at classpath:/fixtures/sanctions-test.xml")
        } else {
            URI.create(props.registryUrl).toURL().openConnection().apply {
                connectTimeout = CONNECT_TIMEOUT.toMillis().toInt()
                readTimeout = READ_TIMEOUT.toMillis().toInt()
            }.getInputStream()
        }
        return stream.use { parseXml(it) }
    }

    private fun parseXml(input: InputStream): ParsedRegister {
        // External entities and DTDs are never loaded: a tampered file must not read our files nor call other hosts.
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isXIncludeAware = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        val doc = factory.newDocumentBuilder().parse(input)

        val dateStr = doc.getElementsByTagName("DatePublication").item(0)?.textContent?.trim()
        val publicationDate = dateStr?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
            ?: throw SanctionPublicationRejectedException("The publication has no readable publication date")

        val detailNodes = doc.getElementsByTagName("PublicationDetail")
        val entries = (0 until detailNodes.length).mapNotNull { i ->
            try {
                parseDetail(detailNodes.item(i) as Element, publicationDate)
            } catch (e: Exception) {
                // Never echo the raw record — log only the position and error type
                log.warn("LCB-FT sanctions: skipped malformed entry at index {} ({})", i, e.javaClass.simpleName)
                null
            }
        }

        return ParsedRegister(publicationDate, entries, unreadableEntries = detailNodes.length - entries.size)
    }

    private fun parseDetail(detail: Element, publicationDate: LocalDate): SanctionedEntity {
        val idRegistre = detail.getElementsByTagName("IdRegistre").item(0)!!.textContent.trim().toInt()
        val natureStr = detail.getElementsByTagName("Nature").item(0)!!.textContent.trim()
        val nature = SanctionedNature.fromDgtresor(natureStr)
        val nom = detail.getElementsByTagName("Nom").item(0)!!.textContent.trim()
        require(nom.isNotEmpty()) { "Entry without a name" }

        var prenom: String? = null
        var dateOfBirth: String? = null
        var legalReference: String? = null
        val aliases = mutableListOf<String>()

        val rdNodes = detail.getElementsByTagName("RegistreDetail")
        for (j in 0 until rdNodes.length) {
            val rd = rdNodes.item(j) as Element
            val typeChamp = rd.getElementsByTagName("TypeChamp").item(0)?.textContent?.trim() ?: continue
            val valeurs = rd.getElementsByTagName("Valeur")

            when (typeChamp) {
                "PRENOM" -> {
                    for (k in 0 until valeurs.length) {
                        (valeurs.item(k) as Element)
                            .getElementsByTagName("Prenom").item(0)
                            ?.textContent?.trim()?.takeIf { it.isNotBlank() }
                            ?.let { prenom = it }
                    }
                }
                "ALIAS" -> {
                    for (k in 0 until valeurs.length) {
                        (valeurs.item(k) as Element)
                            .getElementsByTagName("Alias").item(0)
                            ?.textContent?.trim()?.takeIf { it.isNotBlank() }
                            ?.let { aliases.add(it) }
                    }
                }
                "DATE_DE_NAISSANCE" -> {
                    for (k in 0 until valeurs.length) {
                        val v = valeurs.item(k) as Element
                        val annee = v.getElementsByTagName("Annee").item(0)?.textContent?.trim()
                        if (!annee.isNullOrBlank()) {
                            val mois = v.getElementsByTagName("Mois").item(0)?.textContent?.trim()
                            val jour = v.getElementsByTagName("Jour").item(0)?.textContent?.trim()
                            dateOfBirth = buildDateString(jour, mois, annee)
                        }
                    }
                }
                "FONDEMENT_JURIDIQUE" -> {
                    for (k in 0 until valeurs.length) {
                        (valeurs.item(k) as Element)
                            .getElementsByTagName("FondementJuridiqueLabel").item(0)
                            ?.textContent?.trim()?.takeIf { it.isNotBlank() }
                            ?.let { legalReference = it }
                    }
                }
                "REFERENCE_UE" -> {
                    for (k in 0 until valeurs.length) {
                        (valeurs.item(k) as Element)
                            .getElementsByTagName("ReferenceUe").item(0)
                            ?.textContent?.trim()?.takeIf { it.isNotBlank() }
                            ?.let { legalReference = it }
                    }
                }
                "REFERENCE_ONU" -> {
                    for (k in 0 until valeurs.length) {
                        (valeurs.item(k) as Element)
                            .getElementsByTagName("ReferenceOnu").item(0)
                            ?.textContent?.trim()?.takeIf { it.isNotBlank() }
                            ?.let { legalReference = it }
                    }
                }
            }
        }

        val fullName = if (prenom != null) "$nom $prenom" else nom
        return SanctionedEntity(
            idRegistre = idRegistre,
            nature = nature,
            nom = fullName,
            normalizedNames = buildNormalizedNames(nom, prenom, aliases),
            dateOfBirth = dateOfBirth,
            legalReference = legalReference,
            publicationDate = publicationDate,
            ingestedAt = Instant.now(),
        )
    }

    private fun buildDateString(jour: String?, mois: String?, annee: String): String {
        val parts = buildList {
            jour?.padStart(2, '0')?.takeIf { it.isNotBlank() }?.let { add(it) }
            mois?.padStart(2, '0')?.takeIf { it.isNotBlank() }?.let { add(it) }
            add(annee)
        }
        return parts.joinToString("/")
    }

    /**
     * Builds all normalized name variants for a register entry.
     *
     * For a physical person (NOM + prenom): stores NOM PRENOM and PRENOM NOM.
     * For each alias (full alias string): stores the alias as-is and with the first
     * and second word swapped (covers both NOM PRENOM and PRENOM NOM alias orderings).
     *
     * Uses [NameNormalizer] exclusively — the only normalization path in this service.
     */
    internal fun buildNormalizedNames(nom: String, prenom: String?, aliases: List<String>): List<String> {
        val result = linkedSetOf<String>()

        val mainForward = NameNormalizer.normalize(if (prenom != null) "$nom $prenom" else nom)
        if (mainForward.isNotBlank()) result.add(mainForward)

        if (prenom != null) {
            val mainReversed = NameNormalizer.normalize("$prenom $nom")
            if (mainReversed.isNotBlank()) result.add(mainReversed)
        }

        for (alias in aliases) {
            val normalized = NameNormalizer.normalize(alias)
            if (normalized.isNotBlank()) result.add(normalized)
            val parts = alias.trim().split(Regex("\\s+"), limit = 2)
            if (parts.size == 2) {
                val reversed = NameNormalizer.normalize("${parts[1]} ${parts[0]}")
                if (reversed.isNotBlank()) result.add(reversed)
            }
        }

        return result.toList()
    }

    private data class ParsedRegister(
        val publicationDate: LocalDate,
        val entries: List<SanctionedEntity>,
        val unreadableEntries: Int,
    )
}
