-- Rollback of V114__billing_invoices.sql.

DROP TABLE IF EXISTS billing_runs;
DROP INDEX IF EXISTS idx_billing_invoice_donations_invoice;
DROP TABLE IF EXISTS billing_invoice_donations;
DROP TABLE IF EXISTS billing_invoices;
