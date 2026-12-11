-- Rollback of V118__billing_invoice_announced_settlement_date.sql.
-- Fails while an invoice carries the reason QONTO_DELAYED: the restored V117 CHECK refuses it. Wanted: a waiting invoice
-- must not silently lose its reason.

ALTER TABLE billing_invoices
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_announced_after_due,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_sent,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_issued,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_issue_problem;

ALTER TABLE billing_invoices
    ADD CONSTRAINT chk_billing_invoices_issue_problem CHECK (issue_problem IN (
        'LINES_MISMATCH', 'REFERENCED_INVOICE_NOT_ISSUED', 'NO_CONTACT_EMAIL', 'NO_QONTO_CLIENT', 'INCOMPLETE_PROFILE',
        'QONTO_CLIENT_REFUSED', 'QONTO_INVOICE_REFUSED', 'QONTO_UNAVAILABLE', 'EMAIL_FAILED', 'TOTAL_MISMATCH',
        'AMBIGUOUS_QONTO_MATCH')),
    ADD CONSTRAINT chk_billing_invoices_issued CHECK (
        status NOT IN ('ISSUED', 'SENT')
        OR (qonto_invoice_id IS NOT NULL AND qonto_invoice_number IS NOT NULL AND issue_date IS NOT NULL
            AND due_date IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_sent CHECK (
        status <> 'SENT' OR (sent_at IS NOT NULL AND sent_channel IS NOT NULL AND announced_settlement IS NOT NULL));

ALTER TABLE billing_invoices
    DROP COLUMN IF EXISTS announced_settlement_date,
    DROP COLUMN IF EXISTS issued_at;
