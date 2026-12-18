-- Billing sprint part 2, F6 bis: no automatic end of a SEPA direct debit mandate (Julian, 15/12/2026, option 2). A
-- mandate stays in force after the last campaign closure, until the association revokes it (« Révoquer », allowed once
-- nothing is due and no campaign is published, paused or waiting for a revert to draft; a draft never blocks). The end
-- reason AUTOMATIC_END is withdrawn from the Kotlin enum DirectDebitMandateEndReason, and from both CHECKs of V121.
-- Numbered V122: V121 is the highest number in the tree and on every branch; it may already be applied locally, so it
-- is left untouched. Staging and prod (V119) receive V120, V121 and V122 together. Klem applies it locally himself.
--
-- The constraints are dropped by their V121 names WITHOUT IF EXISTS: a wrong name must fail the deployment, not leave
-- the old CHECK alive. Re-adding them fails loudly if a row holds AUTOMATIC_END (never written: the automatic end was
-- never deployed, and the local debit pass is off by default). Schema only: no UPDATE, no backfill.

ALTER TABLE direct_debit_mandates
    DROP CONSTRAINT chk_direct_debit_mandates_end_reason,
    DROP CONSTRAINT chk_direct_debit_mandates_end_reason_requested;

ALTER TABLE direct_debit_mandates
    ADD CONSTRAINT chk_direct_debit_mandates_end_reason CHECK (end_reason IN (
        'REVOKED_BY_ASSOCIATION', 'CANCELED_OUTSIDE', 'REVOKED_BY_BANK', 'REPLACED')),
    ADD CONSTRAINT chk_direct_debit_mandates_end_reason_requested CHECK (end_reason_requested IN (
        'REVOKED_BY_ASSOCIATION', 'CANCELED_OUTSIDE', 'REVOKED_BY_BANK', 'REPLACED'));
