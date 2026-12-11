-- Billing sprint, F3 bis: the lines of CommonLink's monthly invoice (Julian's answer J19 of 08/12, decision 7 amended).
-- An invoice of month M has one line per source month of its donations: the month line (donations whose Paris month of
-- confirmed_at is M) and one late line per earlier month S < M (donations of S collected after S's invoice was
-- calculated). 8 % excl. VAT and VAT 20 % are rounded to the cent on each line; the invoice's columns are the sums of
-- its lines (Qonto's "somme des arrondis" method, help article read on 09/12). With the billing floor (M - 1), an invoice
-- has at most two lines today; no constraint bounds source_month, so an older line stays possible.
-- Numbered V116: V115 (F2, association_siren_index) is the highest number in the tree, on every branch and in the local
-- database (applied 09/12); staging and prod at V106 (all read on 09/12).
--
-- V114's header ("rounded once on the line") is outdated from here on; V114 is applied locally and stays frozen.
--
-- billing_invoice_lines: amounts stored once, read back by F4 (issue at Qonto) and F8 (display), never recalculated.
--   * period_month = the invoice's billed month, copied so that the database can check the line against it: the
--     composite key (invoice_id, period_month) forbids any disagreement with the invoice.
--   * source_month = first day of the Paris month of the line's donations; never after period_month.
--   * referenced_invoice_id = the invoice of source_month of the same association, for a late line, when it exists;
--     null for the month line and for a late line whose month had no invoice. The composite key
--     (referenced_invoice_id, source_month) guarantees the cited invoice is the one of the source month (MATCH SIMPLE:
--     a null reference is not checked). "Same association" is guaranteed by the code
--     (MonthlyInvoiceWriter reads it by association), not here.
--   * No "kind" column: month line = source_month equal to period_month. No line text: F4 builds it at issue.
--   * uq_billing_invoice_lines_invoice_source: one line per invoice and source month; also serves "the lines of an
--     invoice, by month". No index on referenced_invoice_id (no query starts from it, no invoice is ever deleted).
--   * No updated_at: a line never changes. No ON DELETE (like V114).
--
-- billing_invoices: unique (id, period_month), target of both composite keys. id is already the primary key, so no
-- existing row can break it: no duplicate check needed.
--
-- Not here: no trigger checking "invoice = sum of its lines" (guaranteed by the code, BillingCalculator.computeInvoice,
-- and a PostgreSQL test); no line for the invoices calculated before this migration (schema only, no backfill): F4 will
-- refuse to issue an invoice whose lines do not sum to its columns.

ALTER TABLE billing_invoices ADD CONSTRAINT uq_billing_invoices_id_period UNIQUE (id, period_month);

CREATE TABLE billing_invoice_lines (
    id                    UUID          NOT NULL PRIMARY KEY,
    invoice_id            UUID          NOT NULL,
    period_month          DATE          NOT NULL,
    source_month          DATE          NOT NULL CHECK (EXTRACT(DAY FROM source_month) = 1),
    base_amount           NUMERIC(12,2) NOT NULL CHECK (base_amount > 0),
    fee_rate              NUMERIC(5,4)  NOT NULL CHECK (fee_rate > 0 AND fee_rate < 1),
    net_amount            NUMERIC(12,2) NOT NULL CHECK (net_amount > 0),
    vat_rate              NUMERIC(5,4)  NOT NULL CHECK (vat_rate >= 0 AND vat_rate < 1),
    vat_amount            NUMERIC(12,2) NOT NULL CHECK (vat_amount >= 0),
    total_amount          NUMERIC(12,2) NOT NULL,
    referenced_invoice_id UUID,
    created_at            TIMESTAMPTZ   NOT NULL,
    CONSTRAINT chk_billing_invoice_lines_total CHECK (total_amount = net_amount + vat_amount),
    CONSTRAINT chk_billing_invoice_lines_source CHECK (source_month <= period_month),
    CONSTRAINT chk_billing_invoice_lines_reference CHECK (referenced_invoice_id IS NULL OR source_month < period_month),
    CONSTRAINT uq_billing_invoice_lines_invoice_source UNIQUE (invoice_id, source_month),
    CONSTRAINT fk_billing_invoice_lines_invoice FOREIGN KEY (invoice_id, period_month)
        REFERENCES billing_invoices (id, period_month),
    CONSTRAINT fk_billing_invoice_lines_referenced FOREIGN KEY (referenced_invoice_id, source_month)
        REFERENCES billing_invoices (id, period_month)
);
