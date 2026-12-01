package org.commonlink.repository

import org.commonlink.entity.AccountingCategory
import org.springframework.data.jpa.repository.JpaRepository

/**
 * Read access to the hand-maintained reference table of accounting categories.
 *
 * The table holds a few dozen rows: callers load it whole ([findAll]) once per export and resolve
 * every operation in memory, never one query per operation.
 */
interface AccountingCategoryRepository : JpaRepository<AccountingCategory, String>
