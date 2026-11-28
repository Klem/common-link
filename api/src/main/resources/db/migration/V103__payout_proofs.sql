-- Accounting-export sprint, EXP-2. Schema only: a new table, no existing row touched.
--
-- Proof (« justificatif ») of an executed payout, entered by the association: a document date, a reference (e.g. an
-- invoice number) and a file (PDF, JPEG or PNG, 10 MB max). Every part is optional; the row exists only while at least
-- one of them is set (the application deletes it otherwise). Stored as-is, never verified by CommonLink, never written
-- on-chain. Only a CONFIRMED payout can carry one, and CONFIRMED is terminal (see PayoutProof).
--
-- The four file columns are set together or not at all: a proof may hold a date and/or a reference without a file.
-- ON DELETE CASCADE: the proof has no meaning without its payout (remove_association.sql and the staging seed delete
-- payouts; a payout is otherwise never deleted once CONFIRMED).
CREATE TABLE payout_proofs (
    id            UUID          PRIMARY KEY,
    payout_id     UUID          NOT NULL UNIQUE REFERENCES payouts (id) ON DELETE CASCADE,
    proof_date    DATE,
    reference     VARCHAR(100),
    file_name     VARCHAR(255),
    content_type  VARCHAR(100),
    content       BYTEA,
    size_bytes    BIGINT,
    created_at    TIMESTAMPTZ   NOT NULL,
    updated_at    TIMESTAMPTZ   NOT NULL,
    updated_by    UUID          NOT NULL REFERENCES users (id),
    CONSTRAINT payout_proofs_file_all_or_nothing_check CHECK (
        (file_name IS NULL AND content_type IS NULL AND content IS NULL AND size_bytes IS NULL)
        OR (file_name IS NOT NULL AND content_type IS NOT NULL AND content IS NOT NULL AND size_bytes IS NOT NULL)
    )
);
