package org.commonlink.repository

import org.commonlink.entity.AccountingExport
import org.commonlink.entity.AccountingExportOperationType
import org.commonlink.entity.AccountingExportPeriod
import org.commonlink.entity.AccountingExportProfile
import org.commonlink.entity.ExportField
import org.commonlink.entity.ExportFileType
import org.commonlink.entity.ExportProfileColumn
import org.commonlink.exception.ExportProfileConflictException
import org.commonlink.exception.ExportProfileErrorCode
import org.commonlink.exception.ExportProfileInvalidException
import org.commonlink.exception.NotFoundException
import org.commonlink.service.accounting.AccountingExportProfileService
import org.commonlink.service.accounting.ExportProfileDraft
import org.commonlink.service.accounting.ExportProfileDraftColumn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/**
 * `accounting_export_profiles` (V105, `version` V106) on the real Flyway schema, validated against
 * [AccountingExportProfile] (`ddl-auto: validate`): the JSONB column (stored shape and round trip), the
 * case-insensitive unique index on `(association_id, lower(name))`, the CHECK constraints and the optimistic-locking
 * version (default 0, bumped per update, stale or raced update refused), none of which the suite's H2 schema carries. Goes through
 * [AccountingExportProfileService] so the JPQL queries (name check, sorted listing) run on PostgreSQL too.
 */
class AccountingExportProfileRepositoryTest : RealPostgresTest() {

    @Autowired private lateinit var service: AccountingExportProfileService
    @Autowired private lateinit var repository: AccountingExportProfileRepository
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var profileRepository: AssociationProfileRepository
    @Autowired private lateinit var exportRepository: AccountingExportRepository
    @Autowired private lateinit var jdbcTemplate: JdbcTemplate
    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    /** A new association: (user id, association id). */
    private fun association(): Pair<UUID, UUID> {
        val user = userRepository.save(TestFixtures.associationUser(email = "profile-${UUID.randomUUID()}@example.com"))
        val identifier = (100_000_000..999_999_999).random().toString()
        val profile = profileRepository.save(TestFixtures.associationProfile(user, identifier = identifier))
        return user.id!! to profile.id!!
    }

    private fun draft(name: String, fileType: ExportFileType = ExportFileType.CSV, separator: String? = ";") = ExportProfileDraft(
        name = name,
        fileType = fileType,
        separator = separator,
        columns = listOf(
            ExportProfileDraftColumn(ExportField.date, "Date"),
            ExportProfileDraftColumn(ExportField.accountLabel, " Libellé du compte "),
            ExportProfileDraftColumn(ExportField.inAmt, "Crédit"),
        ),
    )

    @Test
    fun `stores the columns as a JSONB array of field and header, and reads them back in order`() {
        val (userId, _) = association()

        val created = service.create(userId, draft("  Cabinet Morel "))

        assertEquals("array", jdbcTemplate.queryForObject(
            "SELECT jsonb_typeof(columns_json) FROM accounting_export_profiles WHERE id = ?", String::class.java, created.id,
        ))
        assertEquals("accountLabel", jdbcTemplate.queryForObject(
            "SELECT columns_json->1->>'field' FROM accounting_export_profiles WHERE id = ?", String::class.java, created.id,
        ))
        assertEquals("Libellé du compte", jdbcTemplate.queryForObject(
            "SELECT columns_json->1->>'header' FROM accounting_export_profiles WHERE id = ?", String::class.java, created.id,
        ))
        val reloaded = repository.findById(created.id).orElseThrow()
        assertEquals("Cabinet Morel", reloaded.name)
        assertEquals(";", reloaded.separator)
        assertEquals(
            listOf(
                ExportProfileColumn(ExportField.date, "Date"),
                ExportProfileColumn(ExportField.accountLabel, "Libellé du compte"),
                ExportProfileColumn(ExportField.inAmt, "Crédit"),
            ),
            reloaded.columns,
        )
    }

    @Test
    fun `update rewrites the JSONB and lists profiles by name case-insensitively`() {
        val (userId, _) = association()
        val b = service.create(userId, draft("beta"))
        service.create(userId, draft("Alpha", ExportFileType.XLSX, null))
        service.create(userId, draft("Gamma", ExportFileType.TSV, null))

        service.update(
            userId, b.id, 0,
            ExportProfileDraft("BETA", ExportFileType.XLSX, null, listOf(ExportProfileDraftColumn(ExportField.receipt, "Reçu"))),
        )

        assertEquals(listOf("Alpha", "BETA", "Gamma"), service.list(userId).map { it.name })
        val updated = repository.findById(b.id).orElseThrow()
        assertEquals(listOf(ExportProfileColumn(ExportField.receipt, "Reçu")), updated.columns)
        assertEquals(ExportFileType.XLSX, updated.fileType)
        assertEquals(null, updated.separator)
    }

    @Test
    fun `version starts at 0 on creation, is bumped by each update, and a stale one is a conflict`() {
        val (userId, _) = association()
        val created = service.create(userId, draft("Cabinet Morel"))
        assertEquals(0L, created.version)

        val updated = service.update(userId, created.id, 0, draft("Cabinet Morel", ExportFileType.XLSX, null))
        assertEquals(1L, updated.version)
        assertEquals(1L, jdbcTemplate.queryForObject(
            "SELECT version FROM accounting_export_profiles WHERE id = ?", Long::class.java, created.id,
        ))

        // A second editor still holding version 0.
        assertThrows<ExportProfileConflictException> { service.update(userId, created.id, 0, draft("Autre nom")) }
        assertEquals("Cabinet Morel", repository.findById(created.id).orElseThrow().name)
    }

    @Test
    fun `a concurrent update committed after the version check is caught at flush as a conflict`() {
        val (userId, associationId) = association()
        val created = service.create(userId, draft("Cabinet Morel"))

        TransactionTemplate(transactionManager).executeWithoutResult { tx ->
            // The service's read returns this managed instance, still at version 0 …
            repository.findByIdAndAssociationId(created.id, associationId).orElseThrow()
            // … while another writer bumps the row in between.
            jdbcTemplate.update("UPDATE accounting_export_profiles SET version = version + 1 WHERE id = ?", created.id)

            assertThrows<ExportProfileConflictException> { service.update(userId, created.id, 0, draft("Autre nom")) }
            tx.setRollbackOnly()
        }
    }

    @Test
    fun `a row inserted without version gets the column default 0`() {
        val (_, associationId) = association()
        val id = UUID.randomUUID()
        jdbcTemplate.update(
            "INSERT INTO accounting_export_profiles (id, association_id, name, file_type, csv_separator, columns_json, " +
                "created_at, updated_at) VALUES (?, ?, 'Ancien', 'XLSX', NULL, " +
                "'[{\"field\":\"date\",\"header\":\"Date\"}]'::jsonb, now(), now())",
            id, associationId,
        )
        assertEquals(0L, repository.findById(id).orElseThrow().version)
    }

    @Test
    fun `the unique index rejects a case-variant name of the same association, not of another one`() {
        val (userId, associationId) = association()
        val (otherUserId, _) = association()
        service.create(userId, draft("Cabinet Morel"))

        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(
                "INSERT INTO accounting_export_profiles (id, association_id, name, file_type, csv_separator, columns_json, " +
                    "created_at, updated_at) VALUES (?, ?, 'CABINET MOREL', 'XLSX', NULL, " +
                    "'[{\"field\":\"date\",\"header\":\"Date\"}]'::jsonb, now(), now())",
                UUID.randomUUID(), associationId,
            )
        }
        // Same name in another association: allowed.
        service.create(otherUserId, draft("cabinet morel"))
    }

    @Test
    fun `a save that bypasses the pre-check is recognised as a name-index violation`() {
        val (userId, associationId) = association()
        service.create(userId, draft("Cabinet Morel"))
        // Simulates the losing side of a race: the row is inserted behind the service's back, after its pre-check.
        val racer = AccountingExportProfile(
            associationId = associationId, name = "cabinet MOREL", fileType = ExportFileType.XLSX, separator = null,
            columns = listOf(ExportProfileColumn(ExportField.date, "Date")), createdAt = Instant.now(), updatedAt = Instant.now(),
        )
        val violation = assertThrows<DataIntegrityViolationException> { repository.saveAndFlush(racer) }
        assertTrue(AccountingExportProfileService.violatesNameIndex(violation))
        // The service rejects it too, through its pre-check.
        val ex = assertThrows<ExportProfileInvalidException> { service.create(userId, draft("CABINET morel")) }
        assertEquals(ExportProfileErrorCode.EXPORT_PROFILE_NAME_TAKEN, ex.code)
    }

    @Test
    fun `CHECK constraints reject a separator outside CSV and an empty column array`() {
        val (_, associationId) = association()
        val insert = "INSERT INTO accounting_export_profiles (id, association_id, name, file_type, csv_separator, " +
            "columns_json, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?::jsonb, now(), now())"
        val columns = "[{\"field\":\"date\",\"header\":\"Date\"}]"

        val separatorViolation = assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(insert, UUID.randomUUID(), associationId, "a", "XLSX", ";", columns)
        }
        assertFalse(AccountingExportProfileService.violatesNameIndex(separatorViolation))
        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(insert, UUID.randomUUID(), associationId, "b", "CSV", null, columns)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(insert, UUID.randomUUID(), associationId, "c", "CSV", "|", columns)
        }
        assertThrows<DataIntegrityViolationException> {
            jdbcTemplate.update(insert, UUID.randomUUID(), associationId, "d", "XLSX", null, "[]")
        }
        jdbcTemplate.update(insert, UUID.randomUUID(), associationId, "e", "CSV", ",", columns)
    }

    @Test
    fun `deleting a profile keeps the exports made with it, and another association cannot delete it`() {
        val (userId, associationId) = association()
        val (otherUserId, _) = association()
        val profile = service.create(userId, draft("Cabinet Morel"))
        val export = exportRepository.save(
            AccountingExport(
                associationId = associationId, createdAt = Instant.now(), createdBy = userId,
                formatKey = profile.id.toString(), formatName = profile.name, fileType = ExportFileType.CSV,
                operationType = AccountingExportOperationType.BOTH, period = AccountingExportPeriod.ALL,
                withProofs = false, baseline = false, operationCount = 0, fileName = "cabinet-morel-2026-11.csv",
                contentType = "text/csv", content = byteArrayOf(1), sizeBytes = 1,
            ),
        )

        assertThrows<NotFoundException> { service.delete(otherUserId, profile.id) }
        assertTrue(repository.existsById(profile.id))

        service.delete(userId, profile.id)

        assertFalse(repository.existsById(profile.id))
        assertEquals("Cabinet Morel", jdbcTemplate.queryForObject(
            "SELECT format_name FROM accounting_exports WHERE id = ?", String::class.java, export.id,
        ))
    }
}
