package org.commonlink.event

import java.util.UUID

/**
 * A SEPA direct debit mandate has just moved to `APPROVED` (signed at Qonto, seen by a re-read). Published once per
 * mandate by `DirectDebitMandateStateApplier.apply`, inside the transaction that writes the move: what follows a
 * signature (PDF, copy e-mail) listens to it.
 *
 * @param mandateId The mandate (`direct_debit_mandates.id`).
 */
data class DirectDebitMandateApprovedEvent(val mandateId: UUID)
