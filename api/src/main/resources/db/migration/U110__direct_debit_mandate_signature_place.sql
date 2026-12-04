-- Rollback of V110__direct_debit_mandate_signature_place.sql.

ALTER TABLE direct_debit_mandates
    DROP COLUMN IF EXISTS signature_place;
