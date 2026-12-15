-- Rollback of V122__direct_debit_mandate_end_reason_no_automatic_end.sql.
-- Restores the V121 CHECKs, AUTOMATIC_END included.

ALTER TABLE direct_debit_mandates
    DROP CONSTRAINT IF EXISTS chk_direct_debit_mandates_end_reason_requested,
    DROP CONSTRAINT IF EXISTS chk_direct_debit_mandates_end_reason;

ALTER TABLE direct_debit_mandates
    ADD CONSTRAINT chk_direct_debit_mandates_end_reason CHECK (end_reason IN (
        'REVOKED_BY_ASSOCIATION', 'CANCELED_OUTSIDE', 'REVOKED_BY_BANK', 'AUTOMATIC_END', 'REPLACED')),
    ADD CONSTRAINT chk_direct_debit_mandates_end_reason_requested CHECK (end_reason_requested IN (
        'REVOKED_BY_ASSOCIATION', 'CANCELED_OUTSIDE', 'REVOKED_BY_BANK', 'AUTOMATIC_END', 'REPLACED'));
