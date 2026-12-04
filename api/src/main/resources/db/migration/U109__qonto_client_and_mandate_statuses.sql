-- Rollback of V109__qonto_client_and_mandate_statuses.sql.
-- Restoring the V108 CHECK fails while a row holds EXPIRED, DECLINED or UNRECOGNISED: such rows are left for a human
-- to look at, never rewritten here (schema only).

ALTER TABLE direct_debit_mandates
    DROP CONSTRAINT IF EXISTS direct_debit_mandates_status_check;

ALTER TABLE direct_debit_mandates
    ADD CONSTRAINT direct_debit_mandates_status_check
        CHECK (status IN ('REQUESTED', 'CREATION_FAILED', 'PENDING_SIGNATURE', 'APPROVED', 'CANCELED'));

DROP INDEX IF EXISTS uq_association_profiles_qonto_client_id;

ALTER TABLE association_profiles
    DROP COLUMN IF EXISTS qonto_client_id;
