-- Rollback of V123__billing_retry_notice.sql.
-- Restores the V120 CHECKs and debit_id NOT NULL. Fails while a notice is RETRY or has no debit: the restored
-- constraints refuse it. Wanted: an invoice must not silently lose the notice of its next presentation.

ALTER TABLE billing_invoices DROP CONSTRAINT IF EXISTS chk_billing_invoices_settlement_problem;

ALTER TABLE billing_invoices
    ADD CONSTRAINT chk_billing_invoices_settlement_problem CHECK (settlement_problem IN (
        'TOO_LATE_TO_PRESENT', 'NO_MANDATE_IN_FORCE', 'MANDATE_REPLACED', 'QONTO_INVOICE_NOT_PAYABLE',
        'DEBIT_REFUSED_BY_QONTO', 'AMOUNT_MISMATCH', 'DEBIT_FAILED', 'DEBIT_REVERSED', 'CONTEST_LIFTED_TOO_LATE'));

ALTER TABLE billing_invoice_notices
    DROP CONSTRAINT IF EXISTS chk_billing_invoice_notices_kind,
    ALTER COLUMN debit_id SET NOT NULL,
    ADD CONSTRAINT billing_invoice_notices_kind_check CHECK (kind IN ('REFUSED', 'REFUNDED', 'POSTPONED', 'TRANSFER'));
