-- Billing sprint part 2, Julian's answers of 17/12/2026 (plan of .tasks/todo.md, steps A, B, D and I): the formal notice
-- of a suspension for non-payment, the e-mails of the suspension and of its lifting, and the history of the invoice
-- contestations. Numbered V125: V124 is the highest number in the tree, on every branch and in every database read on
-- 17/12 (staging V124, prod V119, local V121). Klem applies it locally himself.
--
-- billing_suspensions.formal_notice_sent_on: the day the formal notice was sent by hand to the association (article
--   31), entered by the curator when suspending; the API refuses a day in the future or less than 15 days before the
--   suspension (Paris day). NOT NULL without a default: the table is empty in every database (V124, no suspension was
--   ever decided), so no row needs a value.
--
-- billing_suspension_notices: one e-mail per suspension and kind (UNIQUE (suspension_id, kind), which also serves the
--   reads by suspension): SUSPENDED (« La collecte de vos campagnes est suspendue ») queued with the suspension, LIFTED
--   (« La collecte de vos campagnes reprend ») queued with its lifting, in the same transaction (transactional outbox),
--   then sent by the billing sweep under a lease (claimed_at), closed once as sent_at or canceled_at. kind identical to
--   the Kotlin enum BillingSuspensionNoticeKind. Same pattern as direct_debit_mandate_notices (V121). Never deleted.
--   idx_billing_suspension_notices_pending serves the sweep's read of the notices still to send, oldest first.
--
-- billing_invoice_contests: one row per contestation of an invoice (article 36), never deleted: the day the association
--   sent its message (the article 36 deadlines run from it), who recorded it, then who lifted it with the answer given
--   (all three or none). billing_invoices.contested_at / contested_by stay the contestation in force, read by every
--   billing rule, and are cleared by the lifting. uq_billing_invoice_contests_active allows one contestation in force per
--   invoice and serves its read; idx_billing_invoice_contests_invoice serves the list of the curator card, oldest first.
--
-- Schema only: no UPDATE, no backfill.

ALTER TABLE billing_suspensions
    ADD COLUMN formal_notice_sent_on DATE NOT NULL;

CREATE TABLE billing_suspension_notices (
    id            UUID        NOT NULL PRIMARY KEY,
    suspension_id UUID        NOT NULL REFERENCES billing_suspensions (id),
    kind          VARCHAR(16) NOT NULL,
    claimed_at    TIMESTAMPTZ,
    sent_at       TIMESTAMPTZ,
    canceled_at   TIMESTAMPTZ,
    created_at    TIMESTAMPTZ NOT NULL,
    updated_at    TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_billing_suspension_notices_kind CHECK (kind IN ('SUSPENDED', 'LIFTED')),
    CONSTRAINT uq_billing_suspension_notices_kind UNIQUE (suspension_id, kind),
    CONSTRAINT chk_billing_suspension_notices_outcome CHECK (sent_at IS NULL OR canceled_at IS NULL)
);

CREATE INDEX idx_billing_suspension_notices_pending ON billing_suspension_notices (created_at)
    WHERE sent_at IS NULL AND canceled_at IS NULL;

CREATE TABLE billing_invoice_contests (
    id              UUID         NOT NULL PRIMARY KEY,
    invoice_id      UUID         NOT NULL REFERENCES billing_invoices (id),
    message_sent_on DATE         NOT NULL,
    contested_at    TIMESTAMPTZ  NOT NULL,
    contested_by    UUID         NOT NULL REFERENCES users (id),
    lifted_at       TIMESTAMPTZ,
    lifted_by       UUID         REFERENCES users (id),
    answer          VARCHAR(500),
    CONSTRAINT chk_billing_invoice_contests_lifted CHECK (
        (lifted_at IS NULL AND lifted_by IS NULL AND answer IS NULL)
        OR (lifted_at IS NOT NULL AND lifted_by IS NOT NULL AND answer IS NOT NULL))
);

CREATE UNIQUE INDEX uq_billing_invoice_contests_active ON billing_invoice_contests (invoice_id)
    WHERE lifted_at IS NULL;
CREATE INDEX idx_billing_invoice_contests_invoice ON billing_invoice_contests (invoice_id, contested_at);
