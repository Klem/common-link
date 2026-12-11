-- Billing sprint, F2: partial index backing the duplicate SIREN refusal (existsBySiren / existsBySirenAndIdNot), checked
-- when an association adds or changes its SIREN on the profile screen and when a SIREN sign-up is requested.
-- Replaces an unreleased first V115 (association_vat_subject), dropped with the VAT question on 2026-12-08.
-- Numbered V115: V114 (F3) is the highest number in the tree and on every branch; staging and prod at V106.
--
-- Not unique: duplicates stay a software rule (legal fiche E3). The older association_profiles_siren_idx (V4) covers
-- identifier, a leftover of the V37 rename, so siren had no index. No SIREN format CHECK (application rule), no data
-- touched.

CREATE INDEX association_profiles_siren_not_null_idx ON association_profiles (siren) WHERE siren IS NOT NULL;
