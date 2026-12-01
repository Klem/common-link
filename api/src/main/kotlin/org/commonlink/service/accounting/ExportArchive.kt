package org.commonlink.service.accounting

import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** File names of an export (accounting-export sprint §0.6). */
object ExportFileNames {

    /** Slug used when a format name has no usable character (e.g. emoji only). */
    const val FALLBACK_SLUG = "export"

    /** Longest slug, in characters. */
    const val MAX_SLUG_LENGTH = 80

    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val NON_SLUG = Regex("[^a-z0-9]+")

    /**
     * ASCII lower-case slug of a format name: accents stripped (NFD), ligatures expanded (œ → oe, æ → ae), every other
     * run of characters outside `[a-z0-9]` → one `-`, no leading/trailing `-`, at most [MAX_SLUG_LENGTH] characters;
     * [FALLBACK_SLUG] when nothing is left. « Cabinet Morel » → `cabinet-morel`, « BasiCompta » → `basicompta`.
     */
    fun slug(name: String): String {
        val ascii = Normalizer.normalize(name, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .lowercase(Locale.ROOT)
            .replace("œ", "oe")
            .replace("æ", "ae")
            .replace(NON_SLUG, "-")
            .trim('-')
            .take(MAX_SLUG_LENGTH)
            .trimEnd('-')
        return ascii.ifEmpty { FALLBACK_SLUG }
    }

    /** `{slug(formatName)}-{AAAA-MM}` with the month of [exportDay] (Europe/Paris): the name of the file without extension. */
    fun baseName(formatName: String, exportDay: LocalDate): String =
        "${slug(formatName)}-%04d-%02d".format(exportDay.year, exportDay.monthValue)
}

/**
 * Names of the proof files in the `justificatifs/` folder of an export `.zip` (sprint §0.6): `{reference}.{ext}`,
 * sanitized; without a usable reference `{publicRef}.{ext}` of the payout, else its internal id; a name already taken
 * (case-insensitively, Windows and macOS file systems ignore case) gets `-2`, `-3`… before the extension.
 *
 * Sanitizing keeps the name portable and inert: accents stripped, every run of characters outside `[A-Za-z0-9._-]`
 * → `_` (so no `/`, `\` or `..` path segment can escape the folder), no leading `.`, `_` or `-`, at most
 * [MAX_STEM_LENGTH] characters, and a Windows reserved device name (`CON`, `NUL`, `COM1`…) gets a `_` suffix.
 *
 * Stateful (remembers the names given): one instance per archive.
 */
class ProofFileNamer {

    companion object {
        /** Longest name stem (before the extension and the dedupe suffix), in characters. */
        const val MAX_STEM_LENGTH = 100

        private val COMBINING_MARKS = Regex("\\p{M}+")
        private val UNSAFE = Regex("[^A-Za-z0-9._-]+")
        private val DOT_RUNS = Regex("\\.{2,}")
        private val EXTENSION = Regex("^[a-z0-9]{1,10}$")
        private val WINDOWS_RESERVED = Regex("^(con|prn|aux|nul|com[0-9]|lpt[0-9])$", RegexOption.IGNORE_CASE)

        /** Extension of the stored proof types (PDF, JPEG, PNG — checked at upload). */
        private val EXTENSION_BY_TYPE = mapOf(
            "application/pdf" to "pdf",
            "image/jpeg" to "jpg",
            "image/png" to "png",
        )

        /** Extension when neither the stored name nor the content type gives one. */
        const val FALLBACK_EXTENSION = "bin"

        /** [raw] sanitized as described in the class doc; empty when nothing usable is left. */
        fun sanitize(raw: String): String {
            val stem = Normalizer.normalize(raw, Normalizer.Form.NFD)
                .replace(COMBINING_MARKS, "")
                .replace("œ", "oe").replace("Œ", "OE").replace("æ", "ae").replace("Æ", "AE")
                .replace(UNSAFE, "_")
                .replace(DOT_RUNS, ".")
                .trim('.', '_', '-', ' ')
                .take(MAX_STEM_LENGTH)
                .trimEnd('.', '_', '-')
            return if (WINDOWS_RESERVED.matches(stem)) "${stem}_" else stem
        }

        /**
         * Lower-case extension of the stored [fileName] when it has a plausible one, else the one of [contentType],
         * else [FALLBACK_EXTENSION].
         */
        fun extension(fileName: String?, contentType: String?): String {
            val fromName = fileName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
            if (fromName != null && EXTENSION.matches(fromName)) return fromName
            val baseType = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            return EXTENSION_BY_TYPE[baseType] ?: FALLBACK_EXTENSION
        }
    }

    private val taken = mutableSetOf<String>()

    /**
     * Unique name of one proof file (see the class doc).
     *
     * @param reference The proof's reference, as entered.
     * @param publicRef Public reference of the payout.
     * @param payoutId Internal id of the payout, last resort.
     * @param fileName Stored file name (its extension is reused).
     * @param contentType Stored MIME type (extension fallback).
     */
    fun name(reference: String?, publicRef: UUID?, payoutId: UUID, fileName: String?, contentType: String?): String {
        val stem = reference?.let(::sanitize)?.takeIf { it.isNotEmpty() }
            ?: (publicRef ?: payoutId).toString()
        val ext = extension(fileName, contentType)
        var candidate = "$stem.$ext"
        var suffix = 2
        while (!taken.add(candidate.lowercase(Locale.ROOT))) {
            candidate = "$stem-$suffix.$ext"
            suffix++
        }
        return candidate
    }
}

/**
 * In-memory `.zip` of an export (sprint §0.6): the export file(s) at the root, the proofs in [PROOFS_FOLDER]. Entry
 * names are UTF-8 (the ZIP « language encoding » flag is set by [ZipOutputStream]); every entry is dated [createdAt].
 * The folder entry is always written, so an export with the proofs option but no proof file still has the documented
 * structure.
 *
 * @param createdAt Timestamp of every entry (the export instant).
 */
class ExportZipBuilder(private val createdAt: Instant) {

    companion object {
        /** Folder of the proof files inside the archive. */
        const val PROOFS_FOLDER = "justificatifs/"
    }

    private val buffer = ByteArrayOutputStream()
    private val zip = ZipOutputStream(buffer)

    /** Adds [name] at the root of the archive. */
    fun addRootFile(name: String, content: ByteArray) = add(name, content)

    /** Adds the (empty) [PROOFS_FOLDER] entry; call once, before [addProof]. */
    fun addProofsFolder() {
        zip.putNextEntry(ZipEntry(PROOFS_FOLDER).apply { time = createdAt.toEpochMilli() })
        zip.closeEntry()
    }

    /** Adds one proof file as `justificatifs/{name}` ([name] from [ProofFileNamer]). */
    fun addProof(name: String, content: ByteArray) = add(PROOFS_FOLDER + name, content)

    /** Closes the archive and returns its bytes. */
    fun finish(): ByteArray {
        zip.close()
        return buffer.toByteArray()
    }

    /** Writes one file entry [name] (path inside the archive) dated [createdAt]. */
    private fun add(name: String, content: ByteArray) {
        zip.putNextEntry(ZipEntry(name).apply { time = createdAt.toEpochMilli() })
        zip.write(content)
        zip.closeEntry()
    }
}
