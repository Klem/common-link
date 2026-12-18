-- Billing sprint part 2, F6 bis: how a SEPA direct debit mandate ends (revoked by the association, canceled outside the
-- platform, revoked by the bank through a rejection reason, automatic end, replaced), what a revocation does to the
-- invoices still due, and the invoices due taken up again on a new mandate (plan F6 bis of .tasks/todo.md, C1 to C12).
-- Numbered V121: V120 (F6) is the highest number in the tree and on every branch; staging and prod are at V119 and
-- receive V120 and V121 together. V120 is left untouched (it may already be applied locally). Klem applies it locally
-- himself.
--
-- direct_debit_mandates:
--   * end_reason: why a signed mandate ended, written when it leaves APPROVED (CANCELED, or REPLACED). Identical to the
--     Kotlin enum DirectDebitMandateEndReason. NULL on the rows ended before F6 bis: read as a revocation by the
--     "Mandat de prélèvement" tab (unchanged behaviour), never by the billing effects of a revocation.
--   * end_reason_requested: the reason written BEFORE CommonLink asks Qonto to cancel the mandate, so that a webhook or
--     the daily re-read moving it to CANCELED first still records why; cleared when Qonto refuses. Same CHECK.
--   * revocation_applied_at: when the billing pass applied a revocation (invoices due to be paid by transfer, e-mail 7):
--     once per mandate.
--   * due_announced_at: when the billing pass took up the invoices still due on this new signed mandate (even none).
--
-- billing_invoices.announced_mandate_id: the mandate announced by the e-mail sent at its signature; the debit is then
--   created on this mandate only. No index: read through the invoice row itself.
--
-- direct_debit_mandate_notices: one e-mail per mandate and kind (UNIQUE (mandate_id, kind)): REVOKED (e-mail 7) and
--   SIGNED_WITH_DUE (invoices due taken up on a new mandate). Same outbox pattern as billing_invoice_notices (V120):
--   lease (claimed_at), sent_at or canceled_at, collection_date fixed before the sending and reused if the e-mail is
--   sent again (SIGNED_WITH_DUE only). invoice_id: the rejected invoice that revealed a bank revocation (variant of
--   e-mail 7), null otherwise. Never deleted.
--
-- Schema only: no UPDATE, no backfill.

ALTER TABLE direct_debit_mandates
    ADD COLUMN end_reason            VARCHAR(30),
    ADD COLUMN end_reason_requested  VARCHAR(30),
    ADD COLUMN revocation_applied_at TIMESTAMPTZ,
    ADD COLUMN due_announced_at      TIMESTAMPTZ;

ALTER TABLE direct_debit_mandates
    ADD CONSTRAINT chk_direct_debit_mandates_end_reason CHECK (end_reason IN (
        'REVOKED_BY_ASSOCIATION', 'CANCELED_OUTSIDE', 'REVOKED_BY_BANK', 'AUTOMATIC_END', 'REPLACED')),
    ADD CONSTRAINT chk_direct_debit_mandates_end_reason_requested CHECK (end_reason_requested IN (
        'REVOKED_BY_ASSOCIATION', 'CANCELED_OUTSIDE', 'REVOKED_BY_BANK', 'AUTOMATIC_END', 'REPLACED'));

ALTER TABLE billing_invoices
    ADD COLUMN announced_mandate_id UUID REFERENCES direct_debit_mandates (id);

CREATE TABLE direct_debit_mandate_notices (
    id              UUID        NOT NULL PRIMARY KEY,
    mandate_id      UUID        NOT NULL REFERENCES direct_debit_mandates (id),
    kind            VARCHAR(16) NOT NULL CHECK (kind IN ('REVOKED', 'SIGNED_WITH_DUE')),
    invoice_id      UUID        REFERENCES billing_invoices (id),
    collection_date DATE,
    claimed_at      TIMESTAMPTZ,
    sent_at         TIMESTAMPTZ,
    canceled_at     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_direct_debit_mandate_notices_kind UNIQUE (mandate_id, kind),
    CONSTRAINT chk_direct_debit_mandate_notices_revoked_date CHECK (kind <> 'REVOKED' OR collection_date IS NULL),
    CONSTRAINT chk_direct_debit_mandate_notices_signed_invoice CHECK (kind <> 'SIGNED_WITH_DUE' OR invoice_id IS NULL),
    CONSTRAINT chk_direct_debit_mandate_notices_dated CHECK (
        kind <> 'SIGNED_WITH_DUE' OR sent_at IS NULL OR collection_date IS NOT NULL),
    CONSTRAINT chk_direct_debit_mandate_notices_outcome CHECK (sent_at IS NULL OR canceled_at IS NULL)
);

CREATE INDEX idx_direct_debit_mandate_notices_pending ON direct_debit_mandate_notices (created_at)
    WHERE sent_at IS NULL AND canceled_at IS NULL;
