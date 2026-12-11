package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.util.UUID

/**
 * Which [BillingInvoice] took which donation (table `billing_invoice_donations`, V114, decision Q1 of F3). Not a copy:
 * the donation's date, amount and campaign are read by join. The key on [donationId] guarantees that a donation is
 * billed once at most, whatever the invoice; an invoice's linked donations always sum to its base.
 *
 * Written only by the native insert of [org.commonlink.repository.BillingInvoiceDonationRepository.link], never by
 * `save` (a merge on an already linked donation would move it to another invoice silently).
 */
@Entity
@Table(name = "billing_invoice_donations")
class BillingInvoiceDonation(

    @Id
    @Column(name = "donation_id", nullable = false, updatable = false)
    val donationId: UUID,

    @Column(name = "invoice_id", nullable = false, updatable = false)
    val invoiceId: UUID,
)
