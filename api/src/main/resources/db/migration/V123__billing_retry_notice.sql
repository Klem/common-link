-- Billing sprint part 2, Q1 (Julian, 15/12/2026; Klem, 16/12): a debit refused or canceled by Qonto, rejected because of
-- an error on CommonLink's side, not created at Qonto in time, created with another amount, or a contestation lifted
-- too late, follows the normal path: a new presentation announced by e-mail (notice RETRY), never a transfer. Those
-- invoices no longer become SETTLEMENT_FAILED; a refund contested as unauthorized (MD01) still does.
-- Numbered V123: V122 is the highest number in the tree, on every branch and in staging (local holds V121, prod V119).
-- Klem applies it locally himself.
--
-- billing_invoice_notices:
--   * kind gains RETRY; identical to the Kotlin enum BillingInvoiceNoticeKind. The inline CHECK of V120 is dropped by
--     its generated name WITHOUT IF EXISTS (a wrong name must fail the deployment, not leave two CHECKs alive), then
--     re-added under an explicit name.
--   * debit_id becomes nullable: a RETRY has no debit of its own when none was created at Qonto in time (no row) or
--     when its contestation was lifted too late (the last debit may already carry a notice). UNIQUE (debit_id) is
--     kept: at most one notice per failed debit (PostgreSQL lets several NULLs through).
--
-- billing_invoices:
--   * settlement_problem loses TOO_LATE_TO_PRESENT, DEBIT_REFUSED_BY_QONTO, AMOUNT_MISMATCH, DEBIT_FAILED and
--     CONTEST_LIFTED_TOO_LATE, no longer written; identical to BillingInvoiceSettlementProblem. Re-adding the CHECK
--     fails loudly if a row still holds one of them.
--
-- Schema only: no UPDATE, no backfill.

ALTER TABLE billing_invoice_notices DROP CONSTRAINT billing_invoice_notices_kind_check;

ALTER TABLE billing_invoice_notices
    ALTER COLUMN debit_id DROP NOT NULL,
    ADD CONSTRAINT chk_billing_invoice_notices_kind CHECK (kind IN ('REFUSED', 'REFUNDED', 'POSTPONED', 'TRANSFER', 'RETRY'));

ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_settlement_problem;

ALTER TABLE billing_invoices
    ADD CONSTRAINT chk_billing_invoices_settlement_problem CHECK (settlement_problem IN (
        'NO_MANDATE_IN_FORCE', 'MANDATE_REPLACED', 'QONTO_INVOICE_NOT_PAYABLE', 'DEBIT_REVERSED'));
