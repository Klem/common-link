-- Billing sprint part 2, point 4 (F9): suspension for non-payment (plan of .tasks/todo.md, Julian's rule of 15/12,
-- proposals B4a to B4d accepted). Numbered V124: V123 is the highest number in the tree and on every branch. Klem applies
-- it locally himself.
--
-- billing_suspensions: one row per suspension of an association's collection for non-payment, decided by a curator
--   (never automatic) while an invoice is « à régler par virement ». Kept after its lifting (history; every suspension
--   and lifting is also written to compliance_audit_log with its reason).
--   * suspended_at, suspended_by, reason: when, by which curator (users.id) and why (at most 500 characters, the API's
--     limit, mirrored by the curator screen).
--   * lifted_at, lift_cause, lifted_by, lift_reason: the lifting. lift_cause identical to the Kotlin enum
--     BillingSuspensionLiftCause: MANUAL (a curator, with a reason, e.g. after a payment plan) or AUTOMATIC (the debit
--     pass, once no invoice is « à régler par virement » any more: no curator, no reason).
--   * uq_billing_suspensions_active: at most one suspension in force per association; it also serves the pass's read of
--     the suspensions in force and the per-association read of the standing (widget, payment, publication).
--
-- billing_invoices.to_pay_by_transfer_since: when the invoice last entered TRANSFER_DUE or SETTLEMENT_FAILED (B4a: the
--   curator card shows since when an invoice is « à régler par virement »; the 15-day delay is not checked by the
--   application). Read only while the invoice is « à régler par virement »; an invoice sent as a transfer invoice reads
--   its sent_at instead. NULL on the rows that entered those statuses before V124.
--
-- Schema only: no UPDATE, no backfill.

CREATE TABLE billing_suspensions (
    id             UUID         NOT NULL PRIMARY KEY,
    association_id UUID         NOT NULL REFERENCES association_profiles (id),
    suspended_at   TIMESTAMPTZ  NOT NULL,
    suspended_by   UUID         NOT NULL REFERENCES users (id),
    reason         VARCHAR(500) NOT NULL,
    lifted_at      TIMESTAMPTZ,
    lift_cause     VARCHAR(16),
    lifted_by      UUID         REFERENCES users (id),
    lift_reason    VARCHAR(500),
    CONSTRAINT chk_billing_suspensions_lift_cause CHECK (lift_cause IN ('MANUAL', 'AUTOMATIC')),
    CONSTRAINT chk_billing_suspensions_lifted CHECK ((lifted_at IS NULL) = (lift_cause IS NULL)),
    CONSTRAINT chk_billing_suspensions_manual CHECK (
        lift_cause IS DISTINCT FROM 'MANUAL' OR (lifted_by IS NOT NULL AND lift_reason IS NOT NULL)),
    CONSTRAINT chk_billing_suspensions_automatic CHECK (
        lift_cause IS DISTINCT FROM 'AUTOMATIC' OR (lifted_by IS NULL AND lift_reason IS NULL)),
    CONSTRAINT chk_billing_suspensions_not_lifted CHECK (
        lifted_at IS NOT NULL OR (lifted_by IS NULL AND lift_reason IS NULL))
);

CREATE UNIQUE INDEX uq_billing_suspensions_active ON billing_suspensions (association_id) WHERE lifted_at IS NULL;

ALTER TABLE billing_invoices
    ADD COLUMN to_pay_by_transfer_since TIMESTAMPTZ;
