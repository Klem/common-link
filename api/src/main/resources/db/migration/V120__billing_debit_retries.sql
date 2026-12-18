-- Billing sprint part 2, F6: a rejected or refunded debit is presented again (notice at least 10 days before), then
-- postponed to a 15th, then left to a transfer; a transfer received at Qonto settles the invoice and cancels its
-- scheduled debit; a curator can hold an invoice while its amount is contested (plan F6 of .tasks/todo.md, C1 to C15).
-- Numbered V120: V119 is the highest number in the tree, on every branch, in staging and in prod (Klem, 14/12).
-- Klem applies it locally himself.
--
-- billing_invoices:
--   * status gains NOTICE_DUE (the next presentation of a failed debit is to be announced by e-mail) and TRANSFER_DUE
--     (« À régler par virement »). Identical to the Kotlin enum BillingInvoiceStatus. The V119 CHECKs are dropped by
--     name WITHOUT IF EXISTS (a wrong name must fail the deployment, not leave two CHECKs alive).
--   * settlement_problem gains CONTEST_LIFTED_TOO_LATE; identical to BillingInvoiceSettlementProblem.
--   * presentation: which presentation the announced date is for (1 = the invoice e-mail, 2 = new presentation after a
--     rejection or a refund, 3 = postponement to a 15th). The DEFAULT fills nothing but new rows: no invoice exists in
--     prod yet.
--   * notice_sent_at: when the e-mail announcing the current date left, for presentations 2 and 3 (1 keeps sent_at).
--   * transfer_reason: why an invoice is TRANSFER_DUE; identical to BillingInvoiceTransferReason.
--   * contested_at, contested_by: the curator who holds the invoice while its amount is contested (both or neither).
--   * qonto_checked_at: last re-read of the Qonto invoice looking for a transfer.
--   * chk_billing_invoices_issued and chk_billing_invoices_sent also cover the two new statuses, which come from SENT.
--
-- billing_invoice_notices: one e-mail to the association per failed debit (UNIQUE debit_id), inserted in the same
--   transaction as the invoice's transition (transactional outbox), sent by the debit pass with a lease (claimed_at).
--   collection_date is fixed before the sending and reused if the e-mail is sent again; null for a TRANSFER notice.
--   Never deleted: the history of the prior notifications of each presentation.
--
-- Schema only: no UPDATE, no backfill.

ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_status;
ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_settlement_problem;
ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_issued;
ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_sent;

ALTER TABLE billing_invoices
    ADD COLUMN presentation     SMALLINT    NOT NULL DEFAULT 1,
    ADD COLUMN notice_sent_at   TIMESTAMPTZ,
    ADD COLUMN transfer_reason  VARCHAR(32),
    ADD COLUMN contested_at     TIMESTAMPTZ,
    ADD COLUMN contested_by     UUID        REFERENCES users (id),
    ADD COLUMN qonto_checked_at TIMESTAMPTZ;

ALTER TABLE billing_invoices
    ADD CONSTRAINT chk_billing_invoices_status CHECK (status IN (
        'CALCULATED', 'ISSUING', 'ISSUED', 'SENT', 'DEBITING', 'NOTICE_DUE', 'TRANSFER_DUE', 'PAID', 'SETTLEMENT_FAILED',
        'BLOCKED')),
    ADD CONSTRAINT chk_billing_invoices_settlement_problem CHECK (settlement_problem IN (
        'TOO_LATE_TO_PRESENT', 'NO_MANDATE_IN_FORCE', 'MANDATE_REPLACED', 'QONTO_INVOICE_NOT_PAYABLE',
        'DEBIT_REFUSED_BY_QONTO', 'AMOUNT_MISMATCH', 'DEBIT_FAILED', 'DEBIT_REVERSED', 'CONTEST_LIFTED_TOO_LATE')),
    ADD CONSTRAINT chk_billing_invoices_issued CHECK (
        status NOT IN ('ISSUED', 'SENT', 'DEBITING', 'NOTICE_DUE', 'TRANSFER_DUE', 'PAID', 'SETTLEMENT_FAILED')
        OR (qonto_invoice_id IS NOT NULL AND qonto_invoice_number IS NOT NULL AND issue_date IS NOT NULL
            AND due_date IS NOT NULL AND issued_at IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_sent CHECK (
        status NOT IN ('SENT', 'DEBITING', 'NOTICE_DUE', 'TRANSFER_DUE', 'PAID', 'SETTLEMENT_FAILED')
        OR (sent_at IS NOT NULL AND sent_channel IS NOT NULL AND announced_settlement IS NOT NULL
            AND announced_settlement_date IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_presentation CHECK (presentation BETWEEN 1 AND 3),
    ADD CONSTRAINT chk_billing_invoices_notice_due CHECK (status <> 'NOTICE_DUE' OR announced_settlement = 'DIRECT_DEBIT'),
    ADD CONSTRAINT chk_billing_invoices_transfer_reason CHECK (transfer_reason IN (
        'POSTPONEMENT_FAILED', 'REFUND_WITHOUT_MANDATE', 'MANDATE_REVOKED', 'NO_MANDATE_IN_FORCE')),
    ADD CONSTRAINT chk_billing_invoices_transfer_due CHECK (status <> 'TRANSFER_DUE' OR transfer_reason IS NOT NULL),
    ADD CONSTRAINT chk_billing_invoices_contested CHECK ((contested_at IS NULL) = (contested_by IS NULL));

CREATE INDEX idx_billing_invoices_to_check ON billing_invoices (qonto_checked_at)
    WHERE status IN ('SENT', 'DEBITING', 'NOTICE_DUE', 'TRANSFER_DUE', 'SETTLEMENT_FAILED') AND qonto_marked_paid_at IS NULL;
CREATE INDEX idx_billing_invoices_to_unmark_paid ON billing_invoices (id)
    WHERE status <> 'PAID' AND qonto_marked_paid_at IS NOT NULL;
CREATE INDEX idx_billing_invoices_contested ON billing_invoices (id)
    WHERE status = 'DEBITING' AND contested_at IS NOT NULL;

CREATE TABLE billing_invoice_notices (
    id              UUID        NOT NULL PRIMARY KEY,
    invoice_id      UUID        NOT NULL REFERENCES billing_invoices (id),
    debit_id        UUID        NOT NULL REFERENCES billing_debits (id),
    kind            VARCHAR(16) NOT NULL CHECK (kind IN ('REFUSED', 'REFUNDED', 'POSTPONED', 'TRANSFER')),
    presentation    SMALLINT    NOT NULL CHECK (presentation BETWEEN 1 AND 3),
    collection_date DATE,
    claimed_at      TIMESTAMPTZ,
    sent_at         TIMESTAMPTZ,
    canceled_at     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_billing_invoice_notices_debit UNIQUE (debit_id),
    CONSTRAINT chk_billing_invoice_notices_transfer_date CHECK (kind <> 'TRANSFER' OR collection_date IS NULL),
    CONSTRAINT chk_billing_invoice_notices_dated CHECK (kind = 'TRANSFER' OR sent_at IS NULL OR collection_date IS NOT NULL),
    CONSTRAINT chk_billing_invoice_notices_outcome CHECK (sent_at IS NULL OR canceled_at IS NULL)
);

CREATE INDEX idx_billing_invoice_notices_pending ON billing_invoice_notices (created_at)
    WHERE sent_at IS NULL AND canceled_at IS NULL;
CREATE INDEX idx_billing_invoice_notices_invoice ON billing_invoice_notices (invoice_id);
