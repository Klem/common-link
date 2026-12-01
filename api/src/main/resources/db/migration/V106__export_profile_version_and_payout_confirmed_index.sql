-- Post-sprint EXP, decisions D2 and D6. Schema only: one column with a default and one index, no row rewritten by
-- hand (the DEFAULT fills existing rows).

-- D2. Optimistic locking of custom export formats (AccountingExportProfile.version, JPA @Version). Every update bumps
-- it; a PUT carrying a version other than the stored one is refused with 409 EXPORT_PROFILE_CONFLICT, so two editors
-- of the same format no longer silently overwrite each other. Existing rows start at 0.
ALTER TABLE accounting_export_profiles ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

-- D6. Accounting page (« Comptabilité ») reads of payouts: PayoutRepository.findAccountingRows, accountingStats and
-- accountingFirstOperationPerCampaign all reach the association through campaigns (payouts carry no association_id;
-- campaigns are found by idx_campaigns_association_created), then filter each campaign's payouts on
-- status = 'CONFIRMED' AND confirmed_at IS NOT NULL, bound confirmed_at to the period (Europe/Paris, half-open) and
-- take MIN(confirmed_at). The existing (campaign_id, status) and (campaign_id, created_at) indexes leave the
-- confirmed_at bound to a heap filter; this partial index answers it from the index and holds confirmed payouts only.
--
-- No donations index here: the matching indexes already exist and are left as they are.
--   - Accounting reads of donations (same shape, via campaigns): idx_donations_campaign_confirmed
--     (campaign_id, confirmed_at) WHERE confirmed_at IS NOT NULL (V27).
--   - Donor history « Mes dons » (donor_id, Paris-year bounds on confirmed_at, newest first):
--     idx_donations_donor_confirmed (donor_id, confirmed_at DESC) WHERE confirmed_at IS NOT NULL (V78).
CREATE INDEX idx_payouts_campaign_confirmed
    ON payouts (campaign_id, confirmed_at)
    WHERE status = 'CONFIRMED' AND confirmed_at IS NOT NULL;
