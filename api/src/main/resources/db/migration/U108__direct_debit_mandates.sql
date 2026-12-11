-- Rollback of V108__direct_debit_mandates.sql.

DROP INDEX IF EXISTS idx_qonto_mandate_responses_mandate_received;
DROP TABLE IF EXISTS qonto_mandate_responses;

DROP INDEX IF EXISTS idx_direct_debit_mandates_association_created;
DROP INDEX IF EXISTS uq_direct_debit_mandates_reference;
DROP INDEX IF EXISTS uq_direct_debit_mandates_qonto_mandate_id;
DROP INDEX IF EXISTS uq_direct_debit_mandates_in_flight;
DROP INDEX IF EXISTS uq_direct_debit_mandates_approved;
DROP TABLE IF EXISTS direct_debit_mandates;

ALTER TABLE association_profiles
    DROP COLUMN IF EXISTS debit_mandate_signer_role,
    DROP COLUMN IF EXISTS debit_mandate_signer_name;
