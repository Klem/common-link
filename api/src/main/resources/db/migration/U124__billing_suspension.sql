-- Rollback of V124__billing_suspension.sql.
-- The suspensions (in force and lifted) are lost with their table, the dates since which the invoices are to pay by
-- transfer with their column; the compliance journal keeps its entries.

ALTER TABLE billing_invoices
    DROP COLUMN IF EXISTS to_pay_by_transfer_since;

DROP INDEX IF EXISTS uq_billing_suspensions_active;

DROP TABLE IF EXISTS billing_suspensions;
