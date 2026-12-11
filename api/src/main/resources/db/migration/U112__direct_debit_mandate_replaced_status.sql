-- Rollback of V112__direct_debit_mandate_replaced_status.sql.
-- Restoring the V109 CHECK fails while a row holds REPLACED: such rows are left for a human to look at, never
-- rewritten here (schema only).

DROP INDEX IF EXISTS idx_direct_debit_mandates_replaced;

ALTER TABLE direct_debit_mandates
    DROP CONSTRAINT IF EXISTS direct_debit_mandates_status_check;

ALTER TABLE direct_debit_mandates
    ADD CONSTRAINT direct_debit_mandates_status_check
        CHECK (status IN ('REQUESTED', 'CREATION_FAILED', 'PENDING_SIGNATURE', 'APPROVED', 'CANCELED', 'EXPIRED',
                          'DECLINED', 'UNRECOGNISED'));
