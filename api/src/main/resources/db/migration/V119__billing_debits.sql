-- Billing sprint, F5: each monthly invoice announced as a direct debit is debited at Qonto on its announced date, a
-- reminder leaves 5 days before, the outcome is re-read at Qonto; a failed debit is handled by hand (plan F5.5 of
-- .tasks/todo.md, choices C72 to C91).
-- Numbered V119: V118 is the highest number in the tree and on every branch (read on 10/12); staging and prod at V106.
-- Klem applies V117, V118 then V119 locally himself.
--
-- billing_invoices:
--   * status gains DEBITING (a debit row exists for the invoice), PAID (funds received, or paid at Qonto by another
--     way) and SETTLEMENT_FAILED (not debited, or the debit failed or was reversed: a human handles it). Identical to
--     the Kotlin enum BillingInvoiceStatus. The V117 CHECK is dropped by name WITHOUT IF EXISTS (a wrong name must fail
--     the deployment, not leave two status CHECKs alive).
--   * settlement_problem: why an invoice is SETTLEMENT_FAILED; identical to BillingInvoiceSettlementProblem.
--   * qonto_marked_paid_at: when the invoice was marked paid at Qonto after the debit was settled (retried until set).
--   * chk_billing_invoices_issued and chk_billing_invoices_sent (V118) are replaced so that their conditions also hold
--     for the three new statuses, which all come from SENT. No database holds V117 yet: no row to check.
--   * Partial indexes for the two reads of the debit pass that stay small whatever the history.
--
-- billing_debits: one row per presentation of an invoice (F6 will add re-presentations), written REQUESTED before the
--   creation call at Qonto (Qonto ignores idempotency keys: this row and a search are the only protection against two
--   debits). UNIQUE (invoice_id, collection_date): one debit per invoice and date. qonto_status, status_reason_group and
--   status_reason_code are Qonto's values kept as plain text WITHOUT CHECK on purpose (C84): Qonto owns those lists, and
--   an unknown value must never make the recording of a rejection fail. Never deleted.
--
-- billing_debit_reminders: one reminder e-mail per association and debit date (C86), guaranteed by the primary key;
--   claimed_at is the lease of the instance sending it, sent_at when it left.
--
-- Schema only: no UPDATE, no backfill.

ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_status;
ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_issued;
ALTER TABLE billing_invoices DROP CONSTRAINT chk_billing_invoices_sent;

ALTER TABLE billing_invoices
    ADD COLUMN settlement_problem   VARCHAR(32),
    ADD COLUMN qonto_marked_paid_at TIMESTAMPTZ;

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
            AND announced_settlement_date IS NOT NULL)),
    ADD CONSTRAINT chk_billing_invoices_debiting CHECK (status <> 'DEBITING' OR announced_settlement = 'DIRECT_DEBIT'),
    ADD CONSTRAINT chk_billing_invoices_paid CHECK (status <> 'PAID' OR paid_at IS NOT NULL),
    ADD CONSTRAINT chk_billing_invoices_settlement_failed CHECK (
        status <> 'SETTLEMENT_FAILED' OR settlement_problem IS NOT NULL);

CREATE INDEX idx_billing_invoices_to_debit ON billing_invoices (announced_settlement_date)
    WHERE status IN ('SENT', 'DEBITING') AND announced_settlement = 'DIRECT_DEBIT';
CREATE INDEX idx_billing_invoices_to_mark_paid ON billing_invoices (id)
    WHERE status = 'PAID' AND qonto_marked_paid_at IS NULL;

CREATE TABLE billing_debits (
    id                    UUID          NOT NULL PRIMARY KEY,
    invoice_id            UUID          NOT NULL REFERENCES billing_invoices (id),
    mandate_id            UUID          NOT NULL REFERENCES direct_debit_mandates (id),
    collection_date       DATE          NOT NULL,
    amount                NUMERIC(12,2) NOT NULL CHECK (amount > 0),
    reference             VARCHAR(40)   NOT NULL,
    status                VARCHAR(16)   NOT NULL CHECK (status IN (
        'REQUESTED', 'SCHEDULED', 'COLLECTED', 'SETTLED', 'FAILED', 'REVERSED', 'REFUSED', 'CANCELED')),
    qonto_subscription_id VARCHAR(64),
    qonto_collection_id   VARCHAR(64),
    qonto_status          VARCHAR(64),
    status_reason_group   VARCHAR(64),
    status_reason_code    VARCHAR(64),
    requested_at          TIMESTAMPTZ   NOT NULL,
    claimed_at            TIMESTAMPTZ,
    followed_at           TIMESTAMPTZ,
    settled_at            TIMESTAMPTZ,
    failed_at             TIMESTAMPTZ,
    created_at            TIMESTAMPTZ   NOT NULL,
    updated_at            TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_billing_debits_invoice_date UNIQUE (invoice_id, collection_date),
    CONSTRAINT uq_billing_debits_qonto_subscription UNIQUE (qonto_subscription_id),
    CONSTRAINT uq_billing_debits_qonto_collection UNIQUE (qonto_collection_id),
    CONSTRAINT chk_billing_debits_subscription CHECK (
        status IN ('REQUESTED', 'REFUSED') OR qonto_subscription_id IS NOT NULL),
    CONSTRAINT chk_billing_debits_settled CHECK (status <> 'SETTLED' OR settled_at IS NOT NULL),
    CONSTRAINT chk_billing_debits_failed CHECK (status NOT IN ('FAILED', 'REVERSED') OR failed_at IS NOT NULL)
);

CREATE INDEX idx_billing_debits_status_date ON billing_debits (status, collection_date);
CREATE INDEX idx_billing_debits_mandate ON billing_debits (mandate_id);

CREATE TABLE billing_debit_reminders (
    association_id  UUID        NOT NULL REFERENCES association_profiles (id),
    collection_date DATE        NOT NULL,
    claimed_at      TIMESTAMPTZ,
    sent_at         TIMESTAMPTZ,
    invoice_count   INT,
    created_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (association_id, collection_date),
    CONSTRAINT chk_billing_debit_reminders_sent CHECK (sent_at IS NULL OR invoice_count > 0)
);
