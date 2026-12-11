-- Audit 2026-12-06, finding M1: "Connecter Qonto" must only accept CommonLink's own Qonto organization.
--
-- Right after the code exchange, the application reads GET /v2/organization with the new access token and refuses any
-- organization whose id differs from app.qonto.expected-organization-id (nothing stored then). On success it records
-- here which organization the single connection gives access to, so that curators can see it in the curator space.
--
-- organization_id: Qonto id of the organization (a UUID). organization_legal_name: its registered name (legal_name).
-- Both nullable: a row connected before this migration has neither until a curator connects Qonto again.
--
-- Schema only: no backfill (the organization is only known by calling Qonto). Number 113: tree at V112, local
-- database at V111, staging and prod at V106 (2026-12-07).

ALTER TABLE qonto_connections
    ADD COLUMN organization_id         VARCHAR(64),
    ADD COLUMN organization_legal_name VARCHAR(255);
