package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.io.Serializable
import java.util.UUID

/**
 * Key of an [AccountingExportItem]: one operation of one export.
 *
 * @property exportId The [AccountingExport] the operation was part of.
 * @property operationKind Whether [operationId] is a donation or a payout id.
 * @property operationId Id of the donation or payout (polymorphic: no foreign key).
 */
@Embeddable
data class AccountingExportItemId(
    @Column(name = "export_id", nullable = false, updatable = false)
    val exportId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(name = "operation_kind", nullable = false, updatable = false, length = 10)
    val operationKind: AccountingOperationKind,

    @Column(name = "operation_id", nullable = false, updatable = false)
    val operationId: UUID,
) : Serializable

/**
 * One operation contained in an [AccountingExport] (`accounting_export_items`, V104). Written by the export engine
 * (EXP-5). An operation is « new » (sprint §0.4) while no item of a **baseline** export of its association names it:
 * operations are tracked one by one, dates are never compared, so an operation confirmed after an export but dated
 * before it is never lost.
 */
@Entity
@Table(name = "accounting_export_items")
class AccountingExportItem(
    @EmbeddedId
    val id: AccountingExportItemId,
)
