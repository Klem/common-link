package org.commonlink.service.accounting

import org.commonlink.entity.AccountingCategory
import org.commonlink.repository.AccountingCategoryRepository
import org.commonlink.service.BudgetSectionMatcher
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Account, official label and category of one accounting operation (donation or payout).
 *
 * @property ledgerCode Account exported as « Compte comptable »: the part of the `typeCode` before `-`.
 * @property accountLabel Official label of the longest matching account, exported as « Libellé du
 *   compte »; null when no account of the reference table matches.
 * @property category Plain category shown on screen and exported as « Catégorie »; [UNCLASSIFIED]
 *   when no account matches.
 */
data class ResolvedAccount(
    val ledgerCode: String,
    val accountLabel: String?,
    val category: String,
) {
    companion object {
        /** Category of an operation whose account matches no row of the reference table. */
        const val UNCLASSIFIED = "Non classé"
    }
}

/**
 * In-memory snapshot of the reference table of accounting categories, resolving operations without
 * further database access.
 *
 * Rule (accounting-export sprint, §0.3): the account is the part of the `typeCode` before `-`
 * (`"606-mat"` → `606`, `"7541"` → `7541`, a code typed under « Autre » → as typed); the row whose
 * code is the **longest prefix** of that account gives the official label, and the category is the
 * row's category label, else its official label; no row → no label, category « Non classé ».
 */
class AccountingCategoryTable(rows: Collection<AccountingCategory>) {

    private val byCode: Map<String, AccountingCategory> = rows.associateBy { it.code }

    /** Resolves [typeCode] (a payout's or a donation's) against this snapshot. */
    fun resolve(typeCode: String): ResolvedAccount {
        val account = BudgetSectionMatcher.accountOf(typeCode)
        val row = (account.length downTo 1).firstNotNullOfOrNull { byCode[account.take(it)] }
            ?: return ResolvedAccount(account, null, ResolvedAccount.UNCLASSIFIED)
        return ResolvedAccount(account, row.officialLabel, row.categoryLabel ?: row.officialLabel)
    }
}

/**
 * Single source of the account, official label and category of an accounting operation; the front end
 * receives them already resolved.
 *
 * The reference table (`accounting_categories`) is maintained by hand in SQL, so it is read from the
 * database rather than duplicated in code: a correction applies to the next export without a deploy.
 */
@Service
class AccountingCategoryResolver(private val repository: AccountingCategoryRepository) {

    /** Loads the whole reference table once; resolve every operation of an export against the result. */
    @Transactional(readOnly = true)
    fun snapshot(): AccountingCategoryTable = AccountingCategoryTable(repository.findAll())

    /**
     * Every account of the reference table, sorted by code as text (a parent account precedes its
     * sub-accounts: `60`, `601`, …, `61`). Feeds the account suggestions of the budget editor.
     */
    @Transactional(readOnly = true)
    fun categories(): List<AccountingCategory> = repository.findAll(Sort.by(AccountingCategory::code.name))
}
