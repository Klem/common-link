-- Accounting-export sprint, EXP-3. Schema only: two new tables, no existing row touched. Nothing writes them yet
-- (the export engine, EXP-5, does).
--
-- accounting_exports: one row per accounting export an association downloaded, with the generated file stored as-is
-- (re-downloaded byte for byte). Format, campaign and period are copied at export time so the history stays readable
-- after a custom format or a campaign is deleted: format_key carries no FK (export profiles may be deleted without
-- touching the history), campaign_id is SET NULL on delete while campaign_name keeps the name.
--   format_key: 'basicompta' or the id of the association's export profile (EXP-4), as text.
--   file_type: file type of the format (XLSX/CSV/TSV); the stored file itself may be a .zip (see file_name/content_type).
--   operation_type / period: export choices; period_from/period_to are the inclusive Europe/Paris bounds, if any.
--   baseline: whether this export is a reference export (« Depuis votre dernier export », §0.4 of the sprint).
-- ON DELETE CASCADE from association_profiles: an export has no meaning without its association (remove_association.sql).
CREATE TABLE accounting_exports (
    id               UUID          PRIMARY KEY,
    association_id   UUID          NOT NULL REFERENCES association_profiles (id) ON DELETE CASCADE,
    created_at       TIMESTAMPTZ   NOT NULL,
    created_by       UUID          NOT NULL REFERENCES users (id),
    format_key       VARCHAR(64)   NOT NULL,
    format_name      VARCHAR(100)  NOT NULL,
    file_type        VARCHAR(10)   NOT NULL,
    operation_type   VARCHAR(10)   NOT NULL,
    campaign_id      UUID          REFERENCES campaigns (id) ON DELETE SET NULL,
    campaign_name    VARCHAR(255),
    period           VARCHAR(20)   NOT NULL,
    period_from      DATE,
    period_to        DATE,
    with_proofs      BOOLEAN       NOT NULL,
    baseline         BOOLEAN       NOT NULL,
    operation_count  INTEGER       NOT NULL,
    file_name        VARCHAR(255)  NOT NULL,
    content_type     VARCHAR(100)  NOT NULL,
    content          BYTEA         NOT NULL,
    size_bytes       BIGINT        NOT NULL,
    CONSTRAINT accounting_exports_file_type_check CHECK (file_type IN ('XLSX', 'CSV', 'TSV')),
    CONSTRAINT accounting_exports_operation_type_check CHECK (operation_type IN ('BOTH', 'IN', 'OUT')),
    CONSTRAINT accounting_exports_period_check CHECK (period IN ('SINCE', 'LAST_MONTH', 'YEAR', 'ALL', 'CUSTOM')),
    CONSTRAINT accounting_exports_period_bounds_check CHECK (
        period_from IS NULL OR period_to IS NULL OR period_from <= period_to
    ),
    CONSTRAINT accounting_exports_operation_count_check CHECK (operation_count >= 0),
    CONSTRAINT accounting_exports_size_bytes_check CHECK (size_bytes >= 0)
);

-- History (newest first) and latest reference export of an association.
CREATE INDEX idx_accounting_exports_association_created ON accounting_exports (association_id, created_at);

-- accounting_export_items: the operations an export contained. An operation is « new » while it appears in no item
-- of a baseline export of its association. operation_id is polymorphic (donations.id or payouts.id per
-- operation_kind): no FK.
CREATE TABLE accounting_export_items (
    export_id       UUID         NOT NULL REFERENCES accounting_exports (id) ON DELETE CASCADE,
    operation_kind  VARCHAR(10)  NOT NULL,
    operation_id    UUID         NOT NULL,
    CONSTRAINT accounting_export_items_pkey PRIMARY KEY (export_id, operation_kind, operation_id),
    CONSTRAINT accounting_export_items_operation_kind_check CHECK (operation_kind IN ('DONATION', 'PAYOUT'))
);

-- « Was this operation ever exported? » lookup.
CREATE INDEX idx_accounting_export_items_operation ON accounting_export_items (operation_kind, operation_id);
