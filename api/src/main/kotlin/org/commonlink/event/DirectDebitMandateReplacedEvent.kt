package org.commonlink.event

import java.util.UUID

/**
 * A signed SEPA direct debit mandate has just been replaced (account change, or new signature of a lapsed mandate): it
 * moved from `APPROVED` to `REPLACED` in the transaction that made its replacement `APPROVED`. Published by
 * `DirectDebitMandateStateApplier.apply`; after the commit, the replaced mandate is canceled at Qonto
 * (`DirectDebitMandateService.onReplaced`).
 *
 * @param mandateId The replaced mandate (`direct_debit_mandates.id`), not its replacement.
 */
data class DirectDebitMandateReplacedEvent(val mandateId: UUID)
