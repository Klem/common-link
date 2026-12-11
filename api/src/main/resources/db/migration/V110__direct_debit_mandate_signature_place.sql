-- SEPA direct debit mandate sprint, run 1: the place of signature (decision 19).
--
-- direct_debit_mandates.signature_place: the place of signature is a mandatory mention of a SEPA mandate. The Qonto
-- signing page does not ask for it (sandbox, 2026-12-04), so CommonLink takes it in its own form, before the page opens,
-- with the rest of the trace (signer name and role, box, time, IP). To be prefilled by the front (S6.2) with the head
-- office's city, editable; 100 characters at most once trimmed (checked by the service; the front is to mirror it,
-- rule 8).
-- Nullable: rows requested before this migration have none; the application fills it on every new request.
--
-- Schema only.

ALTER TABLE direct_debit_mandates
    ADD COLUMN signature_place VARCHAR(100);
