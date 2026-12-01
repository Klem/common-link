package org.commonlink.service.accounting

import org.assertj.core.api.Assertions.assertThat
import org.commonlink.entity.AccountingCategory
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * Resolution rule of [AccountingCategoryTable] (accounting-export sprint §0.3): account = part of the
 * `typeCode` before `-`; label and category from the row with the longest prefix of that account.
 *
 * Runs on an in-memory excerpt of the reference table, so it pins the rule, not the seeded content.
 */
class AccountingCategoryTableTest {

    private val table = AccountingCategoryTable(
        listOf(
            row("60", "Achats"),
            row("604", "Achats d'études et prestations de services", "Prestations de services"),
            row("606", "Achats non stockés de matières et fournitures", "Matières / fournitures"),
            row("62", "Autres services extérieurs"),
            row("622", "Rémunérations d'intermédiaires et honoraires"),
            row("624", "Transports de biens et transports collectifs du personnel", "Transport de matériel"),
            row("625", "Déplacements, missions et réceptions", "Déplacements"),
            row("628", "Divers", "Frais de gestion"),
            row("641", "Rémunérations du personnel", "Rémunérations"),
            row("645", "Charges de sécurité sociale et de prévoyance", "Charges sociales"),
            row("65", "Autres charges de gestion courante"),
            row("657", "Aides financières"),
            row("6571", "Aides financières octroyées"),
            row("7541", "Dons manuels", "Dons"),
        ),
    )

    @ParameterizedTest(name = "{0} -> {1} / {2} / {3}")
    @CsvSource(
        delimiter = '|',
        value = [
            "606-mat | 606 | Achats non stockés de matières et fournitures | Matières / fournitures",
            "604-svc | 604 | Achats d'études et prestations de services | Prestations de services",
            "624-tma | 624 | Transports de biens et transports collectifs du personnel | Transport de matériel",
            "625-dep | 625 | Déplacements, missions et réceptions | Déplacements",
            "628-ges | 628 | Divers | Frais de gestion",
            "641-rem | 641 | Rémunérations du personnel | Rémunérations",
            "645-soc | 645 | Charges de sécurité sociale et de prévoyance | Charges sociales",
            "7541 | 7541 | Dons manuels | Dons",
        ],
    )
    fun `a preset type and a donation resolve to their account, official label and category`(
        typeCode: String, account: String, label: String, category: String,
    ) {
        assertThat(table.resolve(typeCode)).isEqualTo(ResolvedAccount(account, label, category))
    }

    @Test
    fun `a typed code absent from the table takes the label of its longest known prefix`() {
        val official = "Rémunérations d'intermédiaires et honoraires"
        assertThat(table.resolve("6226")).isEqualTo(ResolvedAccount("6226", official, official))
    }

    @Test
    fun `the longest prefix wins over a shorter one`() {
        assertThat(table.resolve("6571").accountLabel).isEqualTo("Aides financières octroyées")
        assertThat(table.resolve("6578").accountLabel).isEqualTo("Aides financières")
    }

    @Test
    fun `a non-preset seed code falls back to its 2-digit class`() {
        val official = "Autres services extérieurs"
        assertThat(table.resolve("62-loc")).isEqualTo(ResolvedAccount("62", official, official))
    }

    @Test
    fun `free text matching no account is unclassified, with no account label`() {
        assertThat(table.resolve("frais divers"))
            .isEqualTo(ResolvedAccount("frais divers", null, ResolvedAccount.UNCLASSIFIED))
        assertThat(table.resolve("  ")).isEqualTo(ResolvedAccount("", null, ResolvedAccount.UNCLASSIFIED))
    }

    private fun row(code: String, official: String, category: String? = null) =
        AccountingCategory(code = code, officialLabel = official, categoryLabel = category, source = "test")
}
