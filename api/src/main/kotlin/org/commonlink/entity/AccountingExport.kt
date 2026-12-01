package org.commonlink.entity

import jakarta.persistence.Basic
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * File type of an export format; values mirror the `accounting_exports_file_type_check` (V104) and
 * `accounting_export_profiles_file_type_check` (V105) constraints: a new value needs both.
 */
enum class ExportFileType { XLSX, CSV, TSV }

/**
 * Operations an export covers: both directions, receipts (donations) only or expenses (payouts) only. Values mirror
 * the `accounting_exports_operation_type_check` constraint (V104).
 */
enum class AccountingExportOperationType { BOTH, IN, OUT }

/**
 * Period an export covers (accounting-export sprint, EXP-5): operations never exported in a baseline export
 * ([SINCE]), previous calendar month, current calendar year, everything, or custom inclusive bounds; Europe/Paris.
 * Values mirror the `accounting_exports_period_check` constraint (V104).
 */
enum class AccountingExportPeriod { SINCE, LAST_MONTH, YEAR, ALL, CUSTOM }

/**
 * Kind of an accounting operation: a confirmed [Donation] (receipt) or a confirmed [Payout] (expense). Values mirror
 * the `accounting_export_items_operation_kind_check` constraint (V104).
 */
enum class AccountingOperationKind { DONATION, PAYOUT }

/**
 * One accounting export an association downloaded (`accounting_exports`, V104), with the generated file stored as-is
 * so it is re-downloaded byte for byte. Written by the export engine (EXP-5); read-only before that.
 *
 * Format, campaign and period are **copied** at export time: deleting a custom format or a campaign leaves the
 * history readable ([formatKey] has no foreign key, [campaignId] is set to null by the database while
 * [campaignName] keeps the name).
 *
 * [content] is annotated LAZY like [AssociationDocument.content], but without Hibernate bytecode enhancement (not
 * enabled in this build) the hint is ignored: loading the entity loads the file. Listing paths therefore never load
 * the entity — they use projections of [org.commonlink.repository.AccountingExportRepository].
 *
 * @property formatKey `basicompta` or the id of the association's export profile (EXP-4), as text.
 * @property formatName Name of the format at export time (« BasiCompta » or the profile's name).
 * @property fileType File type of the format; the stored file itself may be a `.zip` ([fileName], [contentType]).
 * @property periodFrom Inclusive first day (Europe/Paris) of the exported period, if it has one.
 * @property periodTo Inclusive last day (Europe/Paris) of the exported period, if it has one.
 * @property baseline Whether this is a reference export: its operations stop being « new » (sprint §0.4).
 * @property operationCount Number of operations in the file (one [AccountingExportItem] each).
 */
@Entity
@Table(name = "accounting_exports")
class AccountingExport(

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID = UUID.randomUUID(),

    @Column(name = "association_id", nullable = false, updatable = false)
    val associationId: UUID,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    /** The association user (User id) who ran the export. */
    @Column(name = "created_by", nullable = false, updatable = false)
    val createdBy: UUID,

    @Column(name = "format_key", nullable = false, updatable = false, length = 64)
    val formatKey: String,

    @Column(name = "format_name", nullable = false, updatable = false, length = 100)
    val formatName: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "file_type", nullable = false, updatable = false, length = 10)
    val fileType: ExportFileType,

    @Enumerated(EnumType.STRING)
    @Column(name = "operation_type", nullable = false, updatable = false, length = 10)
    val operationType: AccountingExportOperationType,

    /** Exported campaign, or null for every campaign (or once the campaign is deleted, see [campaignName]). */
    @Column(name = "campaign_id")
    val campaignId: UUID? = null,

    /** Name of the exported campaign at export time; null when the export covered every campaign. */
    @Column(name = "campaign_name", updatable = false, length = 255)
    val campaignName: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "period", nullable = false, updatable = false, length = 20)
    val period: AccountingExportPeriod,

    @Column(name = "period_from", updatable = false)
    val periodFrom: LocalDate? = null,

    @Column(name = "period_to", updatable = false)
    val periodTo: LocalDate? = null,

    /** Whether the payment proofs were joined to the file (`.zip`). */
    @Column(name = "with_proofs", nullable = false, updatable = false)
    val withProofs: Boolean,

    @Column(name = "baseline", nullable = false, updatable = false)
    val baseline: Boolean,

    @Column(name = "operation_count", nullable = false, updatable = false)
    val operationCount: Int,

    /** Name of the downloaded file, e.g. `basicompta-2026-11.xlsx`. */
    @Column(name = "file_name", nullable = false, updatable = false, length = 255)
    val fileName: String,

    /** MIME type of [content]. */
    @Column(name = "content_type", nullable = false, updatable = false, length = 100)
    val contentType: String,

    /** The generated file (BYTEA), as downloaded. See the class doc on laziness. */
    @Basic(fetch = FetchType.LAZY)
    @Column(name = "content", nullable = false, updatable = false)
    val content: ByteArray,

    /** Size of [content] in bytes. */
    @Column(name = "size_bytes", nullable = false, updatable = false)
    val sizeBytes: Long,
)
