-- SEPA direct debit mandate sprint, run 1, S4: the PDF of a signed mandate and its copy e-mail (decisions 10, 15, 23).
--
-- direct_debit_mandate_documents: one row per signed mandate, written in the transaction that moves the mandate to
-- APPROVED (so a signed mandate never lacks its PDF). The PDF is CommonLink's own document, built from the trace and
-- from what Qonto returns; it is not the text signed on Qonto's page. Produced once, never regenerated, never deleted
-- (kept for the whole contract, then 5 years).
-- - A table of its own, not columns of direct_debit_mandates: a BYTEA column would be loaded with every read of a
--   mandate (lock, list, reconciliation).
-- - uq_direct_debit_mandate_documents_mandate: one document per mandate; it also backs the lookup by mandate.
-- - emailed_at: when the copy e-mail was sent; null until then (a failed send is not retried, decided 04/12).
--
-- Schema only.

CREATE TABLE direct_debit_mandate_documents (
    id           UUID        NOT NULL PRIMARY KEY,
    mandate_id   UUID        NOT NULL REFERENCES direct_debit_mandates (id),
    pdf_bytes    BYTEA       NOT NULL,
    generated_at TIMESTAMPTZ NOT NULL,
    emailed_at   TIMESTAMPTZ,
    CONSTRAINT uq_direct_debit_mandate_documents_mandate UNIQUE (mandate_id)
);
