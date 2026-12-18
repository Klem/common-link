-- Rollback of V120__billing_debit_retries.sql.
-- Fails while an invoice is NOTICE_DUE or TRANSFER_DUE, or CONTEST_LIFTED_TOO_LATE: the restored V119 CHECKs refuse it.
-- Wanted: an invoice must not silently lose where its settlement stands. The notices are dropped with their table.

DROP TABLE IF EXISTS billing_invoice_notices;

DROP INDEX IF EXISTS idx_billing_invoices_contested;
DROP INDEX IF EXISTS idx_billing_invoices_to_unmark_paid;
DROP INDEX IF EXISTS idx_billing_invoices_to_check;

ALTER TABLE billing_invoices
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_contested,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_transfer_due,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_transfer_reason,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_notice_due,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_presentation,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_sent,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_issued,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_settlement_problem,
    DROP CONSTRAINT IF EXISTS chk_billing_invoices_status;

ALTER TABLE billing_invoices
    ADD CONSTRAINT chk_billing_invoices_status CHECK (status IN (
        'CALCULATED', 'ISSUING', 'ISSUED', 'SENT', 'DEBITING', 'PAID', 'SETTLEMENT_FAILED', 'BLOCKED')),
    ADD CONSTRAINT chk_billing_invoices_settlement_problem CHECK (settlement_problem IN (
        'TOO_LATE_TO_PRESENT', 'NO_MANDATE_IN_FORCE', 'MANDATE_REPLACED', 'QONTO_INVOICE_NOT_PAYABLE',
        'DEBIT_REFUSED_BY_QONTO', 'AMOUNT_MISMATCH', 'DEBIT_FAILED', 'DEBIT_REVERSED')),
    ADD CONSTRAINT chk_billing_invoices_issued CHECK (
        status NOT IN ('ISSUED', 'SENT', 'DEBITING', 'PAID', 'SETTLEMENT_FAILED')
        OR (qonto_invoice_id IS NOT NULL AND qonto_invoice_number IS NOT NULL AND issue_date IS NOT NULL
            AND due_date IS NOT NULL AND issued_at IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_sent CHECK (
        status NOT IN ('SENT', 'DEBITING', 'PAID', 'SETTLEMENT_FAILED')
        OR (sent_at IS NOT NULL AND sent_channel IS NOT NULL AND announced_settlement IS NOT NULL
            AND announced_settlement_date IS NOT NULL));

ALTER TABLE billing_invoices
    DROP COLUMN IF EXISTS qonto_checked_at,
    DROP COLUMN IF EXISTS contested_by,
    DROP COLUMN IF EXISTS contested_at,
    DROP COLUMN IF EXISTS transfer_reason,
    DROP COLUMN IF EXISTS notice_sent_at,
    DROP COLUMN IF EXISTS presentation;
