package org.commonlink.service.accounting

import org.commonlink.entity.AccountingOperationKind
import org.commonlink.repository.PayoutProofSummary
import org.commonlink.service.DonorDisplayName
import org.commonlink.util.SortKey
import java.math.BigDecimal
import java.text.Collator
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

/** Direction of an accounting operation: a receipt (donation) or an expense (payout). */
enum class AccountingDirection { IN, OUT }

/** Direction of an [AccountingOperationKind]: donations are receipts, payouts expenses. */
val AccountingOperationKind.direction: AccountingDirection
    get() = when (this) {
        AccountingOperationKind.DONATION -> AccountingDirection.IN
        AccountingOperationKind.PAYOUT -> AccountingDirection.OUT
    }

/**
 * One accounting operation of an association (sprint §0.2): a confirmed donation arrived on the association's account
 * (receipt; a HelloAsso donation not paid out yet is incomplete and is not an operation until it arrives) or a CONFIRMED
 * payout (expense), with everything the accounting page and the export files show, already resolved server side.
 *
 * @property id Internal id of the donation or payout (the payout id is the one the proof endpoints take).
 * @property publicRef Public reference of the operation (« N° d'opération »); null when the operation has none.
 * @property confirmedAt Confirmation instant: the operation's date.
 * @property date [confirmedAt] as a Europe/Paris day, the date displayed and exported (« Date d'opération »).
 * @property paymentDate Europe/Paris day the money was credited to or debited from the association's account
 *   (« Date de paiement »): HelloAsso's payout date for a HelloAsso donation (see
 *   [org.commonlink.repository.DonationRepository.findAccountingRows]), [date] for any other donation and for a payout
 *   (confirmed once Bridge executed it).
 * @property label « Don » for a donation, the payout's label for a payout.
 * @property who Donor as the campaign Donors tab shows them (« Anonyme » when anonymous), or the payee's name.
 * @property receipt Tax receipt number of a donation, null when none was issued (always null for a payout).
 * @property ledgerCode Account (« Compte comptable »), see [AccountingCategoryResolver].
 * @property accountLabel Official label of the account, null when no account of the reference table matches.
 * @property category Plain category shown on screen (« Non classé » when no account matches).
 * @property amount Positive amount in euros; the sign is carried by [kind].
 * @property proof Metadata of the payout's proof, null when it has none (always null for a donation).
 * @property isNew Whether no baseline export of the association contained the operation yet (sprint §0.4); true for
 *   every operation while the association has never exported.
 */
data class AccountingOperation(
    val kind: AccountingOperationKind,
    val id: UUID,
    val publicRef: UUID?,
    val confirmedAt: Instant,
    val date: LocalDate,
    val paymentDate: LocalDate,
    val label: String,
    val who: String,
    val receipt: String?,
    val campaignId: UUID,
    val campaignName: String,
    val ledgerCode: String,
    val accountLabel: String?,
    val category: String,
    val amount: BigDecimal,
    val proof: PayoutProofSummary?,
    val isNew: Boolean,
) {
    /** Direction of the operation. */
    val direction: AccountingDirection get() = kind.direction

    /** Text of the « Opération » column, also its sort key: « Don · donor » or « label · payee » (mock-up l.1005). */
    val operationText: String
        get() = "$label $who"

    companion object {
        /** Label of every donation (sprint §0.2), on screen and in the files. */
        const val DONATION_LABEL = "Don"

        /**
         * Name of a donor as the association sees it: the campaign Donors tab rule, reused as is
         * ([DonorDisplayName.forAssociation]). Applied before any search or sort so that an anonymous donor's hidden
         * name can neither be searched nor inferred from its sort position.
         */
        fun donorName(displayName: String?, anonymous: Boolean): String =
            DonorDisplayName.forAssociation(displayName, anonymous)
    }
}

/**
 * Direction filter of the operations table (« Tout / Recettes / Dépenses »), `type` query parameter — named like the
 * export settings' `type` (BOTH / IN / OUT); `direction` is the sort direction on every sorted endpoint (D1).
 */
enum class AccountingDirectionFilter {
    ALL, IN, OUT;

    /** Whether [operation] passes this filter. */
    fun accepts(operation: AccountingOperation): Boolean = when (this) {
        ALL -> true
        IN -> operation.direction == AccountingDirection.IN
        OUT -> operation.direction == AccountingDirection.OUT
    }

    companion object {
        /** Parses the `type` query parameter, case-insensitively; anything else → [IllegalArgumentException]. */
        fun fromParam(value: String): AccountingDirectionFilter = parseParam(value, "type")
    }
}

/**
 * Sort columns of the operations table and their first direction on a click (mock-up `SORTS`, l.1003-1007):
 * date and amount newest/largest first, text columns A→Z.
 *
 * Parsed by [org.commonlink.util.SortParams.key] (anything else → 400).
 *
 * @property param Value of the `sort` query parameter.
 * @property descendingFirst Direction used when the request gives none.
 */
enum class AccountingSortKey(override val param: String, val descendingFirst: Boolean) : SortKey {
    DATE("date", true),
    OP("op", false),
    TYPE("type", false),
    AMOUNT("amount", true),
}

/** Bar width of the accounting chart: one bar per day for [WEEK] and [MONTH], one per month for [YEAR]. */
enum class AccountingChartScale {
    WEEK, MONTH, YEAR;

    companion object {
        /** Parses the `scale` query parameter, case-insensitively; anything else → [IllegalArgumentException]. */
        fun fromParam(value: String): AccountingChartScale = parseParam(value, "scale")
    }
}

private inline fun <reified E : Enum<E>> parseParam(value: String, name: String): E =
    enumValues<E>().firstOrNull { it.name.equals(value.trim(), ignoreCase = true) }
        ?: throw IllegalArgumentException("Invalid $name: $value")

/**
 * Search normalisation of the accounting page: case- and accent-insensitive matching without the PostgreSQL
 * `unaccent` extension (not installed, and creating it may need superuser rights on the hosting). Decomposes (NFD),
 * drops combining marks, expands the ligatures NFD keeps (œ, æ) and lower-cases: « Élève Œuvre » → « eleve oeuvre ».
 */
object AccountingSearch {

    private val COMBINING_MARKS = Regex("\\p{M}+")

    /** [text] folded for comparison. */
    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .lowercase(Locale.ROOT)
            .replace("œ", "oe")
            .replace("æ", "ae")

    /**
     * Whether [operation] matches the folded needle [foldedQuery]: a substring of its label, donor/payee, campaign
     * name or proof reference (mock-up l.1023), each field searched separately.
     */
    fun matches(operation: AccountingOperation, foldedQuery: String): Boolean =
        sequenceOf(operation.label, operation.who, operation.campaignName, operation.proof?.reference)
            .filterNotNull()
            .any { fold(it).contains(foldedQuery) }
}

/**
 * French « natural » text order of the mock-up (`Intl.Collator('fr', {sensitivity: 'base', numeric: true})`):
 * case and accents ignored ([Collator.PRIMARY]), digit runs compared by numeric value (« Facture 9 » before
 * « Facture 10 »). `java.text.Collator` has no numeric mode, hence the run splitting. A new instance per sort: the
 * collator is cloned, never shared between threads.
 */
class FrenchNaturalComparator : Comparator<String> {

    private val collator: Collator = Collator.getInstance(Locale.FRENCH).apply { strength = Collator.PRIMARY }

    override fun compare(a: String, b: String): Int {
        val left = runs(a)
        val right = runs(b)
        for (i in 0 until minOf(left.size, right.size)) {
            val x = left[i]
            val y = right[i]
            val c = if (x.first().isAsciiDigit() && y.first().isAsciiDigit()) compareNumbers(x, y) else collator.compare(x, y)
            if (c != 0) return c
        }
        return left.size.compareTo(right.size)
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'

    /** Splits [text] into maximal runs of ASCII digits and of other characters. */
    private fun runs(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        var start = 0
        for (i in 1..text.length) {
            if (i == text.length || text[i].isAsciiDigit() != text[start].isAsciiDigit()) {
                out += text.substring(start, i)
                start = i
            }
        }
        return out
    }

    /** Compares two digit runs by value, without overflow: leading zeros dropped, then length, then digits. */
    private fun compareNumbers(x: String, y: String): Int {
        val a = x.trimStart('0')
        val b = y.trimStart('0')
        return if (a.length != b.length) a.length.compareTo(b.length) else a.compareTo(b)
    }
}
