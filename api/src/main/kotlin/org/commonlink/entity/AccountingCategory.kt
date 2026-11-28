package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.Immutable

/**
 * One account of the reference table of accounting categories (`accounting_categories`).
 *
 * Seeded by migration V102 from the official texts (PCG — règlement ANC 2014-03 as amended — and
 * règlement ANC 2018-06 for associations) and then **maintained by hand in SQL**: there is no screen
 * and the application never writes it. An operation is labelled by the row whose [code] is the longest
 * prefix of its account (see [org.commonlink.service.accounting.AccountingCategoryResolver]).
 *
 * @property code Account number, e.g. "60", "606", "7541".
 * @property officialLabel Label of the account in the official text, exported as « Libellé du compte ».
 * @property categoryLabel Plain category shown to the association and exported as « Catégorie »
 *   (e.g. « Matières / fournitures » for 606); null when the official label is used instead.
 * @property source Official text the label comes from, e.g. "PCG" or "ANC 2018-06".
 */
@Entity
@Immutable
@Table(name = "accounting_categories")
class AccountingCategory(
    @Id
    @Column(name = "code", nullable = false, updatable = false, length = 10)
    val code: String,

    @Column(name = "official_label", nullable = false, length = 255)
    val officialLabel: String,

    @Column(name = "category_label", length = 100)
    val categoryLabel: String? = null,

    @Column(name = "source", nullable = false, length = 50)
    val source: String,
)
