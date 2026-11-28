package org.commonlink.service.accounting

import jakarta.persistence.EntityManager
import org.commonlink.entity.AccountingExport
import org.commonlink.entity.AccountingExportOperationType
import org.commonlink.entity.AccountingExportPeriod
import org.commonlink.entity.AccountingExportProfile
import org.commonlink.entity.AccountingOperationKind
import org.commonlink.entity.ExportFileType
import org.commonlink.exception.AccountingExportErrorCode
import org.commonlink.exception.AccountingExportException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AccountingExportHistoryRow
import org.commonlink.repository.AccountingExportItemRepository
import org.commonlink.repository.AccountingExportProfileRepository
import org.commonlink.repository.AccountingExportRepository
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.PayoutProofFileInfo
import org.commonlink.repository.PayoutProofRepository
import org.commonlink.repository.StoredExportFile
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID

/**
 * Settings of an export (`POST /api/association/accounting/exports` body, `GET …/exports/preview` query).
 *
 * @property format [AccountingExportService.BASICOMPTA_KEY] or the id of one of the association's export profiles.
 * @property type Directions exported.
 * @property campaignId One campaign of the association, or null for every campaign.
 * @property period Period exported.
 * @property from First day (inclusive, Europe/Paris) of a [AccountingExportPeriod.CUSTOM] period; ignored otherwise.
 * @property to Last day (inclusive, Europe/Paris) of a [AccountingExportPeriod.CUSTOM] period; ignored otherwise.
 * @property withProofs Whether to join the payouts' proof files (`.zip`).
 * @property baseline Whether the front asks for a reference export (sprint §0.4); validated by the service.
 */
data class AccountingExportRequest(
    val format: String,
    val type: AccountingExportOperationType,
    val campaignId: UUID?,
    val period: AccountingExportPeriod,
    val from: LocalDate?,
    val to: LocalDate?,
    val withProofs: Boolean,
    val baseline: Boolean,
)

/**
 * Counter of the export window.
 *
 * @property count Operations the settings select.
 * @property fileCount Export files they would produce: 0 without operation, 1 for a custom format, the BasiCompta split
 *   otherwise ([BasiComptaFormat.fileCount]). Proofs never change it (they go into the same `.zip`).
 */
data class AccountingExportPreview(val count: Int, val fileCount: Int)

/**
 * A generated (or re-downloaded) export.
 *
 * @property exportId Id of the history row.
 * @property operationCount Operations in the file.
 * @property fileName Name to save the file under.
 * @property contentType MIME type of [content].
 * @property content The stored bytes, unchanged.
 */
class AccountingExportFile(
    val exportId: UUID,
    val operationCount: Int,
    val fileName: String,
    val contentType: String,
    val content: ByteArray,
)

/**
 * Export engine of the accounting page (accounting-export sprint EXP-5, §0.4-§0.6): selects the operations, writes the
 * file, stores it as-is in the history (`accounting_exports`, re-downloaded byte for byte) and records the exported
 * operations (`accounting_export_items`).
 *
 * **Selection** reuses [AccountingOperationService.loadOperations] (same rows, same resolution as the accounting page),
 * then filters by direction and, for [AccountingExportPeriod.SINCE], keeps the operations no baseline export contained
 * yet ([AccountingOperation.isNew]: tracked per operation, never by comparing dates, so an operation confirmed after an
 * export but dated before it is exported by the next « since » export). Periods are Europe/Paris days:
 * [AccountingExportPeriod.LAST_MONTH] = previous calendar month, [AccountingExportPeriod.YEAR] = current calendar year,
 * [AccountingExportPeriod.CUSTOM] = `from`..`to` inclusive (both required). Rows are written in [ExportOrder].
 *
 * **Baseline** (§0.4): while the association has no export at all, every export is a baseline (first export), whatever
 * the request says. Afterwards `baseline: true` is accepted only for « since the last export, both directions, every
 * campaign »; otherwise 422 [AccountingExportErrorCode.EXPORT_BASELINE_NOT_ALLOWED]. The spec's fourth condition
 * (« format = default format ») is **not** checked: the default format is a browser preference (§0.7) the server never
 * sees. Items are recorded for every export (one per operation, the documented meaning of `operation_count`); only those
 * of baseline exports stop operations from being new.
 *
 * **Concurrency**: [export] first locks the association's row ([AccountingExportRepository.lockAssociationForExport]),
 * then reads « any export yet? » and the « new » flags, so two simultaneous exports of one association run one after
 * the other: the second sees the first's baseline and items, never two first exports, never the same « new »
 * operations twice in two baselines.
 *
 * **Formats**: [BASICOMPTA_KEY] goes through [ExportFormatWriter] like custom formats; its writer is delivered by EXP-6,
 * until then the export answers 501 [AccountingExportErrorCode.EXPORT_FORMAT_NOT_IMPLEMENTED] (preview works, it only
 * counts). A profile id of another association, or unknown, answers 404.
 *
 * **Packaging and names** (§0.6): `{slug(format name)}-{AAAA-MM}.{ext}`, month of the export day (Europe/Paris). The
 * file is delivered alone, unless the writer produced several files or proofs are joined: then
 * `{slug}-{AAAA-MM}.zip` with the file(s) at the root and a `justificatifs/` folder ([ExportZipBuilder],
 * [ProofFileNamer]). With proofs requested but none available the archive is still produced, with an empty folder:
 * the window announced a `.zip` (mock-up l.1124).
 *
 * **Memory**: the file is built in memory (it is stored as BYTEA). Proof files (≤ 10 MB each) are bounded as a whole
 * by [MAX_PROOFS_BYTES], checked from their stored sizes before any content is read (422
 * [AccountingExportErrorCode.EXPORT_PROOFS_TOO_LARGE], in preview too); their contents are then read in batches of
 * at most [PROOF_BATCH_BYTES], only for exported payouts, through projections that never enter the persistence
 * context.
 *
 * Retention of the stored files is out of this sprint (§0.5).
 */
@Service
class AccountingExportService(
    private val operationService: AccountingOperationService,
    private val exportRepository: AccountingExportRepository,
    private val itemRepository: AccountingExportItemRepository,
    private val profileRepository: AccountingExportProfileRepository,
    private val payoutProofRepository: PayoutProofRepository,
    private val campaignRepository: CampaignRepository,
    private val associationProfileRepository: AssociationProfileRepository,
    private val entityManager: EntityManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Source of « today » and of the export instant; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Format key of BasiCompta (`format` of the request, `format_key` of the history). */
        const val BASICOMPTA_KEY = "basicompta"

        /** Name of the BasiCompta format, copied into the history. */
        const val BASICOMPTA_NAME = "BasiCompta"

        /**
         * Largest total size of the proof files joined to one export (50 MiB). The archive, its copy into the
         * response and its BYTEA insert are all in memory; five maximum-size proofs, or a few hundred typical invoices,
         * fit.
         */
        const val MAX_PROOFS_BYTES = 50L * 1024 * 1024

        /** Largest total size of the proof contents read in one query. */
        const val PROOF_BATCH_BYTES = 16L * 1024 * 1024

        /** Largest `IN` list of one metadata query. */
        private const val IN_CHUNK = 1000
    }

    /** The format an export uses: BasiCompta or one of the association's profiles. */
    private sealed interface Format {
        val key: String
        val name: String
        val fileType: ExportFileType

        data object BasiCompta : Format {
            override val key = BASICOMPTA_KEY
            override val name = BASICOMPTA_NAME
            override val fileType = ExportFileType.XLSX
        }

        class Custom(val profile: AccountingExportProfile) : Format {
            override val key = profile.id.toString()
            override val name = profile.name
            override val fileType = profile.fileType
        }
    }

    /** Resolved settings: the operations to write, in [ExportOrder], and what the history copies. */
    private class Selection(
        val format: Format,
        val campaignName: String?,
        val from: LocalDate?,
        val to: LocalDate?,
        val baseline: Boolean,
        val operations: List<AccountingOperation>,
        val proofs: List<PayoutProofFileInfo>,
    )

    /**
     * Counter of the export window for [request]: operations selected and files produced. Same validation as
     * [export] (dates, format, campaign, baseline rule, proof size bound) except that 0 operations is a valid answer.
     *
     * @param userId The association user (`principal.username`).
     * @throws AccountingExportException (422) see [AccountingExportErrorCode].
     * @throws NotFoundException (404) when the profile or the campaign is not the association's.
     * @throws UserNotFoundException (404) when [userId] has no association profile.
     */
    @Transactional(readOnly = true)
    fun preview(userId: UUID, request: AccountingExportRequest): AccountingExportPreview {
        val associationId = resolveAssociationId(userId)
        val selection = select(associationId, request)
        val count = selection.operations.size
        val fileCount = when {
            count == 0 -> 0
            selection.format is Format.BasiCompta -> BasiComptaFormat.fileCount(count)
            else -> 1
        }
        log.debug("Export preview for association {}: {} operations, {} files", associationId, count, fileCount)
        return AccountingExportPreview(count, fileCount)
    }

    /**
     * Generates the export of [request], stores it in the history (with one item per operation) and returns the file.
     * See the class doc for selection, baseline, concurrency, packaging and limits.
     *
     * @param userId The association user (`principal.username`), recorded as the export's author.
     * @throws AccountingExportException 422 (see [AccountingExportErrorCode], including 0 operations) or 501
     *   (BasiCompta until EXP-6).
     * @throws NotFoundException (404) when the profile or the campaign is not the association's.
     * @throws UserNotFoundException (404) when [userId] has no association profile.
     */
    @Transactional
    fun export(userId: UUID, request: AccountingExportRequest): AccountingExportFile {
        val associationId = resolveAssociationId(userId)
        exportRepository.lockAssociationForExport(associationId)
        val selection = select(associationId, request)
        val writer = writerFor(selection.format)
        if (selection.operations.isEmpty()) {
            throw AccountingExportException(AccountingExportErrorCode.EXPORT_NO_OPERATIONS, "No operation matches the export settings")
        }

        val createdAt = Instant.now(clock).truncatedTo(ChronoUnit.MICROS)
        val baseName = ExportFileNames.baseName(selection.format.name, AccountingOperationService.dayOf(createdAt))
        val files = writer.write(selection.operations, baseName)
        check(files.isNotEmpty()) { "Export writer produced no file" }
        val packaged = if (files.size == 1 && !request.withProofs) {
            files.single()
        } else {
            ExportFile("$baseName.zip", ExportContentTypes.ZIP, zip(files, selection, request.withProofs, createdAt))
        }

        val export = AccountingExport(
            associationId = associationId,
            createdAt = createdAt,
            createdBy = userId,
            formatKey = selection.format.key,
            formatName = selection.format.name,
            fileType = selection.format.fileType,
            operationType = request.type,
            campaignId = request.campaignId,
            campaignName = selection.campaignName,
            period = request.period,
            periodFrom = selection.from,
            periodTo = selection.to,
            withProofs = request.withProofs,
            baseline = selection.baseline,
            operationCount = selection.operations.size,
            fileName = packaged.name,
            contentType = packaged.contentType,
            content = packaged.content,
            sizeBytes = packaged.content.size.toLong(),
        )
        // persist, not save(): the id is assigned, so save() would merge — a SELECT plus a copy of the file.
        entityManager.persist(export)
        entityManager.flush()
        itemRepository.insertItems(export.id, selection.operations.map { it.kind to it.id })

        log.info(
            "Accounting export {} for association {}: {} operations, format {}, type {}, period {}, baseline {}, proofs {}, {} bytes",
            export.id, associationId, export.operationCount, export.formatKey, export.operationType, export.period,
            export.baseline, selection.proofs.size, export.sizeBytes,
        )
        return AccountingExportFile(export.id, export.operationCount, export.fileName, export.contentType, export.content)
    }

    /**
     * Export history of the association of [userId], newest first, without the files (not paginated: the front sorts
     * the whole list, sprint Q1).
     *
     * @throws UserNotFoundException (404) when [userId] has no association profile.
     */
    @Transactional(readOnly = true)
    fun history(userId: UUID): List<AccountingExportHistoryRow> =
        exportRepository.findHistory(resolveAssociationId(userId))

    /**
     * The stored file of export [exportId], byte for byte as first downloaded.
     *
     * @throws NotFoundException (404) when the export does not exist or belongs to another association.
     * @throws UserNotFoundException (404) when [userId] has no association profile.
     */
    @Transactional(readOnly = true)
    fun file(userId: UUID, exportId: UUID): AccountingExportFile {
        val associationId = resolveAssociationId(userId)
        val stored: StoredExportFile = exportRepository.findFile(exportId, associationId)
            ?: throw NotFoundException("Accounting export not found: $exportId")
        log.debug("Accounting export {} re-downloaded by association {}", exportId, associationId)
        return AccountingExportFile(stored.id, stored.operationCount, stored.fileName, stored.contentType, stored.content)
    }

    /**
     * Validates [request] for [associationId] and selects its operations (see the class doc), in this order: period
     * dates (422), format (404), campaign (404), baseline rule (422), operations, proof size bound (422).
     */
    private fun select(associationId: UUID, request: AccountingExportRequest): Selection {
        val (from, to) = bounds(request)
        val format = resolveFormat(associationId, request.format)
        val campaignName = request.campaignId?.let { id ->
            campaignRepository.findByIdAndAssociationId(id, associationId)
                .orElseThrow { NotFoundException("Campaign not found: $id") }
                .name
        }
        val baseline = if (exportRepository.existsByAssociationId(associationId)) {
            if (request.baseline && !baselineAllowed(request)) {
                throw AccountingExportException(
                    AccountingExportErrorCode.EXPORT_BASELINE_NOT_ALLOWED,
                    "A reference export must cover every operation never exported, both directions, every campaign",
                )
            }
            request.baseline
        } else {
            true
        }

        val operations = operationService.loadOperations(associationId, request.campaignId, from, to)
            .filter { accepts(request.type, it) && (request.period != AccountingExportPeriod.SINCE || it.isNew) }
            .sortedWith(ExportOrder)
        val proofs = if (request.withProofs) proofFiles(operations) else emptyList()
        return Selection(format, campaignName, from, to, baseline, operations, proofs)
    }

    /** « Since the last export, both directions, every campaign »: the only settings a later baseline may have (§0.4). */
    private fun baselineAllowed(request: AccountingExportRequest): Boolean =
        request.period == AccountingExportPeriod.SINCE &&
            request.type == AccountingExportOperationType.BOTH &&
            request.campaignId == null

    /** Whether [operation] has a direction [type] exports. */
    private fun accepts(type: AccountingExportOperationType, operation: AccountingOperation): Boolean = when (type) {
        AccountingExportOperationType.BOTH -> true
        AccountingExportOperationType.IN -> operation.direction == AccountingDirection.IN
        AccountingExportOperationType.OUT -> operation.direction == AccountingDirection.OUT
    }

    /**
     * Inclusive Europe/Paris bounds of the period of [request] (null = unbounded), also stored in the history:
     * none for SINCE and ALL, the previous calendar month, the current calendar year (1 January – 31 December), or the
     * custom bounds.
     *
     * @throws AccountingExportException (422) when a custom bound is missing or from > to.
     */
    private fun bounds(request: AccountingExportRequest): Pair<LocalDate?, LocalDate?> {
        val today = LocalDate.ofInstant(clock.instant(), AccountingOperationService.ZONE)
        return when (request.period) {
            AccountingExportPeriod.SINCE, AccountingExportPeriod.ALL -> null to null
            AccountingExportPeriod.LAST_MONTH -> YearMonth.from(today).minusMonths(1).let { it.atDay(1) to it.atEndOfMonth() }
            AccountingExportPeriod.YEAR -> LocalDate.of(today.year, 1, 1) to LocalDate.of(today.year, 12, 31)
            AccountingExportPeriod.CUSTOM -> {
                val from = request.from
                val to = request.to
                if (from == null || to == null) {
                    throw AccountingExportException(
                        AccountingExportErrorCode.EXPORT_PERIOD_DATES_REQUIRED, "Custom period needs from and to",
                    )
                }
                if (from.isAfter(to)) {
                    throw AccountingExportException(AccountingExportErrorCode.EXPORT_PERIOD_DATES_INVERTED, "from must not be after to")
                }
                from to to
            }
        }
    }

    /**
     * [Format] of the request's `format`: [BASICOMPTA_KEY] (case-insensitive) or a profile id of [associationId].
     *
     * @throws IllegalArgumentException (400) when [key] is neither BasiCompta nor a UUID.
     * @throws NotFoundException (404) when the profile does not exist or belongs to another association.
     */
    private fun resolveFormat(associationId: UUID, key: String): Format {
        val trimmed = key.trim()
        if (trimmed.lowercase(Locale.ROOT) == BASICOMPTA_KEY) return Format.BasiCompta
        val profileId = UUID.fromString(trimmed)
        val profile = profileRepository.findByIdAndAssociationId(profileId, associationId)
            .orElseThrow { NotFoundException("Export profile not found: $profileId") }
        return Format.Custom(profile)
    }

    /**
     * Writer of [format]: CSV/TSV or XLSX from the profile's columns.
     *
     * @throws AccountingExportException (501) for BasiCompta, whose writer is EXP-6.
     */
    private fun writerFor(format: Format): ExportFormatWriter = when (format) {
        is Format.Custom -> when (format.profile.fileType) {
            ExportFileType.XLSX -> XlsxExportWriter(format.profile.columns)
            ExportFileType.CSV, ExportFileType.TSV ->
                CsvExportWriter(format.profile.fileType, format.profile.separator, format.profile.columns)
        }
        Format.BasiCompta -> throw AccountingExportException(
            AccountingExportErrorCode.EXPORT_FORMAT_NOT_IMPLEMENTED, "The BasiCompta format is not available yet",
        )
    }

    /**
     * File metadata of the proofs of the exported payouts that have a file, in export order.
     *
     * @throws AccountingExportException (422) when their total size exceeds [MAX_PROOFS_BYTES].
     */
    private fun proofFiles(operations: List<AccountingOperation>): List<PayoutProofFileInfo> {
        val payoutIds = operations.filter { it.kind == AccountingOperationKind.PAYOUT && it.proof?.fileName != null }.map { it.id }
        if (payoutIds.isEmpty()) return emptyList()
        val byPayout = payoutIds.chunked(IN_CHUNK)
            .flatMap { payoutProofRepository.findFileInfoByPayoutIdIn(it) }
            .associateBy { it.payoutId }
        val proofs = payoutIds.mapNotNull { byPayout[it] }
        val total = proofs.sumOf { it.sizeBytes }
        if (total > MAX_PROOFS_BYTES) {
            throw AccountingExportException(
                AccountingExportErrorCode.EXPORT_PROOFS_TOO_LARGE,
                "Proof files total $total bytes, above the $MAX_PROOFS_BYTES bytes limit",
            )
        }
        return proofs
    }

    /**
     * The `.zip` of an export: [files] at the root, then (when [withProofs]) the `justificatifs/` folder with the proof
     * files of [selection], read in batches of at most [PROOF_BATCH_BYTES].
     */
    private fun zip(files: List<ExportFile>, selection: Selection, withProofs: Boolean, createdAt: Instant): ByteArray {
        val archive = ExportZipBuilder(createdAt)
        files.forEach { archive.addRootFile(it.name, it.content) }
        if (withProofs) {
            archive.addProofsFolder()
            val namer = ProofFileNamer()
            val operationsById = selection.operations.filter { it.kind == AccountingOperationKind.PAYOUT }.associateBy { it.id }
            batches(selection.proofs).forEach { batch ->
                val contents = payoutProofRepository.findFileContentByPayoutIdIn(batch.map { it.payoutId })
                    .associate { it.payoutId to it.content }
                batch.forEach { info ->
                    val content = contents[info.payoutId] ?: return@forEach // proof file removed meanwhile
                    val operation = operationsById.getValue(info.payoutId)
                    val name = namer.name(operation.proof?.reference, operation.publicRef, operation.id, info.fileName, info.contentType)
                    archive.addProof(name, content)
                }
            }
        }
        return archive.finish()
    }

    /** [proofs] split, in order, into runs whose total size stays within [PROOF_BATCH_BYTES] (one file at least). */
    private fun batches(proofs: List<PayoutProofFileInfo>): List<List<PayoutProofFileInfo>> {
        val result = mutableListOf<MutableList<PayoutProofFileInfo>>()
        var size = 0L
        proofs.forEach { proof ->
            if (result.isEmpty() || size + proof.sizeBytes > PROOF_BATCH_BYTES) {
                result += mutableListOf<PayoutProofFileInfo>()
                size = 0
            }
            result.last() += proof
            size += proof.sizeBytes
        }
        return result
    }

    /** Association profile id of the association user [userId] (`principal.username` is the User id). */
    private fun resolveAssociationId(userId: UUID): UUID =
        associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
            .id!!
}
