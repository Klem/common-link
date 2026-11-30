package org.commonlink.service

/**
 * Name of a donor as an association sees it: single rule of the campaign Donors tab ([DonorAggregateService]) and of
 * the accounting page and files ([org.commonlink.service.accounting.AccountingOperationService]) and of the dashboard's
 * recent activity ([AssociationDashboardService]).
 *
 * The civil-name snapshot of a donation (`Donation.donorFullName`, kept for the tax receipt) is never used here.
 */
object DonorDisplayName {

    /** Name shown for an anonymous donor, or one without a display name. */
    const val ANONYMOUS = "Anonyme"

    /** [ANONYMOUS] when the donor chose anonymity or has no display name, the display name otherwise. */
    fun forAssociation(displayName: String?, anonymous: Boolean): String =
        if (anonymous) ANONYMOUS else displayName ?: ANONYMOUS
}
