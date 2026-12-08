-- Billing sprint, F3: CommonLink's monthly invoices, calculated by us on the 1st (decision 5), one per association and
-- per month, before any of them is issued at Qonto (F4) or debited (F5). Numbered V114: F3 runs before F2 (decided
-- 08/12; F2 will take V115). V113 was the highest number in the tree and on every branch; staging and prod at V106;
-- the local database could not be read on 08/12 (down): Klem checks it before applying V114 himself.
--
-- billing_invoices: one row per association and per billed month (period_month = first day of that month, Europe/Paris).
--   * base_amount = sum of the donations collected ("dons encaissés", donations.confirmed_at set) linked to the invoice;
--     8 % excl. VAT rounded once on the line (decision 7), VAT always 20 %; both rates frozen on the row, so a later
--     rate change never rewrites a past invoice. total_amount = net_amount + vat_amount, enforced here.
--   * status: CALCULATED only in F3 (Julian's answers of 08/12); F4, F5 and F6 add their own values by replacing the
--     CHECK. Identical to the Kotlin enum BillingInvoiceStatus.
--   * qonto_invoice_id, qonto_invoice_number, issue_date, due_date, paid_at: empty until F4 / F5 / F6 (Q4).
--   * Invariant: one invoice per association and per month, guaranteed by uq_billing_invoices_association_period, which
--     also serves "an association's invoices, newest first" (F8). No delete path, no ON DELETE: an invoice is kept.
--
-- billing_invoice_donations: which invoice took which donation (Q1). Not a copy: no date, amount nor campaign copied.
--   The primary key on donation_id guarantees that a donation is billed once at most, whatever the invoice.
--
-- billing_runs: one row per billed month, written when the pass of the 1st starts and completed when every association
--   was invoiced; the month is closed from then on, a donation found later goes to the association's next invoice.
--
-- Not here: debit columns or table (F5, one row per presentation), Qonto technical state (F4). Schema only, on new
-- empty tables: no duplicate check needed before the UNIQUE constraints.

CREATE TABLE billing_invoices (
    id                   UUID          NOT NULL PRIMARY KEY,
    association_id       UUID          NOT NULL REFERENCES association_profiles (id),
    period_month         DATE          NOT NULL CHECK (EXTRACT(DAY FROM period_month) = 1),
    base_amount          NUMERIC(12,2) NOT NULL CHECK (base_amount > 0),
    fee_rate             NUMERIC(5,4)  NOT NULL CHECK (fee_rate > 0 AND fee_rate < 1),
    net_amount           NUMERIC(12,2) NOT NULL CHECK (net_amount > 0),
    vat_rate             NUMERIC(5,4)  NOT NULL CHECK (vat_rate >= 0 AND vat_rate < 1),
    vat_amount           NUMERIC(12,2) NOT NULL CHECK (vat_amount >= 0),
    total_amount         NUMERIC(12,2) NOT NULL,
    status               VARCHAR(32)   NOT NULL CHECK (status IN ('CALCULATED')),
    qonto_invoice_id     VARCHAR(64),
    qonto_invoice_number VARCHAR(40),
    issue_date           DATE,
    due_date             DATE,
    paid_at              TIMESTAMPTZ,
    created_at           TIMESTAMPTZ   NOT NULL,
    updated_at           TIMESTAMPTZ   NOT NULL,
    CONSTRAINT chk_billing_invoices_total CHECK (total_amount = net_amount + vat_amount),
    CONSTRAINT uq_billing_invoices_association_period UNIQUE (association_id, period_month),
    CONSTRAINT uq_billing_invoices_qonto_invoice_id UNIQUE (qonto_invoice_id)
);

CREATE TABLE billing_invoice_donations (
    donation_id UUID NOT NULL PRIMARY KEY REFERENCES donations (id),
    invoice_id  UUID NOT NULL REFERENCES billing_invoices (id)
);

-- Detail of one invoice (F8).
CREATE INDEX idx_billing_invoice_donations_invoice ON billing_invoice_donations (invoice_id);

CREATE TABLE billing_runs (
    period_month DATE        NOT NULL PRIMARY KEY CHECK (EXTRACT(DAY FROM period_month) = 1),
    started_at   TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ
);
