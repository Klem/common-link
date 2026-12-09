-- Rollback of V116__billing_invoice_lines.sql.

DROP TABLE IF EXISTS billing_invoice_lines;
ALTER TABLE billing_invoices DROP CONSTRAINT IF EXISTS uq_billing_invoices_id_period;
