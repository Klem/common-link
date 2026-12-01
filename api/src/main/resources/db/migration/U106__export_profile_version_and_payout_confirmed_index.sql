-- Rollback of V106__export_profile_version_and_payout_confirmed_index.sql.
DROP INDEX IF EXISTS idx_payouts_campaign_confirmed;
ALTER TABLE accounting_export_profiles DROP COLUMN IF EXISTS version;
