package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant
import java.util.UUID

/**
 * The e-mail a [BillingSuspensionNotice] sends (column `billing_suspension_notices.kind`, CHECK in V125, identical to
 * these entries). Never rename one.
 */
enum class BillingSuspensionNoticeKind {
    /** « La collecte de vos campagnes est suspendue » (Julian's text of 17/12/2026), queued with the suspension. */
    SUSPENDED,

    /** « La collecte de vos campagnes reprend » (Julian's text of 17/12/2026), queued with the lifting. */
    LIFTED,
}

/**
 * One e-mail to an association about its suspension for non-payment (billing sprint part 2, Julian's answers of
 * 17/12/2026; table `billing_suspension_notices`, V125). One per suspension and kind (`UNIQUE (suspension_id, kind)`),
 * inserted by [org.commonlink.service.BillingSuspensionStore] in the same transaction as the suspension or its lifting
 * (transactional outbox), then sent by [org.commonlink.service.BillingSuspensionNoticeService] under a lease
 * ([claimedAt]), closed once: [sentAt] or [canceledAt]. Never deleted.
 */
@Entity
@Table(
    name = "billing_suspension_notices",
    uniqueConstraints = [UniqueConstraint(name = "uq_billing_suspension_notices_kind", columnNames = ["suspension_id", "kind"])],
)
class BillingSuspensionNotice(

    /** Generated in Kotlin before the insert. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID = UUID.randomUUID(),

    /** The [BillingSuspension] the e-mail is about. */
    @Column(name = "suspension_id", nullable = false, updatable = false)
    val suspensionId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false, length = 16)
    val kind: BillingSuspensionNoticeKind,

    /** Lease of the instance sending the e-mail. */
    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,

    /** When the e-mail left. */
    @Column(name = "sent_at")
    var sentAt: Instant? = null,

    /** When the e-mail became useless before leaving (see [org.commonlink.service.BillingSuspensionNoticeService]). */
    @Column(name = "canceled_at")
    var canceledAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
) {
    /** Ids, kind and state only. */
    override fun toString(): String =
        "BillingSuspensionNotice(id=$id, suspensionId=$suspensionId, kind=$kind, sent=${sentAt != null}, canceled=${canceledAt != null})"
}
