package org.commonlink.service

import org.commonlink.entity.BillingInvoice
import org.commonlink.repository.BillingInvoiceRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * Whether an association has an invoice « À régler par virement » (billing sprint F8): the one rule read by the
 * Billing screen's summary ([AssociationBillingService.summary]) and by the « Mandat de prélèvement » tab
 * ([DirectDebitMandateStandingService.stateFor], sentence J3 after a revocation), so the two never disagree.
 * Database only.
 */
@Component
class BillingTransferDueReader(
    private val invoiceRepository: BillingInvoiceRepository,
) {
    /**
     * Whether association [associationId] has an uncontested invoice to pay by transfer: [BillingInvoiceDisplay.isToPayByTransfer]
     * on its candidates ([BillingInvoiceDisplay.TRANSFER_CANDIDATE_STATUSES]), a dozen rows a year at most.
     */
    @Transactional(readOnly = true)
    fun hasInvoiceToPayByTransfer(associationId: UUID): Boolean = invoicesToPayByTransfer(associationId).isNotEmpty()

    /**
     * The uncontested invoices of association [associationId] to pay by transfer, by the rule of
     * [hasInvoiceToPayByTransfer]: the invoices a suspension for non-payment is decided on (billing sprint part 2, point
     * 4), named in its compliance journal entry.
     */
    @Transactional(readOnly = true)
    fun invoicesToPayByTransfer(associationId: UUID): List<BillingInvoice> =
        invoiceRepository
            .findByAssociationIdAndStatusInAndContestedAtIsNull(associationId, BillingInvoiceDisplay.TRANSFER_CANDIDATE_STATUSES)
            .filter { BillingInvoiceDisplay.isToPayByTransfer(it) }
}
