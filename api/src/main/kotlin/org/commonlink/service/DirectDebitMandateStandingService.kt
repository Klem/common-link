package org.commonlink.service

import org.commonlink.config.SepaCreditorProperties
import org.commonlink.dto.DirectDebitMandateDueOnSignature
import org.commonlink.dto.DirectDebitMandatePendingRequest
import org.commonlink.dto.DirectDebitMandateStateResponse
import org.commonlink.dto.DirectDebitMandateTabState
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateDocumentRepository
import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.util.IbanMask
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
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
 * @param collectSuspended Whether donation collection is suspended by a revocation.
 * @param revoked The revoked mandate that suspends the collection; null unless [collectSuspended].
 * @param signedAfterRevocation Whether [active] was signed after a revocation: the signed mandate before it ended
 *   `CANCELED` by a revocation or for an unknown reason (the rule of [collectSuspended]), so its signature lifted a
 *   suspension; false after an account change, an automatic end, or a first signature (F6 bis).
 */
class DirectDebitMandateStanding(
    val active: DirectDebitMandate?,
    val inFlight: DirectDebitMandate?,
    val lapsesOn: LocalDate?,
    val lapsed: Boolean,
    val collectSuspended: Boolean,
    val revoked: DirectDebitMandate? = null,
    val signedAfterRevocation: Boolean = false,
) {
    /** A campaign may be published: a signed mandate, not lapsed (decisions 12 and 25). */
    val canPublish: Boolean get() = active != null && !lapsed

    /**
     * The mandate the "Mandat de prélèvement" tab shows, with its PDF: the signed one, else the revoked one while it
     * suspends the collection (SEPA mandate sprint S6.2).
     */
    val shown: DirectDebitMandate? get() = active ?: revoked

    /** Ids and flags only: safe to log. */
    override fun toString(): String =
        "DirectDebitMandateStanding(active=${active?.id}, inFlight=${inFlight?.id}, lapsed=$lapsed, " +
            "collectSuspended=$collectSuspended, revoked=${revoked?.id})"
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
 *   before its signature, a mandate expired at Qonto, a lapsed mandate or an automatic end
 *   ([DirectDebitMandateEndReason.AUTOMATIC_END]: tab state `NONE`) never suspend it. A new signed mandate lifts it.
 */
@Service
class DirectDebitMandateStandingService(
    private val mandateRepository: DirectDebitMandateRepository,
    private val profileRepository: AssociationProfileRepository,
    private val documentRepository: DirectDebitMandateDocumentRepository,
    private val creditor: SepaCreditorProperties,
    private val revocationGuard: DirectDebitMandateRevocationGuard,
    private val mandateNoticeRepository: DirectDebitMandateNoticeRepository,
    private val invoiceRepository: BillingInvoiceRepository,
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
         */
        fun standingOf(mandates: List<DirectDebitMandate>, today: LocalDate): DirectDebitMandateStanding {
            val active = mandates.firstOrNull { it.status == DirectDebitMandateStatus.APPROVED }
            val inFlight = mandates.firstOrNull { it.status in IN_FLIGHT }
            val lapsesOn = active?.let { lapsesOn(it) }
            val lastSigned = mandates.firstOrNull { it.signedAt != null }
            val collectSuspended = active == null && suspends(lastSigned)
            val previousSigned = active?.let { signed ->
                mandates.drop(mandates.indexOf(signed) + 1).firstOrNull { it.signedAt != null }
            }
            return DirectDebitMandateStanding(
                active = active,
                inFlight = inFlight,
                lapsesOn = lapsesOn,
                lapsed = lapsesOn != null && !today.isBefore(lapsesOn),
                collectSuspended = collectSuspended,
                revoked = if (collectSuspended) lastSigned else null,
                signedAfterRevocation = suspends(previousSigned),
            )
        }

        /**
         * Whether signed mandate [mandate], once ended, suspends the collection: `CANCELED` by a revocation, or for an
         * unknown reason (mandates ended before F6 bis). An automatic end or a replacement never does.
         */
        private fun suspends(mandate: DirectDebitMandate?): Boolean =
            mandate?.status == DirectDebitMandateStatus.CANCELED && mandate.endReason?.isRevocation != false
    }

    /**
     * Where association [associationId] stands today. Loads every mandate of the association (newest first, index
     * `idx_direct_debit_mandates_association_created`) and reads three facts from them in memory, deliberately
     * (exception to the filter-in-the-query rule): the set is one row per signature request, a handful per
     * association, and one query serves the active, in-flight and last-signed mandates on every public widget read.
     */
    @Transactional(readOnly = true)
    fun standing(associationId: UUID): DirectDebitMandateStanding =
        standingOf(mandateRepository.findByAssociationIdOrderByCreatedAtDesc(associationId), LocalDate.now(clock.withZone(PARIS)))

    /** Whether donation collection of association [associationId] is suspended by a revocation. */
    @Transactional(readOnly = true)
    fun isCollectSuspended(associationId: UUID): Boolean = standing(associationId).collectSuspended

    /**
     * The state of the "Mandat de prélèvement" tab for the association of user [userId]: the mandate shown
     * ([DirectDebitMandateStanding.shown]), the request awaiting its signature, the last signer declared (to prefill
     * the form), CommonLink as creditor (the same source as the PDF), and whether it can be revoked
     * ([DirectDebitMandateRevocationGuard], read only with a signed mandate).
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
            standing.collectSuspended -> DirectDebitMandateTabState.REVOKED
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
            collectSuspended = standing.collectSuspended,
            pendingRequest = inFlight?.let { DirectDebitMandatePendingRequest(it.requestedAt, it.signerName, it.signerRole) },
            lastSignerName = profile.debitMandateSignerName,
            lastSignerRole = profile.debitMandateSignerRole,
            creditorName = creditor.name,
            creditorIdentifier = creditor.ics,
            revocable = (active != null || inFlight != null) && blocker == null,
            revocationBlockedBy = blocker,
            dueOnSignature = active?.let { dueOnSignature(it) },
            signedAfterRevocation = standing.signedAfterRevocation,
        )
    }

    /**
     * The invoices due taken up on [mandate] (F6 bis plan H) once their e-mail left: those still `SENT` or `DEBITING` on
     * the date it announced, not contested. Database reads only.
     */
    private fun dueOnSignature(mandate: DirectDebitMandate): DirectDebitMandateDueOnSignature? {
        val notice = mandateNoticeRepository.findByMandateIdAndKind(mandate.id!!, DirectDebitMandateNoticeKind.SIGNED_WITH_DUE)
            ?.takeIf { it.sentAt != null } ?: return null
        val date = notice.collectionDate ?: return null
        val invoices = invoiceRepository.findByAssociationIdAndAnnouncedMandateIdOrderByPeriodMonthAsc(mandate.associationId, mandate.id!!)
            .filter {
                (it.status == BillingInvoiceStatus.SENT || it.status == BillingInvoiceStatus.DEBITING) &&
                    it.contestedAt == null && it.announcedSettlementDate == date
            }
        if (invoices.isEmpty()) return null
        return DirectDebitMandateDueOnSignature(invoices.fold(BigDecimal.ZERO) { sum, it -> sum + it.totalAmount }, date)
    }
}
