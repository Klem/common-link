package org.commonlink.service.accounting

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.AccountingExportProfile
import org.commonlink.entity.AssociationProfile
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
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.orm.ObjectOptimisticLockingFailureException
import java.sql.SQLException
import java.time.Instant
import java.util.Optional
import java.util.UUID

/**
 * [AccountingExportProfileService] on mocked repositories: every validation rule with its 422 code and their order,
 * trimming, case-insensitive name uniqueness on creation and rename (excluding the profile itself), the race on the
 * unique index, optimistic locking (409 on a stale version or a lost race), association scoping (404) and deletion. Database behaviour (JSONB, unique index, CHECK constraints,
 * history kept on delete) is covered on PostgreSQL by `AccountingExportProfileRepositoryTest`.
 */
class AccountingExportProfileServiceTest {

    private val repository = mockk<AccountingExportProfileRepository>()
    private val associationProfileRepository = mockk<AssociationProfileRepository>()
    private val service = AccountingExportProfileService(repository, associationProfileRepository)

    private val userId = UUID.randomUUID()
    private val associationId = UUID.randomUUID()

    /** Lower-cased names of the association's existing profiles, by id. */
    private val existing = mutableMapOf<UUID, String>()

    @BeforeEach
    fun setUp() {
        val profile = mockk<AssociationProfile> { every { id } returns associationId }
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(profile)
        every { repository.existsOtherWithName(associationId, any(), any()) } answers {
            existing.any { (id, name) -> name == secondArg<String>() && id != thirdArg<UUID>() }
        }
        every { repository.saveAndFlush(any<AccountingExportProfile>()) } answers { firstArg() }
    }

    private fun col(field: ExportField, header: String?) = ExportProfileDraftColumn(field, header)

    private fun draft(
        name: String? = "Cabinet Morel",
        fileType: ExportFileType = ExportFileType.CSV,
        separator: String? = ";",
        columns: List<ExportProfileDraftColumn>? = listOf(col(ExportField.date, "Date"), col(ExportField.code, "Compte")),
    ) = ExportProfileDraft(name, fileType, separator, columns)

    private fun stored(name: String, id: UUID = UUID.randomUUID()) = AccountingExportProfile(
        id = id, associationId = associationId, name = name, fileType = ExportFileType.XLSX, separator = null,
        columns = listOf(ExportProfileColumn(ExportField.date, "Date")),
        createdAt = Instant.parse("2026-11-01T10:00:00Z"), updatedAt = Instant.parse("2026-11-01T10:00:00Z"),
    ).also {
        it.version = STORED_VERSION
        existing[id] = name.lowercase()
        every { repository.findByIdAndAssociationId(id, associationId) } returns Optional.of(it)
    }

    private fun codeOf(block: () -> Unit): ExportProfileErrorCode = assertThrows<ExportProfileInvalidException> { block() }.code

    private companion object {
        /** Version of every [stored] profile, as Hibernate would have loaded it. */
        const val STORED_VERSION = 3L
    }

    // ── Create ───────────────────────────────────────────────────────────

    @Test
    fun `create trims name and headers and keeps the column order`() {
        val captured = slot<AccountingExportProfile>()
        every { repository.saveAndFlush(capture(captured)) } answers { firstArg() }

        val saved = service.create(
            userId,
            draft(name = "  Cabinet Morel  ", columns = listOf(col(ExportField.outAmt, " Débit "), col(ExportField.inAmt, "Crédit"))),
        )

        assertEquals("Cabinet Morel", saved.name)
        assertEquals(associationId, saved.associationId)
        assertEquals(";", saved.separator)
        assertEquals(
            listOf(ExportProfileColumn(ExportField.outAmt, "Débit"), ExportProfileColumn(ExportField.inAmt, "Crédit")),
            captured.captured.columns,
        )
        assertEquals(saved.createdAt, saved.updatedAt)
        verify { repository.existsOtherWithName(associationId, "cabinet morel", saved.id) }
    }

    @Test
    fun `name is required once trimmed`() {
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_NAME_REQUIRED, codeOf { service.create(userId, draft(name = null)) })
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_NAME_REQUIRED, codeOf { service.create(userId, draft(name = "   ")) })
    }

    @Test
    fun `name accepts 100 characters once trimmed and refuses 101`() {
        service.create(userId, draft(name = " " + "a".repeat(100) + " "))
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_NAME_TOO_LONG,
            codeOf { service.create(userId, draft(name = "a".repeat(101))) },
        )
    }

    @Test
    fun `name must be unique case-insensitively within the association`() {
        stored("Cabinet Morel")
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_NAME_TAKEN, codeOf { service.create(userId, draft(name = " CABINET morel ")) })
        verify(exactly = 0) { repository.saveAndFlush(any<AccountingExportProfile>()) }
    }

    @Test
    fun `at least one column is required`() {
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_COLUMNS_REQUIRED, codeOf { service.create(userId, draft(columns = null)) })
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_COLUMNS_REQUIRED, codeOf { service.create(userId, draft(columns = emptyList())) })
    }

    @Test
    fun `every header is required once trimmed`() {
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_HEADER_REQUIRED,
            codeOf { service.create(userId, draft(columns = listOf(col(ExportField.date, "Date"), col(ExportField.who, "  ")))) },
        )
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_HEADER_REQUIRED,
            codeOf { service.create(userId, draft(columns = listOf(col(ExportField.date, null)))) },
        )
    }

    @Test
    fun `header accepts 100 characters and refuses 101`() {
        service.create(userId, draft(columns = listOf(col(ExportField.date, "h".repeat(100)))))
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_HEADER_TOO_LONG,
            codeOf { service.create(userId, draft(columns = listOf(col(ExportField.date, "h".repeat(101))))) },
        )
    }

    @Test
    fun `headers must be unique case-insensitively once trimmed`() {
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_HEADER_DUPLICATE,
            codeOf {
                service.create(userId, draft(columns = listOf(col(ExportField.inAmt, "Montant"), col(ExportField.outAmt, " MONTANT "))))
            },
        )
    }

    @Test
    fun `a field appears at most once`() {
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_FIELD_DUPLICATE,
            codeOf { service.create(userId, draft(columns = listOf(col(ExportField.date, "Date"), col(ExportField.date, "Jour")))) },
        )
    }

    @Test
    fun `every field once is accepted (Complet model)`() {
        val all = ExportField.entries.map { col(it, it.name) }
        assertEquals(15, all.size)
        assertEquals(15, service.create(userId, draft(columns = all)).columns.size)
    }

    @Test
    fun `CSV requires a separator, semicolon or comma`() {
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_SEPARATOR_REQUIRED, codeOf { service.create(userId, draft(separator = null)) })
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_SEPARATOR_INVALID, codeOf { service.create(userId, draft(separator = "|")) })
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_SEPARATOR_INVALID, codeOf { service.create(userId, draft(separator = "\t")) })
        assertEquals(",", service.create(userId, draft(separator = ",")).separator)
    }

    @Test
    fun `XLSX and TSV refuse a separator and store none`() {
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_SEPARATOR_NOT_ALLOWED,
            codeOf { service.create(userId, draft(fileType = ExportFileType.XLSX, separator = ";")) },
        )
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_SEPARATOR_NOT_ALLOWED,
            codeOf { service.create(userId, draft(fileType = ExportFileType.TSV, separator = ",")) },
        )
        assertNull(service.create(userId, draft(fileType = ExportFileType.TSV, separator = null)).separator)
    }

    @Test
    fun `the first failing rule wins, in the editor's order`() {
        stored("Pris")
        // Name taken beats an empty column list (the editor checks the name first).
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_NAME_TAKEN, codeOf { service.create(userId, draft(name = "pris", columns = emptyList())) })
        // Blank header beats duplicate headers and fields.
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_HEADER_REQUIRED,
            codeOf {
                service.create(userId, draft(columns = listOf(col(ExportField.date, "A"), col(ExportField.date, "a"), col(ExportField.who, ""))))
            },
        )
        // Duplicate headers beat a duplicate field.
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_HEADER_DUPLICATE,
            codeOf { service.create(userId, draft(columns = listOf(col(ExportField.date, "A"), col(ExportField.date, "a")))) },
        )
        // Column rules beat the separator rule.
        assertEquals(
            ExportProfileErrorCode.EXPORT_PROFILE_FIELD_DUPLICATE,
            codeOf { service.create(userId, draft(separator = null, columns = listOf(col(ExportField.date, "A"), col(ExportField.date, "B")))) },
        )
    }

    @Test
    fun `losing a race on the unique name index maps to NAME_TAKEN`() {
        every { repository.saveAndFlush(any<AccountingExportProfile>()) } throws DataIntegrityViolationException(
            "could not execute statement",
            ConstraintViolationException(
                "duplicate key", SQLException("duplicate key"), AccountingExportProfileService.NAME_INDEX,
            ),
        )
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_NAME_TAKEN, codeOf { service.create(userId, draft()) })
    }

    @Test
    fun `another integrity violation is not relabelled`() {
        val other = DataIntegrityViolationException(
            "could not execute statement",
            ConstraintViolationException("check", SQLException("check"), "accounting_export_profiles_separator_check"),
        )
        every { repository.saveAndFlush(any<AccountingExportProfile>()) } throws other
        assertSame(other, assertThrows<DataIntegrityViolationException> { service.create(userId, draft()) })
    }

    @Test
    fun `a user without association profile gets 404`() {
        val stranger = UUID.randomUUID()
        every { associationProfileRepository.findByUserId(stranger) } returns Optional.empty()
        assertThrows<UserNotFoundException> { service.create(stranger, draft()) }
        assertThrows<UserNotFoundException> { service.list(stranger) }
    }

    // ── Update ───────────────────────────────────────────────────────────

    @Test
    fun `update may keep its own name in another case and replaces every attribute`() {
        val profile = stored("Cabinet Morel")
        val before = profile.updatedAt

        val saved = service.update(
            userId, profile.id, STORED_VERSION,
            draft(name = "CABINET MOREL", fileType = ExportFileType.TSV, separator = null, columns = listOf(col(ExportField.receipt, "Reçu"))),
        )

        assertEquals("CABINET MOREL", saved.name)
        assertEquals(ExportFileType.TSV, saved.fileType)
        assertNull(saved.separator)
        assertEquals(listOf(ExportProfileColumn(ExportField.receipt, "Reçu")), saved.columns)
        assertTrue(saved.updatedAt.isAfter(before))
        verify { repository.existsOtherWithName(associationId, "cabinet morel", profile.id) }
    }

    @Test
    fun `renaming to another profile's name is refused case-insensitively and changes nothing`() {
        stored("Simple")
        val profile = stored("Cabinet Morel")

        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_NAME_TAKEN, codeOf { service.update(userId, profile.id, STORED_VERSION, draft(name = "sIMPLE")) })
        assertEquals("Cabinet Morel", profile.name)
        verify(exactly = 0) { repository.saveAndFlush(any<AccountingExportProfile>()) }
    }

    @Test
    fun `update of an unknown or foreign profile is 404 before any validation`() {
        val foreign = UUID.randomUUID()
        every { repository.findByIdAndAssociationId(foreign, associationId) } returns Optional.empty()
        assertThrows<NotFoundException> { service.update(userId, foreign, STORED_VERSION, draft(name = "")) }
    }

    @Test
    fun `a stale version is a 409 conflict before any validation and changes nothing`() {
        val profile = stored("Cabinet Morel")

        val ex = assertThrows<ExportProfileConflictException> {
            service.update(userId, profile.id, STORED_VERSION - 1, draft(name = ""))
        }

        assertEquals("EXPORT_PROFILE_CONFLICT", ex.errorCode)
        assertEquals(HttpStatus.CONFLICT, ex.httpStatus)
        assertEquals("Cabinet Morel", profile.name)
        verify(exactly = 0) { repository.saveAndFlush(any<AccountingExportProfile>()) }
    }

    @Test
    fun `losing the optimistic-locking race at flush is the same 409 conflict`() {
        val profile = stored("Cabinet Morel")
        every { repository.saveAndFlush(any<AccountingExportProfile>()) } throws
            ObjectOptimisticLockingFailureException(AccountingExportProfile::class.java, profile.id)

        assertThrows<ExportProfileConflictException> { service.update(userId, profile.id, STORED_VERSION, draft()) }
    }

    // ── Delete / list ────────────────────────────────────────────────────

    @Test
    fun `delete removes only the owned profile`() {
        val profile = stored("Cabinet Morel")
        every { repository.delete(profile) } returns Unit

        service.delete(userId, profile.id)

        verify(exactly = 1) { repository.delete(profile) }
    }

    @Test
    fun `delete of a foreign profile is 404 and deletes nothing`() {
        val foreign = UUID.randomUUID()
        every { repository.findByIdAndAssociationId(foreign, associationId) } returns Optional.empty()

        assertThrows<NotFoundException> { service.delete(userId, foreign) }
        verify(exactly = 0) { repository.delete(any()) }
    }

    @Test
    fun `list returns the association's profiles in repository order`() {
        val a = stored("Alpha")
        val b = stored("beta")
        every { repository.findAllOfAssociation(associationId) } returns listOf(a, b)
        assertEquals(listOf("Alpha", "beta"), service.list(userId).map { it.name })
    }
}
