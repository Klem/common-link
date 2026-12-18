package org.commonlink.service

import org.commonlink.config.SepaCreditorProperties
import org.commonlink.dto.DirectDebitMandatePendingRequest
import org.commonlink.dto.DirectDebitMandateStateResponse
import org.commonlink.dto.DirectDebitMandateTabState
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.commonlink.repository.DirectDebitMandateDocumentRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.util.IbanMask
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * Where an association stands with its SEPA direct debit mandate, computed from its mandates (newest first).
 *
 * @param active The signed (`APPROVED`) mandate, if any.
 * @param inFlight The mandate awaiting its signature (`REQUESTED` or `PENDING_SIGNATURE`), if any.
 * @param lapsesOn First day on which [active] is lapsed; null without [active].
 * @param lapsed Whether [active] is lapsed today.
 * @param suspendedByRevocation Whether donation collection is suspended by a revocation of the mandate.
 * @param revoked The revoked mandate that suspends the collection; null unless [suspendedByRevocation].
 * @param nonPaymentSuspendedSince When a curator suspended the collection for non-payment (billing sprint part 2, point
 *   4, [org.commonlink.entity.BillingSuspension] in force); null when not suspended. Never touches [revoked].
 */
class DirectDebitMandateStanding(
    val active: DirectDebitMandate?,
    val inFlight: DirectDebitMandate?,
    val lapsesOn: LocalDate?,
    val lapsed: Boolean,
    val suspendedByRevocation: Boolean,
    val revoked: DirectDebitMandate? = null,
    val nonPaymentSuspendedSince: Instant? = null,
) {
    /** Whether the collection is suspended for non-payment (same effect as a revocation, Julian 15/12/2026). */
    val suspendedForNonPayment: Boolean get() = nonPaymentSuspendedSince != null

    /** Whether donation collection is suspended: by a revocation of the mandate, or for non-payment. */
    val collectSuspended: Boolean get() = suspendedByRevocation || suspendedForNonPayment

    /**
     * A campaign may be published: a signed mandate, not lapsed (decisions 12 and 25), and the collection not suspended
     * for non-payment.
     */
    val canPublish: Boolean get() = active != null && !lapsed && !suspendedForNonPayment

    /**
     * The mandate the "Mandat de prélèvement" tab shows, with its PDF: the signed one, else the revoked one while it
     * suspends the collection (SEPA mandate sprint S6.2).
     */
    val shown: DirectDebitMandate? get() = active ?: revoked

    /** Ids and flags only: safe to log. */
    override fun toString(): String =
        "DirectDebitMandateStanding(active=${active?.id}, inFlight=${inFlight?.id}, lapsed=$lapsed, " +
            "suspendedByRevocation=$suspendedByRevocation, revoked=${revoked?.id}, suspendedForNonPayment=$suspendedForNonPayment)"
}

/**
 * The rules of the SEPA direct debit mandate locks (SEPA mandate sprint S6.1), in one place for their readers: the
 * publication ([CampaignService]), the collection ([PublicWidgetService]), the PDF download
 * ([DirectDebitMandateDocumentService]) and the "Mandat de prélèvement" tab. Database reads only, never a call to Qonto.
 *
 * - **Lapse** (decisions 16 and 24): a signed mandate lapses after [LAPSE_MONTHS] months without a debit, counted from
 *   the last debit presented (even rejected or refunded; written by the debit follow-up since billing sprint F5), else
 *   from its signature date.
 *   The signature date is read in UTC, as shown in the tab and on the PDF (Qonto returns it at midnight UTC); the other
 *   instants in Paris time. A lapsed mandate stays `APPROVED`: nothing is written, nothing is sent to Qonto; it
 *   blocks the next publication only, never a collection, and is replaced by a new signature.
 * - **Collection suspended** (decision 17): no signed mandate, and the newest of the association's signed mandates
 *   (signature date known, by creation) is `CANCELED` for a revocation: its end reason is a revocation
 *   ([DirectDebitMandateEndReason.isRevocation]) or unknown (ended before billing sprint F6 bis). A request canceled
 *   before its signature, a mandate expired at Qonto, a lapsed mandate or a replacement never suspend it. A new signed mandate lifts it.
 * - **Suspension for non-payment** (billing sprint part 2, point 4, F9): a curator suspended the collection while an
 *   invoice was « à régler par virement » ([BillingSuspensionService]); while in force (`billing_suspensions`, read by
 *   [BillingSuspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull]) the collection is suspended and no
 *   campaign may be published, as after a revocation; the campaigns keep their status. The mandate tab's state and its
 *   revoked mandate are left as they are.
 */
@Service
class DirectDebitMandateStandingService(
    private val mandateRepository: DirectDebitMandateRepository,
    private val profileRepository: AssociationProfileRepository,
    private val documentRepository: DirectDebitMandateDocumentRepository,
    private val creditor: SepaCreditorProperties,
    private val revocationGuard: DirectDebitMandateRevocationGuard,
    private val transferDueReader: BillingTransferDueReader,
    private val suspensionRepository: BillingSuspensionRepository,
) {
    /** Clock of the lapse; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Months without a debit after which a mandate lapses (SEPA rulebook, decision 16). */
        const val LAPSE_MONTHS = 36L

        private val PARIS: ZoneId = ZoneId.of("Europe/Paris")

        private val IN_FLIGHT = setOf(DirectDebitMandateStatus.REQUESTED, DirectDebitMandateStatus.PENDING_SIGNATURE)

        /**
         * First day on which [mandate] is lapsed: [LAPSE_MONTHS] months after its last debit presented (Paris date),
         * else after its signature date ([signedOn]), else after its creation (Paris date) when Qonto gave no date.
         */
        fun lapsesOn(mandate: DirectDebitMandate): LocalDate {
            val start = parisDate(mandate.lastDebitPresentedAt)
                ?: signedOn(mandate.signedAt)
                ?: mandate.createdAt.atZone(PARIS).toLocalDate()
            return start.plusMonths(LAPSE_MONTHS)
        }

        /**
         * The signature date of [signedAt], read in UTC: Qonto returns it at midnight UTC, and the tab and the PDF
         * show it in UTC ([DirectDebitMandatePdfService.signatureDate]). One reading for the date shown and the lapse.
         */
        fun signedOn(signedAt: Instant?): LocalDate? = signedAt?.atZone(ZoneOffset.UTC)?.toLocalDate()

        /** The Paris date of an instant CommonLink recorded (a debit presented, a revocation). */
        private fun parisDate(instant: Instant?): LocalDate? = instant?.atZone(PARIS)?.toLocalDate()

        /**
         * Where an association with [mandates] (newest first) stands on [today] (Paris date).
         *
         * @param mandates Every mandate of the association, newest first.
         * @param today Today's date in Paris.
         * @param nonPaymentSuspendedSince When the suspension for non-payment in force was decided; null when none.
         */
        fun standingOf(
            mandates: List<DirectDebitMandate>,
            today: LocalDate,
            nonPaymentSuspendedSince: Instant? = null,
        ): DirectDebitMandateStanding {
            val active = mandates.firstOrNull { it.status == DirectDebitMandateStatus.APPROVED }
            val inFlight = mandates.firstOrNull { it.status in IN_FLIGHT }
            val lapsesOn = active?.let { lapsesOn(it) }
            val lastSigned = mandates.firstOrNull { it.signedAt != null }
            val suspendedByRevocation = active == null && suspends(lastSigned)
            return DirectDebitMandateStanding(
                active = active,
                inFlight = inFlight,
                lapsesOn = lapsesOn,
                lapsed = lapsesOn != null && !today.isBefore(lapsesOn),
                suspendedByRevocation = suspendedByRevocation,
                revoked = if (suspendedByRevocation) lastSigned else null,
                nonPaymentSuspendedSince = nonPaymentSuspendedSince,
            )
        }

        /**
         * Whether signed mandate [mandate], once ended, suspends the collection: `CANCELED` by a revocation, or for an
         * unknown reason (mandates ended before F6 bis). A replacement never does.
         */
        fun suspends(mandate: DirectDebitMandate?): Boolean =
            mandate?.status == DirectDebitMandateStatus.CANCELED && mandate.endReason?.isRevocation != false
    }

    /**
     * Where association [associationId] stands today. Loads every mandate of the association (newest first, index
     * `idx_direct_debit_mandates_association_created`) and reads three facts from them in memory, deliberately
     * (exception to the filter-in-the-query rule): the set is one row per signature request, a handful per
     * association, and one query serves the active, in-flight and last-signed mandates on every public widget read.
     * A second query reads the suspension for non-payment in force (partial unique index `uq_billing_suspensions_active`).
     */
    @Transactional(readOnly = true)
    fun standing(associationId: UUID): DirectDebitMandateStanding =
        standingOf(
            mandateRepository.findByAssociationIdOrderByCreatedAtDesc(associationId),
            LocalDate.now(clock.withZone(PARIS)),
            suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId)?.suspendedAt,
        )

    /** Whether donation collection of association [associationId] is suspended, by a revocation or for non-payment. */
    @Transactional(readOnly = true)
    fun isCollectSuspended(associationId: UUID): Boolean = standing(associationId).collectSuspended

    /**
     * The state of the "Mandat de prélèvement" tab for the association of user [userId]: the mandate shown
     * ([DirectDebitMandateStanding.shown]), the request awaiting its signature, the last signer declared (to prefill
     * the form), CommonLink as creditor (the same source as the PDF), whether it can be revoked
     * ([DirectDebitMandateRevocationGuard], read only with a signed mandate), who revoked the mandate suspending the
     * collection (the « Révoquer » button or not, Q4), whether an invoice is to pay by transfer
     * ([BillingTransferDueReader], sentence J3), and since when the collection is suspended for non-payment (banner B4c;
     * the tab's state and `collectSuspended` keep reading the revocation only) with, while it is, the debit date of the
     * invoices taken up on a new mandate ([BillingTransferDueReader.dueInvoicesDebitOn]).
     *
     * @throws UserNotFoundException when [userId] has no association profile (404).
     */
    @Transactional(readOnly = true)
    fun stateFor(userId: UUID): DirectDebitMandateStateResponse {
        val profile = profileRepository.findByUserId(userId)
            .orElseThrow { UserNotFoundException("Association profile not found for user $userId") }
        val standing = standing(profile.id!!)
        val active = standing.active
        val inFlight = standing.inFlight
        val shown = standing.shown
        val blocker = active?.let { revocationGuard.blockerOf(profile.id!!) }
        val state = when {
            active != null && standing.lapsed -> DirectDebitMandateTabState.LAPSED
            active != null -> DirectDebitMandateTabState.ACTIVE
            inFlight != null -> DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS
            standing.suspendedByRevocation -> DirectDebitMandateTabState.REVOKED
            else -> DirectDebitMandateTabState.NONE
        }
        return DirectDebitMandateStateResponse(
            state = state,
            replacementInProgress = active != null && inFlight != null,
            uniqueMandateReference = shown?.uniqueMandateReference,
            maskedIban = shown?.let { IbanMask.mask(it.iban) },
            signedOn = signedOn(shown?.signedAt),
            signerName = shown?.signerName,
            signerRole = shown?.signerRole,
            signaturePlace = shown?.signaturePlace,
            lapsesOn = standing.lapsesOn,
            lastDebitOn = parisDate(shown?.lastDebitPresentedAt),
            revokedOn = parisDate(standing.revoked?.revokedAt),
            pdfAvailable = shown != null && documentRepository.existsByMandateId(shown.id!!),
            collectSuspended = standing.suspendedByRevocation,
            pendingRequest = inFlight?.let { DirectDebitMandatePendingRequest(it.requestedAt, it.signerName, it.signerRole) },
            lastSignerName = profile.debitMandateSignerName,
            lastSignerRole = profile.debitMandateSignerRole,
            creditorName = creditor.name,
            creditorIdentifier = creditor.ics,
            revocable = (active != null || inFlight != null) && blocker == null,
            revocationBlockedBy = blocker,
            revokedByAssociation = standing.revoked?.endReason == DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION,
            invoicesToPayByTransfer = transferDueReader.hasInvoiceToPayByTransfer(profile.id!!),
            nonPaymentSuspendedOn = parisDate(standing.nonPaymentSuspendedSince),
            dueInvoicesDebitOn = if (standing.suspendedForNonPayment) transferDueReader.dueInvoicesDebitOn(profile.id!!) else null,
        )
    }
}
