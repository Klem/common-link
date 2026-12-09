-- Billing sprint, follow-up of F4 (conventions review of 7240cd1, finding R2; Klem's decision of 09/12: « Reporter au 15
-- suivant »): our invoice e-mail, which is the prior notification of the debit, may leave after the issue date (PDF not
-- ready, Qonto unreachable, e-mail failure). When it leaves with less than 10 days before the invoice's due date, or
-- after it, the debit (or the transfer deadline) it announces moves to the next 15th that leaves 10 days; the Qonto invoice keeps its
-- printed due date and no penalty applies. F5 debits at the announced date, so it is stored on the invoice.
-- Numbered V118: V117 (F4) is the highest number in the tree and on every branch; local database at V116, staging and
-- prod at V106 (all read on 09/12). Klem applies V117 then V118 locally himself.
--
-- billing_invoices:
--   * announced_settlement_date: the date our e-mail announced: the debit date for a DIRECT_DEBIT, the deadline of the
--     transfer for a TRANSFER. Equal to due_date, or a later 15th when the e-mail left too late
--     (BillingPeriod.announcedSettlementDateOf). Required once SENT; never before the due date. The 10 days of notice
--     stay a code constant (BillingPeriod.MIN_NOTICE_DAYS), not a CHECK (C17, adjusted on 09/12).
--   * issued_at: when the invoice became ISSUED (created at Qonto with our totals). An ISSUED invoice that has waited
--     more than 24 hours since then for its PDF or for Qonto is alerted once (issue_problem QONTO_DELAYED). Required for
--     ISSUED and SENT.
--   * chk_billing_invoices_issue_problem, chk_billing_invoices_issued and chk_billing_invoices_sent (V117) are replaced:
--     dropped by name WITHOUT IF EXISTS (a wrong name must fail the deployment, not leave two CHECKs alive), then added
--     again with the new value or column. No database holds V117 yet (see above): no row to check.
--
-- Schema only: no UPDATE, no backfill.

ALTER TABLE billing_invoices
    ADD COLUMN issued_at                 TIMESTAMPTZ,
    ADD COLUMN announced_settlement_date DATE;

ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_issue_problem;
ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_issued;
ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_sent;

ALTER TABLE billing_invoices
    ADD CONSTRAINT chk_billing_invoices_issue_problem CHECK (issue_problem IN (
        'LINES_MISMATCH', 'REFERENCED_INVOICE_NOT_ISSUED', 'NO_CONTACT_EMAIL', 'NO_QONTO_CLIENT', 'INCOMPLETE_PROFILE',
        'QONTO_CLIENT_REFUSED', 'QONTO_INVOICE_REFUSED', 'QONTO_UNAVAILABLE', 'EMAIL_FAILED', 'QONTO_DELAYED',
        'TOTAL_MISMATCH', 'AMBIGUOUS_QONTO_MATCH')),
    ADD CONSTRAINT chk_billing_invoices_issued CHECK (
        status NOT IN ('ISSUED', 'SENT')
        OR (qonto_invoice_id IS NOT NULL AND qonto_invoice_number IS NOT NULL AND issue_date IS NOT NULL
            AND due_date IS NOT NULL AND issued_at IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_sent CHECK (
        status <> 'SENT'
        OR (sent_at IS NOT NULL AND sent_channel IS NOT NULL AND announced_settlement IS NOT NULL
            AND announced_settlement_date IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_announced_after_due CHECK (announced_settlement_date >= due_date);
