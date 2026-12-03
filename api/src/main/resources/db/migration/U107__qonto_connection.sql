-- Rollback of V107__qonto_connection.sql.
DROP INDEX IF EXISTS idx_qonto_oauth_states_expires_at;
DROP TABLE IF EXISTS qonto_oauth_states;
DROP INDEX IF EXISTS uq_qonto_connections_single;
DROP TABLE IF EXISTS qonto_connections;
