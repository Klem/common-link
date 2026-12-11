-- SEPA direct debit mandate sprint, run 1, S2: what CommonLink keeps of a SEPA direct debit mandate signed on Qonto's
-- page (decisions 6, 7, 13, 26 of the sprint). Not the fiscal mandate (fiscal_mandate, V35).
--
-- association_profiles.debit_mandate_signer_name / _role: the person who last requested the signature, whatever their
-- role (decision 13). Distinct from signer_name / signer_role, the fiscal mandate's signer. They prefill the next
-- request; every mandate keeps its own copy.
--
-- direct_debit_mandates: one row per signature request, written BEFORE Qonto is called (status REQUESTED) so that the
-- trace exists before Qonto's signing page opens, and so that the row claims the association's single in-flight slot
-- (no HTTP call inside a transaction). Holds:
--   * the trace, never updated: user and e-mail at request time, name, role, the "Je suis habilité(e)…" box, time, IP;
--   * what Qonto returns: mandate and client ids, RUM (35 characters at most in SEPA), signature date, IBAN as Qonto
--     returns it (not encrypted in this sprint: end-of-sprint audit);
--   * revoked_at, and last_debit_presented_at, empty in run 1, filled by the billing run for the 36-month lapse.
-- At most one APPROVED mandate and at most one in-flight request (REQUESTED or PENDING_SIGNATURE) per association;
-- both may exist side by side during an account change (decision 26). No delete path, no ON DELETE.
--
-- qonto_mandate_responses: every Qonto response about a mandate (creation, re-read, cancellation) and every webhook,
-- with its raw body in TEXT (JSONB would reorder and reformat it) and its reception time. Never modified nor deleted.
--
-- Not here: the place of signature (open point 2: added only if Qonto's page does not ask for it). Schema only.

ALTER TABLE association_profiles
    ADD COLUMN debit_mandate_signer_name VARCHAR(255),
    ADD COLUMN debit_mandate_signer_role VARCHAR(100);

CREATE TABLE direct_debit_mandates (
    id                       UUID         NOT NULL PRIMARY KEY,
    association_id           UUID         NOT NULL REFERENCES association_profiles (id),
    status                   VARCHAR(32)  NOT NULL
        CHECK (status IN ('REQUESTED', 'CREATION_FAILED', 'PENDING_SIGNATURE', 'APPROVED', 'CANCELED')),
    qonto_mandate_id         VARCHAR(64),
    qonto_client_id          VARCHAR(64),
    unique_mandate_reference VARCHAR(35),
    signed_at                TIMESTAMPTZ,
    iban                     TEXT,
    requested_by             UUID         NOT NULL,
    requested_by_email       VARCHAR(255) NOT NULL,
    signer_name              VARCHAR(255) NOT NULL,
    signer_role              VARCHAR(100) NOT NULL,
    authorised               BOOLEAN      NOT NULL CHECK (authorised),
    requested_at             TIMESTAMPTZ  NOT NULL,
    requested_ip             VARCHAR(45)  NOT NULL,
    revoked_at               TIMESTAMPTZ,
    last_debit_presented_at  TIMESTAMPTZ,
    created_at               TIMESTAMPTZ  NOT NULL,
    updated_at               TIMESTAMPTZ  NOT NULL
);

-- At most one signed mandate per association.
CREATE UNIQUE INDEX uq_direct_debit_mandates_approved
    ON direct_debit_mandates (association_id)
    WHERE status = 'APPROVED';

-- At most one request in flight per association: a double click cannot create two mandates at Qonto.
CREATE UNIQUE INDEX uq_direct_debit_mandates_in_flight
    ON direct_debit_mandates (association_id)
    WHERE status IN ('REQUESTED', 'PENDING_SIGNATURE');

-- Provider references: unique once Qonto has returned them.
CREATE UNIQUE INDEX uq_direct_debit_mandates_qonto_mandate_id
    ON direct_debit_mandates (qonto_mandate_id)
    WHERE qonto_mandate_id IS NOT NULL;

CREATE UNIQUE INDEX uq_direct_debit_mandates_reference
    ON direct_debit_mandates (unique_mandate_reference)
    WHERE unique_mandate_reference IS NOT NULL;

-- Reads by association, newest first (findByAssociationIdOrderByCreatedAtDesc).
CREATE INDEX idx_direct_debit_mandates_association_created
    ON direct_debit_mandates (association_id, created_at);

CREATE TABLE qonto_mandate_responses (
    id          UUID        NOT NULL PRIMARY KEY,
    mandate_id  UUID        NOT NULL REFERENCES direct_debit_mandates (id),
    kind        VARCHAR(16) NOT NULL CHECK (kind IN ('CREATE', 'READ', 'WEBHOOK', 'CANCEL')),
    http_status INTEGER,
    body        TEXT        NOT NULL,
    received_at TIMESTAMPTZ NOT NULL
);

-- Reads by mandate, in reception order (findByMandateIdOrderByReceivedAtAsc); also backs the foreign key.
CREATE INDEX idx_qonto_mandate_responses_mandate_received
    ON qonto_mandate_responses (mandate_id, received_at);
