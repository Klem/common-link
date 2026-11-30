package org.commonlink.service.accounting

import org.commonlink.entity.AccountingExportProfile
import org.commonlink.entity.ExportField
import org.commonlink.entity.ExportFileType
import org.commonlink.entity.ExportProfileColumn
import org.commonlink.exception.ExportProfileConflictException
import org.commonlink.exception.ExportProfileErrorCode
import org.commonlink.exception.ExportProfileInvalidException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AccountingExportProfileRepository
import org.commonlink.repository.AssociationProfileRepository
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * A custom export format as submitted by the format editor, before validation. Name, columns and headers are nullable
 * so that a missing value gets its own 422 code rather than a generic 400 (see [AccountingExportProfileService]).
 *
 * @property name Format name, trimmed by the service.
 * @property fileType File type.
 * @property separator `;` or `,` for [ExportFileType.CSV], null otherwise.
 * @property columns Ordered columns.
 */
data class ExportProfileDraft(
    val name: String?,
    val fileType: ExportFileType,
    val separator: String?,
    val columns: List<ExportProfileDraftColumn>?,
)

/**
 * One submitted column of an [ExportProfileDraft].
 *
 * @property field Information rendered in the column.
 * @property header Column header, trimmed by the service.
 */
data class ExportProfileDraftColumn(val field: ExportField, val header: String?)

/**
 * Custom export formats (« Créer mon format ») of the authenticated association (accounting-export sprint §0.6, EXP-4):
 * list, create, update, delete. Every operation is scoped to the caller's association: another association's profile
 * is indistinguishable from an unknown one (404).
 *
 * **Validation** (server mirror of the format editor, rule 8), first failing rule wins, in the order of
 * [ExportProfileErrorCode]:
 * 1. trimmed name non-empty, at most [MAX_NAME_LENGTH] characters, unique case-insensitively among the association's
 *    other profiles (an update may keep its own name, in any case);
 * 2. at least one column;
 * 3. each trimmed header non-empty, at most [MAX_HEADER_LENGTH] characters, headers unique case-insensitively;
 * 4. each field at most once (hence at most 14 columns);
 * 5. separator required and `;` or `,` for CSV, absent (null) for XLSX and TSV.
 *
 * Name and headers are stored trimmed. Lengths count UTF-16 code units, like JavaScript's `String.length` in the
 * editor. The unique index `uq_accounting_export_profiles_association_name` (V105) is the real guard against two
 * concurrent saves: its violation maps to the same [ExportProfileErrorCode.EXPORT_PROFILE_NAME_TAKEN].
 *
 * **Concurrent edits**: an update carries the version the client read (`@Version`, V106); a stale one is refused
 * with 409 `EXPORT_PROFILE_CONFLICT` instead of overwriting the other edit (see [update]).
 *
 * Deleting a profile leaves `accounting_exports` untouched: the history copies the format's name (§0.5).
 */
@Service
class AccountingExportProfileService(
    private val profileRepository: AccountingExportProfileRepository,
    private val associationProfileRepository: AssociationProfileRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /**
         * Longest format name. Equals `accounting_exports.format_name` (VARCHAR(100), V104), which copies the name at
         * export time, and `accounting_export_profiles.name` (V105).
         */
        const val MAX_NAME_LENGTH = 100

        /** Longest column header. */
        const val MAX_HEADER_LENGTH = 100

        /** Separators a CSV profile may use. */
        val CSV_SEPARATORS = setOf(";", ",")

        /** Unique index on `(association_id, lower(name))` (V105). */
        const val NAME_INDEX = "uq_accounting_export_profiles_association_name"

        /**
         * Whether [ex] is a violation of [NAME_INDEX], by Hibernate's constraint name or, failing that, the messages of
         * its cause chain (PostgreSQL names the index in « duplicate key value violates unique constraint »).
         */
        fun violatesNameIndex(ex: DataIntegrityViolationException): Boolean =
            generateSequence<Throwable>(ex) { it.cause }.take(10).any { cause ->
                (cause as? org.hibernate.exception.ConstraintViolationException)
                    ?.constraintName?.equals(NAME_INDEX, ignoreCase = true) == true ||
                    cause.message?.contains(NAME_INDEX, ignoreCase = true) == true
            }
    }

    /**
     * The association's profiles, sorted by name case-insensitively (then by id).
     *
     * @param userId The association user (`principal.username`).
     * @throws UserNotFoundException when [userId] has no association profile (404).
     */
    @Transactional(readOnly = true)
    fun list(userId: UUID): List<AccountingExportProfile> =
        profileRepository.findAllOfAssociation(resolveAssociationId(userId))

    /**
     * Creates a profile for the caller's association.
     *
     * @param userId The association user (`principal.username`).
     * @param draft The submitted format.
     * @return The saved profile.
     * @throws ExportProfileInvalidException (422) when a rule fails, see the class doc.
     * @throws UserNotFoundException when [userId] has no association profile (404).
     */
    @Transactional
    fun create(userId: UUID, draft: ExportProfileDraft): AccountingExportProfile {
        val associationId = resolveAssociationId(userId)
        val id = UUID.randomUUID()
        val valid = validate(associationId, id, draft)
        val now = Instant.now()
        val profile = AccountingExportProfile(
            id = id,
            associationId = associationId,
            name = valid.name,
            fileType = valid.fileType,
            separator = valid.separator,
            columns = valid.columns,
            createdAt = now,
            updatedAt = now,
        )
        val saved = saveAndFlush(profile)
        log.info("Export profile {} created for association {}", saved.id, associationId)
        return saved
    }

    /**
     * Replaces name, file type, separator and columns of one of the caller's profiles.
     *
     * Optimistic locking: [expectedVersion] is the `version` the client read. A different stored version means the
     * format was changed (or re-created) elsewhere since: refused before validation, so the user is told to reload
     * rather than to fix a form that no longer matches the stored format. `@Version` covers the remaining window, a
     * concurrent update committed between this check and the flush, mapped to the same 409.
     *
     * @param userId The association user (`principal.username`).
     * @param profileId The profile to update.
     * @param expectedVersion The profile's version as the client read it.
     * @param draft The submitted format.
     * @return The saved profile, with its new version.
     * @throws NotFoundException (404) when the profile does not exist or belongs to another association.
     * @throws ExportProfileConflictException (409) when [expectedVersion] is stale or a concurrent update won.
     * @throws ExportProfileInvalidException (422) when a rule fails, see the class doc.
     * @throws UserNotFoundException when [userId] has no association profile (404).
     */
    @Transactional
    fun update(userId: UUID, profileId: UUID, expectedVersion: Long, draft: ExportProfileDraft): AccountingExportProfile {
        val associationId = resolveAssociationId(userId)
        val profile = findOwned(profileId, associationId)
        if (profile.version != expectedVersion) {
            log.info(
                "Export profile {} update refused for association {}: version {} read, {} stored",
                profileId, associationId, expectedVersion, profile.version,
            )
            throw ExportProfileConflictException("Export profile was modified since it was read")
        }
        val valid = validate(associationId, profileId, draft)
        profile.name = valid.name
        profile.fileType = valid.fileType
        profile.separator = valid.separator
        profile.columns = valid.columns
        profile.updatedAt = Instant.now()
        val saved = saveAndFlush(profile)
        log.info("Export profile {} updated for association {}", saved.id, associationId)
        return saved
    }

    /**
     * Deletes one of the caller's profiles. Past exports made with it stay listed and downloadable
     * (`accounting_exports` keeps the format's name and id as copies, no foreign key).
     *
     * @param userId The association user (`principal.username`).
     * @param profileId The profile to delete.
     * @throws NotFoundException (404) when the profile does not exist or belongs to another association.
     * @throws UserNotFoundException when [userId] has no association profile (404).
     */
    @Transactional
    fun delete(userId: UUID, profileId: UUID) {
        val associationId = resolveAssociationId(userId)
        profileRepository.delete(findOwned(profileId, associationId))
        log.info("Export profile {} deleted for association {}", profileId, associationId)
    }

    /** A draft that passed every rule: trimmed name and headers, separator null unless CSV. */
    private data class ValidProfile(
        val name: String,
        val fileType: ExportFileType,
        val separator: String?,
        val columns: List<ExportProfileColumn>,
    )

    /**
     * Applies the rules of the class doc in order to [draft], for profile [profileId] (the id about to be inserted on
     * a creation) of [associationId].
     */
    private fun validate(associationId: UUID, profileId: UUID, draft: ExportProfileDraft): ValidProfile {
        val name = draft.name?.trim().orEmpty()
        if (name.isEmpty()) invalid(ExportProfileErrorCode.EXPORT_PROFILE_NAME_REQUIRED, "Name is required")
        if (name.length > MAX_NAME_LENGTH) {
            invalid(ExportProfileErrorCode.EXPORT_PROFILE_NAME_TOO_LONG, "Name exceeds $MAX_NAME_LENGTH characters")
        }
        if (profileRepository.existsOtherWithName(associationId, name.lowercase(), profileId)) {
            invalid(ExportProfileErrorCode.EXPORT_PROFILE_NAME_TAKEN, "Another format already has this name")
        }

        val submitted = draft.columns.orEmpty()
        if (submitted.isEmpty()) invalid(ExportProfileErrorCode.EXPORT_PROFILE_COLUMNS_REQUIRED, "At least one column is required")
        val columns = submitted.map { ExportProfileColumn(it.field, it.header?.trim().orEmpty()) }
        if (columns.any { it.header.isEmpty() }) {
            invalid(ExportProfileErrorCode.EXPORT_PROFILE_HEADER_REQUIRED, "Every column needs a header")
        }
        if (columns.any { it.header.length > MAX_HEADER_LENGTH }) {
            invalid(ExportProfileErrorCode.EXPORT_PROFILE_HEADER_TOO_LONG, "A header exceeds $MAX_HEADER_LENGTH characters")
        }
        if (columns.map { it.header.lowercase() }.toSet().size != columns.size) {
            invalid(ExportProfileErrorCode.EXPORT_PROFILE_HEADER_DUPLICATE, "Two columns have the same header")
        }
        if (columns.map { it.field }.toSet().size != columns.size) {
            invalid(ExportProfileErrorCode.EXPORT_PROFILE_FIELD_DUPLICATE, "A field appears in two columns")
        }

        val separator = draft.separator
        if (draft.fileType == ExportFileType.CSV) {
            if (separator == null) invalid(ExportProfileErrorCode.EXPORT_PROFILE_SEPARATOR_REQUIRED, "A CSV format needs a separator")
            if (separator !in CSV_SEPARATORS) {
                invalid(ExportProfileErrorCode.EXPORT_PROFILE_SEPARATOR_INVALID, "The separator must be ';' or ','")
            }
        } else if (separator != null) {
            invalid(ExportProfileErrorCode.EXPORT_PROFILE_SEPARATOR_NOT_ALLOWED, "Only a CSV format has a separator")
        }

        return ValidProfile(name, draft.fileType, separator, columns)
    }

    /** Throws the 422 of [code]. */
    private fun invalid(code: ExportProfileErrorCode, message: String): Nothing =
        throw ExportProfileInvalidException(code, message)

    /**
     * Saves and flushes [profile] so that a violation of [NAME_INDEX] (two concurrent saves of the same name) surfaces
     * here and maps to [ExportProfileErrorCode.EXPORT_PROFILE_NAME_TAKEN], and a lost optimistic-locking race (a
     * concurrent update or deletion committed after [update] read the row) maps to [ExportProfileConflictException];
     * any other integrity error is rethrown.
     */
    private fun saveAndFlush(profile: AccountingExportProfile): AccountingExportProfile =
        try {
            profileRepository.saveAndFlush(profile)
        } catch (ex: DataIntegrityViolationException) {
            if (!violatesNameIndex(ex)) throw ex
            log.debug("Export profile {} lost a name race: {}", profile.id, NAME_INDEX)
            invalid(ExportProfileErrorCode.EXPORT_PROFILE_NAME_TAKEN, "Another format already has this name")
        } catch (ex: OptimisticLockingFailureException) {
            log.info("Export profile {} lost an optimistic-locking race", profile.id)
            throw ExportProfileConflictException("Export profile was modified concurrently")
        }

    /** Profile [profileId] of [associationId], or 404 (another association's profile looks unknown). */
    private fun findOwned(profileId: UUID, associationId: UUID): AccountingExportProfile =
        profileRepository.findByIdAndAssociationId(profileId, associationId)
            .orElseThrow { NotFoundException("Export profile not found: $profileId") }

    /** Association profile id of the association user [userId] (`principal.username` is the User id). */
    private fun resolveAssociationId(userId: UUID): UUID =
        associationProfileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
            .id!!
}
