package org.commonlink.repository

import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

/**
 * E-mails to the associations about their SEPA direct debit mandate ([DirectDebitMandateNotice], billing sprint
 * F6 bis). Written by the billing pass; the sending reads come with the lots that send them.
 */
interface DirectDebitMandateNoticeRepository : JpaRepository<DirectDebitMandateNotice, UUID> {

    /** The notice of [kind] for mandate [mandateId], if any (backed by `uq_direct_debit_mandate_notices_kind`). */
    fun findByMandateIdAndKind(mandateId: UUID, kind: DirectDebitMandateNoticeKind): DirectDebitMandateNotice?
}
