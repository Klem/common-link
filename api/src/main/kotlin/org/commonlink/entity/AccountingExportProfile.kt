package org.commonlink.entity

import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

/**
 * One piece of information a custom export format can put in a column (accounting-export sprint §0.6, EXP-4), in the
 * order of the format editor's « + » menu (mock-up `FIELDS`, plus [receipt] and [accountLabel], Q14, and [paymentDate],
 * asked by BasiCompta in December 2026). The export engine (EXP-5) renders one cell per operation and per column from
 * these semantics (operation = confirmed donation arrived on the association's account,
 * i.e. receipt, or confirmed payout, i.e. expense; sprint §0.2).
 *
 * The constants are deliberately named after their wire key (camelCase, as the front sends them): the JSON of the
 * REST API (Jackson 3) and the JSONB of `accounting_export_profiles.columns_json` both use [name], so no annotation
 * can make the two disagree. Never rename a constant: stored profiles reference it.
 */
@Suppress("EnumEntryName")
enum class ExportField {
    /** Operation day, Europe/Paris, from its confirmation instant (mock-up label « Date »). */
    date,

    /**
     * Day the money reached or left the association's account, Europe/Paris (« Date de paiement »): HelloAsso's payout
     * date for a HelloAsso donation, the operation day otherwise ([org.commonlink.service.accounting.AccountingOperation.paymentDate]).
     */
    paymentDate,

    /** « Recette » for a donation, « Dépense » for a payout (« Recette ou dépense »). */
    kind,

    /** Amount, negative for an expense, positive for a receipt (« Montant (+/−) »). */
    amount,

    /** Amount of a receipt; empty for an expense (« Montant recette »). */
    inAmt,

    /** Amount of an expense, positive; empty for a receipt (« Montant dépense »). */
    outAmt,

    /** « Don » for a donation, the payout's label for an expense (« Libellé »). */
    label,

    /** Donor display name as on the Donors tab (« Anonyme » when anonymous) or payee name (« Donateur ou bénéficiaire »). */
    who,

    /** Tax receipt number (`AAAA-NNNN`) of a donation; empty without receipt and for an expense (« N° reçu fiscal »). */
    receipt,

    /** Campaign name (« Campagne »). */
    camp,

    /** Resolved category: simple label of the accounting category, else its official label, else « Non classé » (« Catégorie »). */
    cat,

    /** Ledger account: `7541` for a donation, prefix before `-` of the payout type code (« Compte comptable »). */
    code,

    /** Official label of the ledger account from the accounting category table; empty when unknown (« Libellé du compte »). */
    accountLabel,

    /** Reference of the payout's proof; empty for a donation or without proof (« Réf. justificatif »). */
    ref,

    /** Operation public reference (`publicRef` of the donation or payout); empty when absent (« N° d'opération »). */
    id,
}

/**
 * One column of a custom export format: the [field] it renders under the [header] the association chose.
 *
 * @property field Information rendered in the column.
 * @property header Column header written in the file's first row (trimmed, non-blank).
 */
data class ExportProfileColumn(val field: ExportField, val header: String)

/**
 * A custom export format (« Créer mon format ») saved by an association (`accounting_export_profiles`, V105): a name,
 * a file type and ordered columns. Validation lives in
 * [org.commonlink.service.accounting.AccountingExportProfileService]; the database guards the case-insensitive unique
 * name per association (`uq_accounting_export_profiles_association_name`), the file type and the separator rule.
 *
 * Exports copy the profile's name and id (`accounting_exports.format_name` / `format_key`, no FK): deleting or renaming
 * a profile never alters the history.
 *
 * [columns] is stored as JSONB through a `String` field typed `SqlTypes.JSON` (same mapping as
 * [OnchainJob.payloadJson]): the JSON text is written as-is, and (de)serialized explicitly here rather than through a
 * Hibernate JSON mapping of a generic Kotlin list (see [StringListJsonConverter] for why that is avoided).
 *
 * @param columns Initial ordered columns.
 * @property name Format name, trimmed, at most 100 characters.
 * @property fileType File type of the generated file.
 * @property separator `;` or `,` for a [ExportFileType.CSV] profile, null otherwise.
 */
@Entity
@Table(name = "accounting_export_profiles")
class AccountingExportProfile(

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID = UUID.randomUUID(),

    @Column(name = "association_id", nullable = false, updatable = false)
    val associationId: UUID,

    @Column(name = "name", nullable = false, length = 100)
    var name: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "file_type", nullable = false, length = 10)
    var fileType: ExportFileType,

    @Column(name = "csv_separator", length = 1)
    var separator: String?,

    columns: List<ExportProfileColumn>,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
) {

    /**
     * Optimistic-locking version (`accounting_export_profiles.version`, V106), bumped by Hibernate on every update.
     * Null until the first persist: with a pre-assigned [id], a null version is what makes Spring Data `save` persist
     * a new profile instead of merging it. Written by Hibernate only (unit tests set it to stand for a stored row);
     * the service compares it with the version the client read and refuses a stale update (409
     * `EXPORT_PROFILE_CONFLICT`).
     */
    @Version
    @Column(name = "version", nullable = false)
    var version: Long? = null

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "columns_json", nullable = false, columnDefinition = "jsonb")
    private var columnsJson: String = encodeColumns(columns)

    /** Ordered columns of the format, decoded from / encoded to the JSONB column on each access. */
    var columns: List<ExportProfileColumn>
        get() = decodeColumns(columnsJson)
        set(value) {
            columnsJson = encodeColumns(value)
        }

    companion object {
        private val MAPPER = ObjectMapper()

        /** JSON array `[{"field": "<ExportField.name>", "header": "…"}]` of [columns], in order. */
        fun encodeColumns(columns: List<ExportProfileColumn>): String =
            MAPPER.writeValueAsString(columns.map { mapOf("field" to it.field.name, "header" to it.header) })

        /**
         * Inverse of [encodeColumns].
         *
         * @throws IllegalStateException when the stored JSON is not an array of `{field, header}` with known fields
         *   (never written by this application; an [IllegalArgumentException] would be mistaken for a client error).
         */
        fun decodeColumns(json: String): List<ExportProfileColumn> {
            val node = MAPPER.readTree(json)
            check(node.isArray) { "accounting_export_profiles.columns_json is not an array" }
            return node.map { column ->
                val field = column.path("field").asText()
                val header = column.path("header")
                check(header.isTextual) { "accounting_export_profiles.columns_json: header missing" }
                ExportProfileColumn(
                    ExportField.entries.firstOrNull { it.name == field }
                        ?: error("accounting_export_profiles.columns_json: unknown field '$field'"),
                    header.asText(),
                )
            }
        }
    }
}
