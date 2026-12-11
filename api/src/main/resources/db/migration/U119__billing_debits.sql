-- Rollback of V119__billing_debits.sql.
-- Fails while an invoice is DEBITING, PAID or SETTLEMENT_FAILED: the restored V118 status CHECK refuses it. Wanted: an
-- invoice must not silently lose what happened to its debit. The debit rows and reminders are dropped with their tables.

DROP TABLE IF EXISTS billing_debit_reminders;
DROP TABLE IF EXISTS billing_debits;

DROP INDEX IF EXISTS idx_billing_invoices_to_mark_paid;
DROP INDEX IF EXISTS idx_billing_invoices_to_debit;

ALTER TABLE billing_invoices
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_settlement_failed,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_paid,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_debiting,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_sent,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_issued,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_settlement_problem,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_status;

ALTER TABLE billing_invoices
    ADD CONSTRAINT chk_billing_invoices_status CHECK (status IN ('CALCULATED', 'ISSUING', 'ISSUED', 'SENT', 'BLOCKED')),
    ADD CONSTRAINT chk_billing_invoices_issued CHECK (
        status NOT IN ('ISSUED', 'SENT')
        OR (qonto_invoice_id IS NOT NULL AND qonto_invoice_number IS NOT NULL AND issue_date IS NOT NULL
            AND due_date IS NOT NULL AND issued_at IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_sent CHECK (
        status <> 'SENT'
        OR (sent_at IS NOT NULL AND sent_channel IS NOT NULL AND announced_settlement IS NOT NULL
            AND announced_settlement_date IS NOT NULL));

ALTER TABLE billing_invoices
    DROP COLUMN IF EXISTS qonto_marked_paid_at,
    DROP COLUMN IF EXISTS settlement_problem;
