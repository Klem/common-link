-- Rollback of V125__billing_suspension_notice_and_invoice_contests.sql.
-- The suspension e-mails (sent, canceled or still to send) are lost with their table, the formal notice dates with
-- their column; the compliance journal keeps its entries (BILLING_SUSPENSION_DECIDED carries formalNoticeSentOn).
-- The history of the invoice contestations is lost with its table; the one in force stays on billing_invoices.

DROP INDEX IF EXISTS idx_billing_invoice_contests_invoice;
DROP INDEX IF EXISTS uq_billing_invoice_contests_active;

DROP TABLE IF EXISTS billing_invoice_contests;

DROP INDEX IF EXISTS idx_billing_suspension_notices_pending;

DROP TABLE IF EXISTS billing_suspension_notices;

ALTER TABLE billing_suspensions
    DROP COLUMN IF EXISTS formal_notice_sent_on;
