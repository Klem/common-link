package org.commonlink.repository

import org.commonlink.entity.BillingInvoiceContest
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

/**
 * Contestations of the associations' invoices ([BillingInvoiceContest], V125). Written by
 * [org.commonlink.service.BillingContestStore] only, under the row lock of the invoice; never deleted.
 */
interface BillingInvoiceContestRepository : JpaRepository<BillingInvoiceContest, UUID> {

    /** The contestation in force of invoice [invoiceId], if any (served by `uq_billing_invoice_contests_active`). */
    fun findFirstByInvoiceIdAndLiftedAtIsNull(invoiceId: UUID): BillingInvoiceContest?

    /** Every contestation of the invoices [invoiceIds], oldest first (served by `idx_billing_invoice_contests_invoice`). */
    fun findByInvoiceIdInOrderByContestedAtAscIdAsc(invoiceIds: Collection<UUID>): List<BillingInvoiceContest>
}
