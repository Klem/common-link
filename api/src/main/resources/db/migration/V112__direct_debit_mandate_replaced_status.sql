-- SEPA direct debit mandate sprint, run 1, S6.1: account change (decisions 14 and 26).
--
-- direct_debit_mandates.status: REPLACED holds a signed mandate whose replacement was just signed. The previous mandate
-- leaves APPROVED in the same transaction that makes the new one APPROVED (uq_direct_debit_mandates_approved allows a
-- single APPROVED mandate per association), and is canceled at Qonto afterwards; its re-read then moves it to CANCELED
-- (or EXPIRED, DECLINED, UNRECOGNISED). Not in flight, not signed: it frees both partial unique indexes.
-- The CHECK of V109 is dropped by its PostgreSQL name WITHOUT "IF EXISTS": a wrong name must fail the deployment, not
-- leave two CHECKs alive (same name as in V109).
--
-- idx_direct_debit_mandates_replaced: the mandate reconciler's sweep of the REPLACED mandates still to cancel at Qonto
-- (findReplaced). Partial: those rows are few and short-lived.
--
-- Schema only.

ALTER TABLE direct_debit_mandates
    DROP CONSTRAINT direct_debit_mandates_status_check;

ALTER TABLE direct_debit_mandates
    ADD CONSTRAINT direct_debit_mandates_status_check
        CHECK (status IN ('REQUESTED', 'CREATION_FAILED', 'PENDING_SIGNATURE', 'APPROVED', 'REPLACED', 'CANCELED',
                          'EXPIRED', 'DECLINED', 'UNRECOGNISED'));

CREATE INDEX idx_direct_debit_mandates_replaced
    ON direct_debit_mandates (status)
    WHERE status = 'REPLACED';
