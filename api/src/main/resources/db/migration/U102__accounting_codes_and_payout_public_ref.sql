DROP TABLE IF EXISTS accounting_categories;
DROP INDEX IF EXISTS uq_payouts_public_ref;
ALTER TABLE payouts DROP COLUMN IF EXISTS public_ref;
ALTER TABLE donations ALTER COLUMN type_code SET DEFAULT '74';
