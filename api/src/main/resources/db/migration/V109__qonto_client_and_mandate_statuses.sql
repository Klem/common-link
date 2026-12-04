-- SEPA direct debit mandate sprint, run 1, S3: the association as a Qonto client, and the mandate statuses Qonto can
-- return beyond those of V108.
--
-- association_profiles.qonto_client_id: Qonto creates a mandate only for one of its clients (client_id). Qonto enforces
-- no uniqueness of clients, so CommonLink keeps the id and never creates a second client for the same association.
-- Unique when set: one Qonto client belongs to one association. No duplicate check before the index: the column is
-- created by this migration, every row is NULL.
--
-- direct_debit_mandates.status: Qonto's API documents pending_signature, approved and canceled; its schema also names
-- declined and expired as final states, and its help centre shows "Expiré" and "Refusé". EXPIRED and DECLINED mirror
-- them; UNRECOGNISED holds a mandate whose re-read status is none of these (a new mandate is then created, decision 27,
-- and a technical alert is raised). None of the three is in flight: they free the association's slot.
-- The inline CHECK of V108 is dropped by its PostgreSQL name WITHOUT "IF EXISTS": a wrong name must fail the
-- deployment, not leave two CHECKs alive (name confirmed on a database migrated to V108).
--
-- Schema only.

ALTER TABLE association_profiles
    ADD COLUMN qonto_client_id VARCHAR(64);

CREATE UNIQUE INDEX uq_association_profiles_qonto_client_id
    ON association_profiles (qonto_client_id)
    WHERE qonto_client_id IS NOT NULL;

ALTER TABLE direct_debit_mandates
    DROP CONSTRAINT direct_debit_mandates_status_check;

ALTER TABLE direct_debit_mandates
    ADD CONSTRAINT direct_debit_mandates_status_check
        CHECK (status IN ('REQUESTED', 'CREATION_FAILED', 'PENDING_SIGNATURE', 'APPROVED', 'CANCELED', 'EXPIRED',
                          'DECLINED', 'UNRECOGNISED'));
