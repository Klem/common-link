-- Rollback of V113__qonto_connection_organization.sql.

ALTER TABLE qonto_connections
    DROP COLUMN IF EXISTS organization_legal_name,
    DROP COLUMN IF EXISTS organization_id;
