-- Accounting-export sprint, EXP-4. Schema only: one new table, no existing row touched.
--
-- accounting_export_profiles: custom export formats (« Créer mon format ») saved by an association.
--   name: trimmed, at most 100 characters (same bound as accounting_exports.format_name, which copies it at export
--         time); unique per association, case-insensitively (uq_accounting_export_profiles_association_name).
--   file_type: XLSX / CSV / TSV (same values as accounting_exports.file_type).
--   csv_separator: ';' or ',' for a CSV profile, NULL for any other file type.
--   columns_json: ordered JSON array of {"field": "<ExportField>", "header": "<column header>"}; at least one column,
--         each field at most once, headers non-blank and unique case-insensitively (enforced by the service).
-- ON DELETE CASCADE from association_profiles: a profile has no meaning without its association (remove_association.sql).
-- Deleting a profile never touches accounting_exports: format_key / format_name there carry no FK (V104).
CREATE TABLE accounting_export_profiles (
    id              UUID          PRIMARY KEY,
    association_id  UUID          NOT NULL REFERENCES association_profiles (id) ON DELETE CASCADE,
    name            VARCHAR(100)  NOT NULL,
    file_type       VARCHAR(10)   NOT NULL,
    csv_separator   VARCHAR(1),
    columns_json    JSONB         NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL,
    updated_at      TIMESTAMPTZ   NOT NULL,
    CONSTRAINT accounting_export_profiles_file_type_check CHECK (file_type IN ('XLSX', 'CSV', 'TSV')),
    CONSTRAINT accounting_export_profiles_separator_check CHECK (
        -- COALESCE: « NULL IN (...) » is NULL, which a CHECK would accept.
        (file_type = 'CSV' AND COALESCE(csv_separator IN (';', ','), FALSE))
        OR (file_type <> 'CSV' AND csv_separator IS NULL)
    ),
    CONSTRAINT accounting_export_profiles_columns_check CHECK (
        jsonb_typeof(columns_json) = 'array' AND jsonb_array_length(columns_json) > 0
    )
);

-- Case-insensitive unique name per association. Also backs the listing (association_id, ordered by lower(name)) and
-- the lookups by (id, association_id) through its leading column: no other index.
CREATE UNIQUE INDEX uq_accounting_export_profiles_association_name
    ON accounting_export_profiles (association_id, lower(name));
