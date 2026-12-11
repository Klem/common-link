-- Billing sprint, F4: the monthly invoice is issued at Qonto on the 1st, then sent (by the e-invoicing network or as a
-- PDF in CommonLink's e-mail); plan F4.6 of .tasks/todo.md, choices C2 to C4, C10 to C12 and C17 (adjusted on 09/12).
-- Numbered V117: V116 (F3 bis, billing_invoice_lines) is the highest number in the tree, on every branch and in the
-- local database (applied 09/12); staging and prod at V106 (all read on 09/12). Klem applies V117 locally himself.
--
-- billing_invoices:
--   * status: CALCULATED -> ISSUING (row written before the creation call at Qonto, C3) -> ISSUED (created at Qonto,
--     totals equal to ours) -> SENT (our e-mail sent, the prior notification); BLOCKED when Qonto's totals differ from
--     ours or several Qonto invoices match after an uncertain outcome (neither sent nor debited). Identical to the Kotlin
--     enum BillingInvoiceStatus. The inline CHECK of V114 is dropped by its PostgreSQL name WITHOUT IF EXISTS (read on
--     localhost on 09/12): a wrong name must fail the deployment, not leave two status CHECKs alive.
--   * issue_requested_at: first creation attempt at Qonto; lower bound of the search after an uncertain outcome.
--   * claimed_at: lease of one instance on the invoice (10 minutes, a code constant), so that two instances never call
--     Qonto for the same invoice at once (C4); no transaction is held during an HTTP call.
--   * issue_problem: why an invoice waits (CALCULATED / ISSUED) or is BLOCKED; identical to BillingInvoiceIssueProblem.
--   * sent_at, sent_channel, announced_settlement: when our e-mail left (date of the prior notification, read by F5),
--     by which channel the invoice went (BillingInvoiceSendChannel), and what the e-mail announced: a direct debit or a
--     transfer (BillingInvoiceSettlement, F5 reads it).
--   * Consistency CHECKs (F5 and F6 widen them to their own statuses): ISSUING has its first attempt and its dates;
--     ISSUED and SENT have the Qonto id, number and dates; SENT has its sending columns; BLOCKED has its reason; the due
--     date is after the issue date. The 10-day notice (decision 5) is a code constant (BillingPeriod.MIN_NOTICE_DAYS),
--     not a CHECK: a contractual delay must not need a migration to change (C17, adjusted on 09/12).
--   * Existing rows are all CALCULATED with every new column empty: they pass every new CHECK. No new UNIQUE on an
--     existing table, so no duplicate check is needed.
--   * idx_billing_invoices_in_progress: the reads of the issue pass (statuses to issue, then to send, ordered by billed
--     month then creation), partial so that it never grows with the history.
--
-- billing_invoice_documents: the PDF of the invoice read at Qonto, one per invoice, kept for both sendings and for the
--   Billing tab (F8 reads it: a GET of ours never calls Qonto). A table of its own, as V111, so that the bytes are never
--   loaded with an invoice. Never deleted, no ON DELETE.
--
-- Schema only: no UPDATE, no backfill.

ALTER TABLE billing_invoices DROP CONSTRAINT billing_invoices_status_check;
ALTER TABLE billing_invoices ADD CONSTRAINT chk_billing_invoices_status
    CHECK (status IN ('CALCULATED', 'ISSUING', 'ISSUED', 'SENT', 'BLOCKED'));

ALTER TABLE billing_invoices
    ADD COLUMN issue_requested_at   TIMESTAMPTZ,
    ADD COLUMN claimed_at           TIMESTAMPTZ,
    ADD COLUMN issue_problem        VARCHAR(40),
    ADD COLUMN sent_at              TIMESTAMPTZ,
    ADD COLUMN sent_channel         VARCHAR(16),
    ADD COLUMN announced_settlement VARCHAR(16);

ALTER TABLE billing_invoices
    ADD CONSTRAINT chk_billing_invoices_issue_problem CHECK (issue_problem IN (
        'LINES_MISMATCH', 'REFERENCED_INVOICE_NOT_ISSUED', 'NO_CONTACT_EMAIL', 'NO_QONTO_CLIENT', 'INCOMPLETE_PROFILE',
        'QONTO_CLIENT_REFUSED', 'QONTO_INVOICE_REFUSED', 'QONTO_UNAVAILABLE', 'EMAIL_FAILED', 'TOTAL_MISMATCH',
        'AMBIGUOUS_QONTO_MATCH')),
    ADD CONSTRAINT chk_billing_invoices_sent_channel CHECK (sent_channel IN ('E_INVOICE', 'EMAIL')),
    ADD CONSTRAINT chk_billing_invoices_announced_settlement CHECK (announced_settlement IN ('DIRECT_DEBIT', 'TRANSFER')),
    ADD CONSTRAINT chk_billing_invoices_issuing CHECK (
        status <> 'ISSUING' OR (issue_requested_at IS NOT NULL AND issue_date IS NOT NULL AND due_date IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_issued CHECK (
        status NOT IN ('ISSUED', 'SENT')
        OR (qonto_invoice_id IS NOT NULL AND qonto_invoice_number IS NOT NULL AND issue_date IS NOT NULL
            AND due_date IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_sent CHECK (
        status <> 'SENT' OR (sent_at IS NOT NULL AND sent_channel IS NOT NULL AND announced_settlement IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_blocked CHECK (status <> 'BLOCKED' OR issue_problem IS NOT NULL),
    ADD CONSTRAINT chk_billing_invoices_due_after_issue CHECK (due_date > issue_date);

CREATE INDEX idx_billing_invoices_in_progress ON billing_invoices (period_month, created_at)
    WHERE status IN ('CALCULATED', 'ISSUING', 'ISSUED');

CREATE TABLE billing_invoice_documents (
    invoice_id UUID         NOT NULL PRIMARY KEY REFERENCES billing_invoices (id),
    file_name  VARCHAR(255) NOT NULL,
    pdf_bytes  BYTEA        NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL
);
