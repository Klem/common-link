-- Rollback of V117__billing_invoice_issue.sql.
-- Fails while an invoice is past CALCULATED (ISSUING, ISSUED, SENT, BLOCKED): the restored V114 CHECK refuses it. Wanted:
-- an invoice issued at Qonto must not silently lose its Qonto state.

DROP TABLE IF EXISTS billing_invoice_documents;
DROP INDEX IF EXISTS idx_billing_invoices_in_progress;

ALTER TABLE billing_invoices
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_due_after_issue,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_blocked,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_sent,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_issued,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_issuing,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_announced_settlement,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_sent_channel,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_issue_problem;

ALTER TABLE billing_invoices
    DROP COLUMN IF EXISTS announced_settlement,
    DROP COLUMN IF EXISTS sent_channel,
    DROP COLUMN IF EXISTS sent_at,
    DROP COLUMN IF EXISTS issue_problem,
    DROP COLUMN IF EXISTS claimed_at,
    DROP COLUMN IF EXISTS issue_requested_at;

ALTER TABLE billing_invoices DROP CONSTRAINT IF EXISTS chk_billing_invoices_status;
ALTER TABLE billing_invoices ADD CONSTRAINT billing_invoices_status_check CHECK (status IN ('CALCULATED'));
