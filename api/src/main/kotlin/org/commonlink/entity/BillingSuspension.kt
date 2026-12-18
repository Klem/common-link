package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * How a suspension for non-payment ended (column `billing_suspensions.lift_cause`, CHECK in V124, identical to these
 * entries). Never rename one.
 */
enum class BillingSuspensionLiftCause {
    /** Lifted by a curator, with a reason (e.g. after a payment plan). */
    MANUAL,

    /** Lifted by the debit pass once nothing is due any more ([org.commonlink.service.BillingTransferDueReader.hasInvoiceDue]). */
    AUTOMATIC,
}

/**
 * A suspension of an association's donation collection for non-payment (billing sprint part 2, point 4, F9; table
 * `billing_suspensions`, V124). Decided by a curator while an invoice is « à régler par virement », never automatic;
 * same effect as the revocation of the direct debit mandate while in force ([liftedAt] null): donations refused,
 * publication blocked, campaigns keep their status ([org.commonlink.service.DirectDebitMandateStandingService]). Lifted
 * by a curator ([BillingSuspensionLiftCause.MANUAL], with a reason) or by the debit pass
 * ([BillingSuspensionLiftCause.AUTOMATIC]). At most one in force per association (`uq_billing_suspensions_active`); the
 * row is kept after its lifting. Written only by [org.commonlink.service.BillingSuspensionStore].
 */
@Entity
@Table(name = "billing_suspensions")
class BillingSuspension(

    /** Generated in Kotlin. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID = UUID.randomUUID(),

    @Column(name = "association_id", nullable = false, updatable = false)
    val associationId: UUID,

    @Column(name = "suspended_at", nullable = false, updatable = false)
    val suspendedAt: Instant,

    /** The curator ([User] id) who decided it. */
    @Column(name = "suspended_by", nullable = false, updatable = false)
    val suspendedBy: UUID,

    /** Why, trimmed, at most [org.commonlink.service.BillingSuspensionService.REASON_MAX_LENGTH] characters. */
    @Column(name = "reason", nullable = false, updatable = false, length = 500)
    val reason: String,

    /**
     * The day the formal notice was sent by hand to the association (article 31; V125), entered by the curator: at least
     * [org.commonlink.service.BillingSuspensionService.FORMAL_NOTICE_MIN_DAYS] days before the suspension and never in the
     * future (Paris days, checked by [org.commonlink.service.BillingSuspensionService.suspend]). Cited by the suspension
     * e-mail.
     */
    @Column(name = "formal_notice_sent_on", nullable = false, updatable = false)
    val formalNoticeSentOn: LocalDate,

    /** When it was lifted; null while in force. */
    @Column(name = "lifted_at")
    var liftedAt: Instant? = null,

    /** How it was lifted; set with [liftedAt]. */
    @Enumerated(EnumType.STRING)
    @Column(name = "lift_cause", length = 16)
    var liftCause: BillingSuspensionLiftCause? = null,

    /** The curator who lifted it ([BillingSuspensionLiftCause.MANUAL] only). */
    @Column(name = "lifted_by")
    var liftedBy: UUID? = null,

    /** Why the curator lifted it ([BillingSuspensionLiftCause.MANUAL] only). */
    @Column(name = "lift_reason", length = 500)
    var liftReason: String? = null,
)
