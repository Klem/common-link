-- Rollback of V121__direct_debit_mandate_end.sql.
-- The mandate e-mails are dropped with their table; the end reasons, the revocation and take-up marks and the announced
-- mandate of the invoices are lost with their columns.

DROP TABLE IF EXISTS direct_debit_mandate_notices;

ALTER TABLE billing_invoices
    DROP COLUMN IF EXISTS announced_mandate_id;

ALTER TABLE direct_debit_mandates
    DROP CONSTRAINT IF EXISTS chk_direct_debit_mandates_end_reason_requested,
    DROP CONSTRAINT IF EXISTS chk_direct_debit_mandates_end_reason,
    DROP COLUMN IF EXISTS due_announced_at,
    DROP COLUMN IF EXISTS revocation_applied_at,
    DROP COLUMN IF EXISTS end_reason_requested,
    DROP COLUMN IF EXISTS end_reason;
