package org.commonlink.entity


/**
 * Defines the types of users on the platform.
 *
 * The role is embedded in the JWT (`role` claim) and used by Spring Security
 * as a granted authority (`ROLE_DONOR` / `ROLE_ASSOCIATION`) for route-level access control.
 *
 * Two of these roles are **back-office** roles ([CURATOR], [COMPLIANCE_OFFICER]) and must never be
 * reachable from a public sign-up payload — see [SELF_ASSIGNABLE].
 */
enum class UserRole {
    /** A philanthropist who browses campaigns and makes donations. */
    DONOR,
    /** A non-profit organisation that creates and manages fundraising campaigns. */
    ASSOCIATION,
    /** A platform curator who can perform on-chain moderation actions (verify, pause, etc.). */
    CURATOR,
    /**
     * The AML/CFT compliance officer responsible for reviewing alerts and suspicious-activity
     * reports (SARs). Grants exclusive access to the compliance back-office (/api/compliance/)
     * and nothing else — in particular, no curator moderation actions and no association data.
     */
    COMPLIANCE_OFFICER,
    ;

    companion object {
        /**
         * Roles a caller may request for themselves on a public, unauthenticated sign-up route
         * (email registration, magic link, Google sign-up).
         *
         * [CURATOR] and [COMPLIANCE_OFFICER] are deliberately excluded: they are provisioned
         * out-of-band by [org.commonlink.bootstrap.CuratorBootstrap] and
         * [org.commonlink.bootstrap.ComplianceOfficerBootstrap]. Accepting them from a request body
         * granted anyone who could receive an email full access to the compliance back-office
         * (security audit 2026-08-20, C1).
         *
         * Single source of truth for the DTO constraint
         * ([org.commonlink.validation.SelfAssignableRole]) and the service-side guard in
         * [org.commonlink.service.AuthService].
         */
        val SELF_ASSIGNABLE: Set<UserRole> = setOf(DONOR, ASSOCIATION)
    }
}

/**
 * Tracks how the user's account was originally created.
 *
 * Primarily informational, but also drives UI decisions such as showing "set password"
 * prompts for users who registered via [GOOGLE] or [MAGIC_LINK] and have no password hash.
 */
enum class AuthProvider {
    /** Account created with email + password registration. */
    EMAIL,
    /** Account created via Google OAuth sign-up. */
    GOOGLE,
    /** Account created by clicking a one-time magic-link sent to the user's email. */
    MAGIC_LINK,
    /**
     * Account provisioned automatically by the donation widget for a guest donor.
     *
     * These accounts are non-connectable: no password, no Google sub. The [User.guest]
     * flag is always `true` for accounts with this provider.
     */
    GUEST,
}

/**
 * Lifecycle status of an IBAN entry for a beneficiary.
 *
 * Tracks the verification journey from initial registration through VOP (Verification of Payee)
 * check completion. The status drives UI display and whether a transfer can be initiated.
 */
enum class IbanVerificationStatus {
    /** IBAN has been added but no verification has been attempted yet. */
    PENDING,
    /** IBAN format is syntactically valid (checksum passed) but VOP has not been run. */
    FORMAT_VALID,
    /** VOP returned a positive match — account holder name matches the beneficiary exactly. */
    VERIFIED,
    /** VOP returned a close match — name is similar but not exact; manual review recommended. */
    CLOSE_MATCH,
    /** VOP returned no match — account holder name differs significantly from the beneficiary. */
    NO_MATCH,
    /** VOP could not be completed for the given IBAN (e.g. bank does not support VOP). */
    NOT_POSSIBLE,
    /** IBAN failed format validation (invalid checksum or structure). */
    INVALID
}

/**
 * Raw outcome returned by a VOP (Verification of Payee) check against the beneficiary's bank.
 *
 * Maps directly to the four possible responses defined in the SEPA VOP standard.
 */
enum class VopResult {
    /** The provided name matches the account holder name exactly. */
    MATCH,
    /** The provided name is similar but not identical to the account holder name. */
    CLOSE_MATCH,
    /** The provided name does not match the account holder name. */
    NO_MATCH,
    /** The receiving bank does not support VOP for the given account. */
    NOT_POSSIBLE
}

/**
 * Lifecycle status of a fundraising campaign.
 *
 * Drives visibility to donors and whether donations can be accepted.
 */
enum class CampaignStatus {
    /** Campaign is being configured and is not yet visible to donors. */
    DRAFT,
    /** Campaign is published and actively accepting donations. */
    LIVE,
    /** Campaign is temporarily suspended by the association. */
    PAUSED,
    /** Association requested revert to draft; awaiting CURATOR on-chain execution. */
    REVERT_REQUESTED,
    /** Campaign was cancelled before completion. */
    CANCELLED,
    /** Campaign reached its goal and has been completed. */
    COMPLETED,
    /** Campaign collection period is over (legacy terminal state). */
    ENDED
}

/**
 * Which side of the budget prévisionnel a section belongs to.
 *
 * A complete budget has both EXPENSE (charges) and REVENUE (produits) sections.
 */
enum class BudgetSide {
    /** Expense items (French: charges). */
    EXPENSE,
    /** Revenue/income items (French: produits). */
    REVENUE
}

/**
 * Progress status of a campaign milestone.
 *
 * Only one milestone can be CURRENT at a time; it becomes REACHED once the target amount is hit.
 */
enum class MilestoneStatus {
    /** Target not yet reached and not the current active milestone. */
    LOCKED,
    /** The currently active milestone being worked towards. */
    CURRENT,
    /** Target amount has been reached. */
    REACHED
}

/**
 * KYC verification lifecycle for an association.
 *
 * Cycle: UNVERIFIED → PENDING (after document submission) → VERIFIED | REJECTED.
 * After REJECTED the association can replace documents and resubmit (REJECTED → PENDING).
 */
enum class VerificationStatus {
    /** No documents submitted yet. */
    UNVERIFIED,
    /** Documents submitted, awaiting admin review. */
    PENDING,
    /** Admin has approved the dossier. */
    VERIFIED,
    /** Admin has rejected the dossier; reason stored in [AssociationProfile.verificationRejectionReason]. */
    REJECTED,
}

/**
 * Type of a stored [AssociationDocument].
 *
 * The three `VERIF_*` types are required for KYC verification; the two `MANDATE_*` types
 * are required before signing a fiscal mandate. [OPTIONAL] documents are supplementary
 * (activity reports, audited accounts, etc.) and can have multiple entries per association.
 */
enum class AssociationDocumentType {
    /** Association statutes — required for KYC. */
    VERIF_STATUTS,
    /** RNA receipt or Journal Officiel insertion — required for KYC. */
    VERIF_RNA_RECEIPT,
    /** Legal representative's identity document — required for KYC. */
    VERIF_REPRESENTATIVE_ID,
    /** Association statutes — required for fiscal mandate. */
    MANDATE_STATUTS,
    /** Fiscal ruling (rescrit fiscal) or sworn attestation — required for fiscal mandate. */
    MANDATE_RESCRIT,
    /** Supplementary document freely uploaded by the association (financial reports, etc.). */
    OPTIONAL,
}

/**
 * Eligibility category declared by the association when signing the fiscal mandate.
 *
 * Determines the tax-reduction percentage donors can claim (Art. 200 or 200-1 ter CGI).
 */
enum class MandateEligibility {
    /** Organisme d'intérêt général — 66 % reduction (Art. 200 CGI). */
    OIG_66,
    /** Organisme d'aide aux personnes en difficulté (loi Coluche) — 75 % reduction (Art. 200-1 ter CGI). */
    OIG_75_COLUCHE,
}

/**
 * Operational state of a Mollie Connect connection.
 *
 * BROKEN means the stored refresh token has been rejected by Mollie (rotated, revoked, or
 * expired) and no automated recovery is possible; the frontend must re-trigger the OAuth flow.
 * Stored as a string column so future states can be added without a migration.
 */
enum class MollieConnectionState {
    /** Connection is healthy; access token can be refreshed silently. */
    ACTIVE,
    /** Refresh token was rejected by Mollie; the association must reconnect. */
    BROKEN,
}

/** High-level categorisation of a [org.commonlink.entity.Payout]: personnel vs operational expense. */
enum class PayoutKind {
    REMUNERATION,
    EXPENSE,
    ;

    companion object {
        /**
         * Preset codes that make a payout a personnel expense — 641 « Rémunérations du personnel »
         * and 645 « Charges de sécurité sociale et de prévoyance ». Everything else, including a
         * code the association typed itself, is an operational expense.
         */
        private val REMUNERATION_TYPE_CODES = setOf("641-rem", "645-soc")

        /**
         * Derives the kind from the accounting code, so the two can never contradict each other.
         *
         * The request body carries a `kind` too, and it used to be trusted: a replayed call with
         * `typeCode = "641-rem"` and `kind = EXPENSE` filed a salary as an operating cost, and
         * every click on this platform is replayable. The code is the value the association
         * actually chose from a closed list; the kind was only ever a projection of it computed in
         * the browser, so the browser is no longer asked.
         *
         * Mirrors `kindFromTypeCode` in `app/src/components/campaign/CampaignPaymentsTab.tsx` —
         * the frontend keeps its copy to label its own form, not to decide the stored value.
         */
        fun fromTypeCode(typeCode: String): PayoutKind =
            if (typeCode.trim().lowercase() in REMUNERATION_TYPE_CODES) REMUNERATION else EXPENSE
    }
}

/**
 * Lifecycle status of a [org.commonlink.entity.Payout].
 *
 * - [PENDING]: created, not settled. Reserved on the campaign's available balance.
 * - [CONFIRMED]: settled at the bank. The only status the donor FIFO allocation consumes.
 * - [FAILED]: refused by the bank. Terminal, reserves nothing.
 * - [CANCELLED]: withdrawn by the association while no transfer was in progress
 *   ([org.commonlink.entity.Payout.bridgeStatus] null). Terminal, reserves nothing.
 *
 * Values must stay identical to the `payouts_status_check` constraint.
 */
enum class PayoutStatus { PENDING, CONFIRMED, FAILED, CANCELLED }

/**
 * A business rule preventing a payout from being issued, surfaced to the association
 * before submission so they understand why the "Émettre le paiement" action is blocked.
 */
enum class PayoutBlockingReason {
    /** The selected [org.commonlink.entity.PayeeIban] has not reached [IbanVerificationStatus.VERIFIED]. */
    IBAN_NOT_VERIFIED,
    /** The requested amount exceeds the campaign's available balance. */
    INSUFFICIENT_BALANCE,
    /** The payout label/justification is shorter than 16 characters once trimmed. */
    DESCRIPTION_TOO_SHORT,
}

/**
 * Stable cause of a payout's last failure, translated by the frontend.
 *
 * The first seventeen entries are Bridge's own `status_reason` values, which are bare ISO 20022
 * codes — `AC01`, `NOAS` — and not the prose [Payout.bridgeLastError] also carries. The rest are
 * our own causes, which never reach a bank.
 *
 * Posed at the site where the cause is known and never derived afterwards. Recognising a cause
 * from the text of its message is the anti-pattern already rejected for
 * [org.commonlink.exception.BridgeInitiationNotStartedException]: it breaks on the first
 * rewording, and here that means showing an association the wrong explanation.
 *
 * [Payout.bridgeLastError] keeps the verbatim text for support and is no longer displayed.
 */
enum class PayoutErrorCode {
    /** *(IncorrectAccountNumber)* the account number is either invalid or does not exist. */
    AC01,
    /** *(ClosedAccountNumber)* the account is closed and cannot be used. */
    AC04,
    /** *(BlockedAccount)* the account is blocked and cannot be used. */
    AC06,
    /** *(TransactionForbidden)* Transaction forbidden on this type of account. */
    AG01,
    /** *(InsufficientFunds)* the funds available do not cover the amount. No Demo Bank login. */
    AM04,
    /** *(InvalidNumberOfTransactions)* the number of transactions exceeds the bank's limit. */
    AM18,
    /** *(RequestedExecutionDateTooFarInFuture)* — we send no execution date, so this signals drift. */
    CH03,
    /** *(RequestedByCustomer)* the reject is due to the debtor: refusal or lack of liquidity. */
    CUST,
    /** *(OrderCancelled)* an authorised user cancelled the order at their bank. */
    DS02,
    /** *(InvalidFileFormat)* the original payment request was invalid — our request, our bug. */
    FF01,
    /** *(FraudulentOriginated)* the payment request is considered fraudulent by the bank. */
    FRAD,
    /** *(NotSpecifiedReasonAgentGenerated)* no reason specified by the bank. */
    MS03,
    /** *(NoAnswerFromCustomer)* the association never answered and the bank timed out. */
    NOAS,
    /** *(MissingDebtorAccountOrIdentification)* debtor account or identification inconsistent. */
    RR01,
    /** *(MissingCreditorNameOrAddress)* creditor name or address insufficient for the regulator. */
    RR03,
    /** *(RegulatoryReason)* reject from regulatory reason. */
    RR04,
    /** *(InvalidPartyID)* identification required by the country or payment type is invalid. No Demo Bank login. */
    RR12,

    /** The bank refused and communicated no reason — Bridge omits `status_reason` entirely. */
    UNSPECIFIED,

    /**
     * Bridge returned a `status_reason` this version does not model.
     *
     * Kept rather than collapsed to null: "refused for a reason we cannot name" is not "no failure
     * at all", and the verbatim string is still on [Payout.bridgeLastError] for whoever looks.
     */
    UNKNOWN,

    /** The authorisation window closed before the association authorised. Not a bank refusal. */
    LINK_EXPIRED,
    /** The payment link was revoked before use. Not a bank refusal either. */
    LINK_REVOKED,
    /** Bridge could not be reached, or returned something unusable, while creating the link. */
    INITIATION_FAILED,
    /** Bridge read the link back with a destination it could not vouch for — see the read-back guard. */
    DESTINATION_UNVERIFIED,
    /** The link exists at Bridge but could not be recorded here, so it was revoked immediately. */
    LINK_NOT_RECORDED,
    ;

    companion object {
        /**
         * Maps a Bridge `status_reason` to this enum.
         *
         * @param wireStatusReason the raw value, absent when the bank gave no reason.
         * @return the matching code, [UNSPECIFIED] when Bridge sent none, [UNKNOWN] when it sent
         *   one we do not model — never null, because a rejection always has *a* cause to show.
         */
        fun fromStatusReason(wireStatusReason: String?): PayoutErrorCode {
            val trimmed = wireStatusReason?.trim()?.takeIf { it.isNotEmpty() } ?: return UNSPECIFIED
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) && it.isBridgeStatusReason }
                ?: UNKNOWN
        }
    }

    /** Whether this value is one Bridge can send back, as opposed to one of our own causes. */
    val isBridgeStatusReason: Boolean
        get() = ordinal <= RR12.ordinal

    /**
     * Whether the bank was asked and said no.
     *
     * [NOAS] and [DS02] are deliberately excluded although Bridge reports them under `RJCT`:
     * a timeout waiting for the association, and the association cancelling at its own bank, are
     * nobody ever asking. Stamping them terminal retires a payout for good because someone let a
     * screen expire — the same reasoning that already routes an expired link to a release rather
     * than a failure. See `org.commonlink.service.BridgeWebhookService`.
     */
    val isBankRefusal: Boolean
        get() = isBridgeStatusReason && this != NOAS && this != DS02 ||
            this == UNSPECIFIED || this == UNKNOWN
}

/**
 * State of a Bridge payment initiation for a payout.
 *
 * Deliberately distinct from [PayoutStatus]: this is the bank's view of the transfer, whereas
 * [PayoutStatus] is CommonLink's accounting lifecycle. Only [ACSC] promotes a payout to
 * [PayoutStatus.CONFIRMED], and only [RJCT] demotes it to [PayoutStatus.FAILED] — the bank
 * refused, which is terminal.
 *
 * [LINK_EXPIRED] and [LINK_REVOKED] demote nothing. A link that died unused means nobody ever
 * authorised anything, so the payout goes back to a retryable [PayoutStatus.PENDING] with its
 * amount returned to the campaign. They are therefore transient: reported by
 * [org.commonlink.service.BridgePaymentInitiationService.getPaymentLink] and acted on, never
 * stored on a row — releasing the payout sets its Bridge status back to `null`. Rows written
 * before that rule may still carry them, which is why the column's check constraint keeps them.
 *
 * The first six values are Bridge's ISO 20022 transaction statuses. The last two are payment-link
 * terminal states, kept in the same enum because exactly one of the two levels is meaningful at a
 * time: before the association has authenticated at its bank there is no transaction yet, only a
 * link that can expire or be revoked.
 */
enum class BridgePaymentStatus {
    /** Link created, the association has not authenticated at its bank yet. */
    CREA,
    /** Accepted by Bridge, awaiting bank-side authorisation. */
    ACTC,
    /** Authorised and pending settlement — funds are on their way. */
    PDNG,
    /** Terminal success: the transfer was accepted and settled by the bank. */
    ACSC,
    /**
     * Terminal failure: rejected by the bank. Bridge's `status_reason` carries the cause as a bare
     * ISO 20022 code — `AC01`, `NOAS` — mapped to [PayoutErrorCode] and stored in
     * [Payout.bridgeLastErrorCode], the raw string going to [Payout.bridgeLastError].
     *
     * Not every `RJCT` is a refusal: `NOAS` and `DS02` mean the association never answered or
     * cancelled at its own bank, and those release the payout instead of failing it — see
     * [PayoutErrorCode.isBankRefusal].
     */
    RJCT,
    /** Partial execution — only meaningful for bulk transfers; a payout carries a single transaction. */
    PART,
    /** The link expired before the association authenticated: nothing was asked, nothing owed. */
    LINK_EXPIRED,
    /** The link was revoked before use — same outcome, and how a rejected link is closed. */
    LINK_REVOKED,
    ;

    /** Whether no further state change is expected. */
    val isTerminal: Boolean
        get() = this == ACSC || this == RJCT || this == LINK_EXPIRED || this == LINK_REVOKED

    /** Whether the transfer is engaged: the amount must stay reserved on the campaign. */
    val isInFlight: Boolean
        get() = !isTerminal

    /**
     * Whether the transfer has left the association's hands, so the link dying cannot stop it.
     *
     * [CREA] and [ACTC] both mean the association has not yet authorised at its bank; on a link
     * that has expired or been revoked it never will, because the URL that would let it is dead.
     * From [PDNG] on, the bank is executing and the link's fate is irrelevant.
     *
     * Observed on 2026-09-23: a payer entered the tunnel, created a payment request, abandoned it,
     * and the link expired five minutes later. Bridge sent `payment.link.updated` as hoped, but
     * letting the request's `ACTC` win reported the payout in flight for ever and kept its amount
     * engaged on the campaign — the very outcome the expiry was meant to prevent.
     */
    val survivesLinkDeath: Boolean
        get() = this == PDNG || this == PART || isTerminal

    companion object {
        /**
         * Maps a Bridge transaction status wire value to this enum.
         *
         * @return the matching constant, or null for an unrecognised or absent value — an unknown
         *   state must never be mistaken for a terminal one.
         */
        fun fromTransactionWire(value: String?): BridgePaymentStatus? =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) && it != LINK_EXPIRED && it != LINK_REVOKED }
    }
}

/**
 * AML/CFT (LCB-FT) risk level assigned to an association or a donation.
 *
 * Capturing the level without the associated [AssociationProfile.riskClassificationVersion]
 * renders a past assessment uninterpretable once the classification document is revised.
 * The mapping from a risk level to the corresponding due-diligence measures (simplified,
 * standard, or enhanced) is defined in a versioned classification document, not in this code.
 */
enum class RiskLevel {
    /** Low risk — simplified due diligence may apply per the current classification. */
    LOW,
    /** Standard risk — baseline due diligence applies. Default for all new records. */
    STANDARD,
    /** High risk — enhanced due diligence required per the current classification. */
    HIGH,
}

/**
 * Distingue les représentants légaux (REPRESENTATIVE) des bénéficiaires effectifs stricts
 * (BENEFICIAL_OWNER) au sein de la table `beneficial_owner`.
 *
 * Art. R.561-3 CMF (décret n°2024-720 du 5 juillet 2024) : pour une association, tout
 * administrateur, membre de surveillance ou dirigeant est bénéficiaire effectif. Les deux
 * catégories sont soumises au contrôle de gel et à un gate d'approbation distinct.
 */
enum class BeneficialOwnerType { BENEFICIAL_OWNER, REPRESENTATIVE }

/**
 * Compliance status of an [AssociationProfile] (IC-44 — canal de signalement de campagne).
 *
 * Cycle : `ACTIVE → ALERT` (signalement public reçu, [org.commonlink.entity.ComplianceAlertOrigin.CAMPAIGN_REPORT]
 * ouvert) → `SUSPENDED` (signalement confirmé fondé) → `ACTIVE` (réactivation par la compliance).
 * `ALERT` ne bloque rien publiquement — seul `SUSPENDED` gate les dons, voir
 * [org.commonlink.service.PublicWidgetService].
 */
enum class AssociationStatus { ACTIVE, ALERT, SUSPENDED }

/**
 * A versioned legal document text whose acceptance is recorded (ACPR notice / art. 1740 A CGI proof of acceptance):
 * `CGU` donor terms, `CGV` association terms, `PRIVACY` privacy policy. Mirrored by the
 * `legal_document_type_check` and `legal_acceptance_document_type_check` constraints (V99).
 */
enum class LegalDocumentType { CGU, CGV, PRIVACY }

/**
 * How [org.commonlink.entity.LegalDocument.content] must be read — mirrors the
 * `legal_document_content_format_check` constraint (V97).
 * - `TEXT`: plain text (the V73 placeholder rows).
 * - `JSON_V1`: structured text ([org.commonlink.dto.LegalTextV1]) injected at startup by
 *   [org.commonlink.bootstrap.LegalDocumentSeeder] — no HTML, no CSS.
 */
enum class LegalContentFormat { TEXT, JSON_V1 }

/** Who accepted a [LegalDocumentType] — see [org.commonlink.entity.LegalAcceptance]. */
enum class LegalAcceptanceSubjectType { DONOR, ASSOCIATION }

/**
 * Why a campaign's DRAFT→LIVE publish attempt was refused by
 * [org.commonlink.service.CampaignService.preparePublish] — one value per guard in that method, in
 * the order they are evaluated. Recorded on the compliance audit journal
 * ([org.commonlink.service.ComplianceAuditLogService.appendCampaignReviewRefused]); the annual
 * ACPR activity report's "projets reçus / retenus" metric (art. R.548-4 II CMF) is derived from
 * these events alongside [org.commonlink.service.ComplianceAuditLogService.appendCampaignReviewRetained].
 *
 * Freeze-list hits, out-of-scope refusals and manual curator rejections are **not** represented
 * here: those are association-level KYB outcomes recorded on their own journal entries
 * ([org.commonlink.service.ComplianceAuditLogService.appendOutOfScopeRefusal],
 * [org.commonlink.service.ComplianceAuditLogService.appendNoRepresentativeRefusal]). At this gate
 * they only ever surface as [KYB_NOT_VERIFIED] — `preparePublish` has no visibility into why
 * `verificationStatus` isn't `VERIFIED`.
 */
enum class CampaignReviewRefusalReason {
    GOAL_MISSING,
    SCHEDULE_MISSING,
    BUDGET_UNBALANCED,
    IMPACT_GOALS_MISSING,
    KYB_NOT_VERIFIED,
    BANK_NOT_CONNECTED,
    BANK_CONNECTION_BROKEN,
    BANK_KYC_INCOMPLETE,
    /** No active fiscal mandate: no receipt could be issued for the donations. */
    FISCAL_MANDATE_MISSING,
    /** A [ReceiptPrerequisite] is missing: no receipt could be issued for the donations. */
    RECEIPT_PREREQUISITES_MISSING,
    /**
     * No SEPA direct debit mandate in force: never signed, revoked, or lapsed (36 months without a debit). Required
     * at every publication (SEPA mandate sprint S6.1, decisions 12 and 25).
     */
    DIRECT_DEBIT_MANDATE_MISSING,
    CGU_NOT_ACCEPTED,
    /**
     * The association's collection is suspended for non-payment by a curator (billing sprint part 2, point 4, F9):
     * no publication until it is lifted, whatever the mandate. Journal payload only, no database CHECK.
     */
    BILLING_SUSPENDED,
}

/**
 * Cause of a campaign -- what the campaign funds, not what the association is. Exactly one per
 * campaign, chosen in the campaign editor; it drives the discovery chips on the landing page.
 *
 * Persisted by name in `campaigns.category` (CHECK constraint in V82 mirrors this list exactly).
 */
enum class CampaignCause {
    /** Poverty, housing, integration, social ties. Food aid belongs to [ALIMENTATION]. */
    SOLIDARITE,
    /** Food aid, sustainable food, agriculture. */
    ALIMENTATION,
    /** Care, diseases, medical research. */
    SANTE,
    /** Child protection, education, training, youth. */
    ENFANCE_EDUCATION,
    /** Shelters, animal care, wildlife. */
    ANIMAUX,
    /** Projects dedicated to people with disabilities, including sports or educational ones. */
    HANDICAP,
    /** Climate, biodiversity, natural environments, waste. Agriculture belongs to [ALIMENTATION]. */
    ENVIRONNEMENT,
    /** Creation, performing arts, heritage. */
    CULTURE,
    /** Sport practice, clubs. Disability sport belongs to [HANDICAP]. */
    SPORT,
    /** Human rights, equality, access to justice. */
    DROITS_CITOYENNETE,
    /** Anything else. Selectable in the editor but never displayed on public discovery. */
    AUTRE,
}

/**
 * Reach of a campaign, always **derived** from its [ActionPlaceType] -- never entered by the
 * association.
 */
enum class CampaignScope {
    LOCALE,
    NATIONALE,
    INTERNATIONALE,
}

/**
 * Kind of "lieu de l'action" a campaign declares. Determines which code the campaign stores
 * (`campaigns.action_place_code`) and its derived [scope].
 *
 * @property scope Reach derived from this place kind.
 */
enum class ActionPlaceType(val scope: CampaignScope) {
    /** A French commune; code = INSEE commune code (e.g. `06155`). Carries coordinates. */
    COMMUNE(CampaignScope.LOCALE),
    /** A French department; code = department code (e.g. `06`, `2A`, `974`). No coordinates. */
    DEPARTEMENT(CampaignScope.LOCALE),
    /** The whole of France; no code. */
    FRANCE(CampaignScope.NATIONALE),
    /** A foreign country; code = ISO 3166-1 alpha-2 (never `FR`). */
    PAYS(CampaignScope.INTERNATIONALE),
}

/**
 * Lifecycle of a [HelloAssoConnection].
 *
 * Stored as a string column with a CHECK constraint (V88) whose values must stay identical to these entries.
 */
enum class HelloAssoConnectionState {
    /** Row created (notification token issued) but no API keys linked yet. */
    NOT_LINKED,
    /** Keys linked and the refresh token works. */
    ACTIVE,
    /** HelloAsso rejected the refresh token; the association must re-enter its keys. */
    BROKEN,
    /** Disconnected by the association: tokens erased, row and notification token kept for history. */
    DISCONNECTED,
}

/**
 * Lifecycle of the [QontoConnection] (OAuth connection of CommonLink's own Qonto organization). No row means "never
 * connected".
 *
 * Stored as a string column with a CHECK constraint (V107) whose values must stay identical to these entries.
 */
enum class QontoConnectionState {
    /** Tokens obtained and the refresh token works. */
    ACTIVE,
    /** Qonto rejected the refresh token (`invalid_grant`): a curator must connect Qonto again. */
    BROKEN,
}

/**
 * Where the money of a confirmed HelloAsso donation stands between HelloAsso and the association's bank account
 * ([HelloAssoDonationFunds]). Only [AVAILABLE] money can fund a payout ([Donation.fundsAvailableAt]).
 *
 * Stored as a string column with a CHECK constraint (V92) whose values must stay identical to these entries.
 */
enum class FundsState {
    /** Held by HelloAsso (on the payer's wallet, being transferred, or on the association's HelloAsso account). */
    AT_PROVIDER,
    /** HelloAsso is preparing the payout (`WaitingForCashOutConfirmation`). */
    PAYOUT_PREPARING,
    /** Paid out by HelloAsso (`CashedOut`), not yet considered arrived on the association's bank account. */
    IN_TRANSIT,
    /** Arrived: settlement delay elapsed or transfer receipt confirmed. Terminal. */
    AVAILABLE,
    /** Refunded or contested: never spendable. Terminal. */
    WITHDRAWN,
}

/**
 * How a HelloAsso donation became [FundsState.AVAILABLE].
 *
 * Stored as a string column with a CHECK constraint (V92) whose values must stay identical to these entries.
 */
enum class ReceiptConfirmationMode {
    /** The settlement delay after the payout elapsed. */
    AUTO,
    /** The association confirmed it received the transfer. */
    MANUAL,
    /** A curator released the funds on a bank statement line. */
    CURATOR_RELEASE,
}

/**
 * How the receipt signature of an association ([AssociationSignature]) was produced. Every mode stores an image.
 *
 * Stored as a string column with a CHECK constraint (V98) whose values must stay identical to these entries.
 */
enum class SignatureMode {
    /** An image file (PNG or JPEG) imported by the association. */
    UPLOAD,
    /** Drawn on screen and exported as a PNG. */
    DRAWN,
}

/**
 * Association data a fiscal receipt cannot be issued without, computed by
 * [org.commonlink.service.ReceiptPrerequisiteService.missing]. Never persisted.
 *
 * Signing the fiscal mandate, publishing a campaign, collecting a donation and generating a receipt all
 * require none of them to be missing.
 */
enum class ReceiptPrerequisite {
    /** No receipt signature saved ([AssociationSignature] row absent). */
    SIGNATURE,
    /** [AssociationProfile.legalObject] blank: the receipt must state the beneficiary's object. */
    LEGAL_OBJECT,
    /** Any of [AssociationProfile.addressLine1], [AssociationProfile.postalCode], [AssociationProfile.city] blank. */
    HEAD_OFFICE_ADDRESS,
}

/**
 * Verdict of [org.commonlink.service.HelloAssoKybMatcher]: is the HelloAsso organization the association verified on
 * CommonLink? Never persisted as such (see [HelloAssoLinkAttemptOutcome]).
 */
enum class HelloAssoKybOutcome(val matches: Boolean) {
    /** Both sides have a RNA and they are equal. */
    MATCH_RNA(true),
    /** No RNA on one side; the normalized names are equal. */
    MATCH_NAME(true),
    /** Both sides have a RNA and they differ: refused even when the names agree. */
    RNA_MISMATCH(false),
    /** No RNA on one side; the normalized names differ. */
    NAME_MISMATCH(false),
}

/**
 * Outcome of one HelloAsso key check by an association ([HelloAssoLinkAttempt]).
 *
 * Stored as a string column with a CHECK constraint (V100) whose values must stay identical to these entries.
 */
enum class HelloAssoLinkAttemptOutcome {
    /** The organization is the association's: the check can be confirmed with the mandate. */
    MATCHED,
    /** No RNA on one side and the names differ. */
    NAME_MISMATCH,
    /** Both RNAs known and different. */
    RNA_MISMATCH,
    /** The organization is already linked to another association. */
    ORGANIZATION_ALREADY_LINKED,
    /** HelloAsso refused the keys. */
    INVALID_KEYS,
    /** The keys reach no organization, or several. */
    ORGANIZATION_UNRESOLVED,
    /** HelloAsso unreachable, failing, or refusing the request. */
    HELLOASSO_UNAVAILABLE,
    /** HelloAsso rate limit reached. */
    HELLOASSO_RATE_LIMITED,
}

/**
 * Lifecycle of a [DirectDebitMandate]: a SEPA direct debit mandate signed on Qonto's page (not the fiscal mandate).
 *
 * Stored as a string column with a CHECK constraint (V108, replaced in V109 and V112) whose values must stay identical
 * to these entries. At most one [APPROVED] and at most one in-flight ([REQUESTED] or [PENDING_SIGNATURE]) row per
 * association (partial unique indexes): both may exist side by side while a replacement (account change, lapsed
 * mandate) awaits its signature. When the replacement is signed, the previous mandate becomes [REPLACED].
 */
enum class DirectDebitMandateStatus {
    /** Signature request recorded (trace written) before Qonto is called: claims the association's in-flight slot. */
    REQUESTED,

    /** Qonto refused or did not answer the creation. Final: frees the in-flight slot and keeps the trace. */
    CREATION_FAILED,

    /** Created at Qonto (`pending_signature`): its signing page awaits the association. */
    PENDING_SIGNATURE,

    /** Signed (`approved` at Qonto, as re-read after the webhook). */
    APPROVED,

    /**
     * Signed, then replaced by a new signed mandate (account change, lapsed mandate; decisions 14 and 26): moved out of
     * `APPROVED` in the transaction that made its replacement `APPROVED`, to be canceled at Qonto afterwards. Not in
     * force any more. Its re-read moves it to [CANCELED], [EXPIRED], [DECLINED] or [UNRECOGNISED]. CHECK in V112.
     */
    REPLACED,

    /** Canceled at Qonto (revocation, or end of a replacement). Final. */
    CANCELED,

    /** `expired` at Qonto: the signing link lapsed (6 months per Qonto's help centre) before any signature. Final. */
    EXPIRED,

    /** `declined` at Qonto: the signature was refused. Final. */
    DECLINED,

    /**
     * Re-read with a status Qonto does not document (decision 27: a new mandate is then created). Final; a technical
     * alert is raised so that a human looks at the stored response. CHECK constraint in V109.
     */
    UNRECOGNISED,
}

/**
 * Why a signed [DirectDebitMandate] ended (billing sprint F6 bis, V121, V122, decision 12): written when it leaves
 * [DirectDebitMandateStatus.APPROVED]. Only [REVOKED_BY_ASSOCIATION], [CANCELED_OUTSIDE] and [REVOKED_BY_BANK] are a
 * revocation (collection suspended, invoices due to be paid by transfer, e-mail 7). No automatic end (Julian, 15/12,
 * option 2): a mandate stays in force after the last campaign closure until the association revokes it. Stored as a
 * string column with a CHECK constraint whose values must stay identical to these entries.
 */
enum class DirectDebitMandateEndReason {
    /** Revoked by the association with the « Révoquer » button. */
    REVOKED_BY_ASSOCIATION,

    /** Canceled at Qonto outside the platform (e.g. by the finance team after a revocation received by the bank). */
    CANCELED_OUTSIDE,

    /** Canceled by CommonLink after a debit rejected for a revocation reason (MD01, AC06). */
    REVOKED_BY_BANK,

    /** Replaced by a new signed mandate (account change, lapsed mandate). Not a revocation. */
    REPLACED;

    /** Whether this end is a revocation (suspends the collection, triggers the billing effects). */
    val isRevocation: Boolean
        get() = this == REVOKED_BY_ASSOCIATION || this == CANCELED_OUTSIDE || this == REVOKED_BY_BANK

    companion object {
        /** Every end reason that is a revocation ([isRevocation]). */
        val REVOCATIONS: Set<DirectDebitMandateEndReason> = entries.filter { it.isRevocation }.toSet()
    }
}

/**
 * Which e-mail a [DirectDebitMandateNotice] is (billing sprint F6 bis, V121). Stored as a string column with a CHECK
 * constraint whose values must stay identical to these entries.
 */
enum class DirectDebitMandateNoticeKind {
    /** E-mail 7: the mandate was revoked (collection suspended, invoices due to be paid by transfer). */
    REVOKED,

    /** The invoices still due are debited on the new signed mandate: their date and amounts (prior notification). */
    SIGNED_WITH_DUE,
}

/** What a stored [QontoMandateResponse] answered. CHECK constraint in V108, identical to these entries. */
enum class QontoMandateResponseKind {
    /** Response to the creation of the mandate (`POST /v2/sepa/direct_debit_mandates`). */
    CREATE,

    /**
     * Response to a re-read of the mandate (`GET /v2/sepa/direct_debit_mandates/{id}`), or a page of the client's
     * mandates read before creating one (`GET /v2/sepa/direct_debit_mandates?client_id=…`).
     */
    READ,

    /** Body of a `v1/sepa-direct-debit-mandates` webhook whose signature was verified. */
    WEBHOOK,

    /** Response to a cancellation (`POST /v2/sepa/direct_debit_mandates/{id}/cancel`). */
    CANCEL,
}

/**
 * Status of a CommonLink monthly invoice ([BillingInvoice], billing sprints F3 to F6). CHECK constraint
 * `chk_billing_invoices_status` (V117, replaced in V119 and V120), identical to these entries.
 */
enum class BillingInvoiceStatus {
    /**
     * Calculated by the pass of the 1st, not yet issued at Qonto; may wait for a condition ([BillingInvoice.issueProblem]).
     * Shown to the curator only (the association's Billing screen hides it).
     */
    CALCULATED,

    /**
     * Written before the creation call at Qonto (F4, C3): the invoice may exist at Qonto. Never created again before a
     * search at Qonto by client and billed month, once the lease ([BillingInvoice.claimedAt]) has expired.
     */
    ISSUING,

    /** Created at Qonto with totals equal to ours: numbered, not sent yet (its PDF and our e-mail are pending). */
    ISSUED,

    /**
     * Our e-mail left (the prior notification of the debit), after the e-invoicing sending when there was one. Since F6,
     * also an invoice whose next presentation was announced by a notice ([BillingInvoice.presentation] 2 or 3, date in
     * [BillingInvoice.announcedSettlementDate], e-mail at [BillingInvoice.noticeSentAt]), waiting for its debit.
     */
    SENT,

    /**
     * A debit of the invoice exists (billing sprint F5): written with its [BillingDebit] row before the creation call at
     * Qonto, then followed until settled or failed. Only for an invoice announced as a direct debit (CHECK in V119).
     */
    DEBITING,

    /**
     * The invoice will be presented again and the notice of that presentation ([BillingInvoiceNotice]) is still to be
     * sent; once sent, the invoice is `SENT` again with the new date. Two origins (billing sprint F6): a debit the bank
     * rejected or refunded (the presentation counts, [BillingInvoice.presentation] + 1, notice `REFUSED`, `REFUNDED` or
     * `POSTPONED`); or a debit that failed or was not presented through no fault of the association (refused or
     * canceled by Qonto, rejected for a reason on CommonLink's side, not created in time, created with another amount,
     * contestation lifted too late; Julian, 15/12/2026), presented again with the same presentation and a notice
     * `RETRY`, never asked by transfer. Only for an invoice announced as a direct debit (CHECK in V120).
     */
    NOTICE_DUE,

    /**
     * « À régler par virement » (billing sprint F6): never presented again as a debit; the reason is in
     * [BillingInvoice.transferReason]. Settled when Qonto shows the invoice paid (a transfer matched there or by hand).
     */
    TRANSFER_DUE,

    /**
     * Paid: the debit was settled at Qonto (`completed`), or Qonto already showed the invoice paid before its debit
     * (a transfer matched by Qonto or by hand). [BillingInvoice.paidAt] is set; marked paid at Qonto once
     * ([BillingInvoice.qontoMarkedPaidAt]).
     */
    PAID,

    /**
     * Handled by hand, for what the application does not automate: not debited for want of a mandate in force or
     * because the mandate in force was never notified, a Qonto invoice no longer payable, a refund contested as
     * unauthorized (MD01). A human contacts the association. The reason is in [BillingInvoice.settlementProblem].
     * Settled when Qonto shows the invoice paid. A failure through no fault of the association never lands here: it is
     * presented again (`NOTICE_DUE`, notice `RETRY`; Julian, 15/12/2026).
     */
    SETTLEMENT_FAILED,

    /**
     * Created at Qonto but not usable (totals different from ours), or several Qonto invoices match after an uncertain
     * outcome: never sent nor debited; a human cancels it at Qonto. The reason is in [BillingInvoice.issueProblem].
     */
    BLOCKED,
}

/**
 * Why a monthly invoice waits (`CALCULATED` or `ISSUED`) or is `BLOCKED` (billing sprint F4, column `issue_problem`,
 * CHECK `chk_billing_invoices_issue_problem` in V117, replaced in V118, identical to these entries). A waiting invoice is retried at each
 * pass; a technical alert is raised only when the reason changes.
 */
enum class BillingInvoiceIssueProblem {
    /** The invoice has no line, or its lines do not sum to its amounts (an invoice calculated before V116). */
    LINES_MISMATCH,

    /** A late line cites an invoice that has no Qonto number yet (or is blocked): never an empty « n° ». */
    REFERENCED_INVOICE_NOT_ISSUED,

    /** The association has no contact e-mail (decision 11): the invoice is neither numbered nor sent. */
    NO_CONTACT_EMAIL,

    /** The association is not a Qonto client yet (no signature request of its direct debit mandate). */
    NO_QONTO_CLIENT,

    /** The association's profile lacks what Qonto needs to invoice it (address, name). */
    INCOMPLETE_PROFILE,

    /** Qonto refused the update of the association's client. */
    QONTO_CLIENT_REFUSED,

    /** Qonto refused the invoice creation (nothing was created). */
    QONTO_INVOICE_REFUSED,

    /** Qonto did not answer while the association's client was completed. */
    QONTO_UNAVAILABLE,

    /** Our invoice e-mail could not be sent; retried at the next pass. */
    EMAIL_FAILED,

    /**
     * `ISSUED` for more than 24 hours ([BillingInvoice.issuedAt]) and still waiting for its PDF or for an answer of Qonto
     * (re-read, client, e-invoicing): recorded once so that the alert is raised once (V118); retried at each pass.
     */
    QONTO_DELAYED,

    /** `BLOCKED`: Qonto's total or VAT differs from ours. */
    TOTAL_MISMATCH,

    /** `BLOCKED`: after an uncertain creation, several Qonto invoices match the client and the billed month. */
    AMBIGUOUS_QONTO_MATCH,
}

/** How an invoice was sent (billing sprint F4, column `sent_channel`, CHECK in V117, identical to these entries). */
enum class BillingInvoiceSendChannel {
    /** Accepted by Qonto for the e-invoicing network (`send_by_einvoice`); our e-mail carries no PDF. */
    E_INVOICE,

    /** As a PDF attached to our e-mail. */
    EMAIL,
}

/**
 * What our invoice e-mail announced (billing sprint F4, column `announced_settlement`, CHECK in V117, identical to these
 * entries); F5 debits only the invoices announced as [DIRECT_DEBIT].
 */
enum class BillingInvoiceSettlement {
    /**
     * A debit on the announced date ([BillingInvoice.announcedSettlementDate]: the due date, or a later 15th when the
     * e-mail left too late), under the association's approved direct debit mandate (amount, date, RUM, ICS). A mandate
     * revoked after this announcement changes nothing here: the invoice keeps this value and gets neither transfer
     * instructions nor a new e-mail (not handled before F6). Since F5, such an invoice is not debited
     * (`SETTLEMENT_FAILED`, `NO_MANDATE_IN_FORCE` or `MANDATE_REPLACED`, alert): handled by hand.
     */
    DIRECT_DEBIT,

    /** No direct debit mandate in force when the e-mail left: to be paid by transfer by the announced date. */
    TRANSFER,
}

/**
 * Why a monthly invoice is `SETTLEMENT_FAILED` (billing sprint F5, column `settlement_problem`, CHECK in V119, replaced
 * in V120 and V123, identical to these entries). Each one raises one alert to the technical mailbox and to finances@
 * (C83, C85); nothing is presented again automatically. A failure through no fault of the association (refused or
 * canceled by Qonto, rejected on CommonLink's side, not created in time, another amount, contestation lifted too late)
 * never lands here since V123: it is presented again with a `RETRY` notice (Julian, 15/12/2026).
 */
enum class BillingInvoiceSettlementProblem {
    /** No approved mandate in force at the debit date (revoked, canceled outside the platform, lapsed, none). */
    NO_MANDATE_IN_FORCE,

    /**
     * The mandate in force was signed on or after the day our invoice e-mail left (C76): its RUM and account were never
     * notified 10 days before, so it is not debited.
     */
    MANDATE_REPLACED,

    /** The Qonto invoice is neither unpaid nor paid (canceled) when its debit is due. */
    QONTO_INVOICE_NOT_PAYABLE,

    /** The debit was refunded to the association as unauthorized (MD01, up to 13 months): never presented again (F6). */
    DEBIT_REVERSED,
}

/**
 * Why a monthly invoice is `TRANSFER_DUE` (billing sprint F6, column `transfer_reason`, CHECK in V120, identical to these
 * entries).
 */
enum class BillingInvoiceTransferReason {
    /** The postponed presentation (the 3rd) failed too: article 31, the association receives e-mail 6. */
    POSTPONEMENT_FAILED,

    /**
     * The debit was refunded to the association while no mandate is in force any more: no e-mail (6 B removed by
     * Julian on 15/12/2026), an alert to finances@; taken up by the next mandate signed.
     */
    REFUND_WITHOUT_MANDATE,

    /**
     * The debit was rejected because the mandate is revoked or blocked (MD01, AC06): never presented again. Mandate
     * cancellation and e-mail 7 come with billing sprint F6 bis; until then, an alert asks for them.
     */
    MANDATE_REVOKED,

    /** The next presentation was due but no mandate was in force any more (revoked in between): no e-mail before F6 bis. */
    NO_MANDATE_IN_FORCE,
}

/**
 * What a [BillingInvoiceNotice] announces to the association (billing sprint F6, column `kind`, CHECK in V120, replaced
 * in V123, identical to these entries; Julian's e-mails of 10/12/2026 and his rule of 15/12/2026 for [RETRY]).
 */
enum class BillingInvoiceNoticeKind {
    /** E-mail 3: the bank refused the debit, presented again on a date at least 10 days after the e-mail. */
    REFUSED,

    /** E-mail 4: the bank refunded the debit, presented again on a date at least 10 days after the e-mail. */
    REFUNDED,

    /** E-mail 5: the new presentation failed, postponed to a 15th at least 10 days after the e-mail. */
    POSTPONED,

    /** E-mail 6 (variant A or B from [BillingInvoice.transferReason]): to be paid by transfer. */
    TRANSFER,

    /**
     * The debit could not be presented, or failed, through no fault of the association (refused or canceled by Qonto,
     * rejected for a reason on CommonLink's side, not created at Qonto in time, created with another amount, contestation
     * lifted too late): presented again for the same amount on a date at least 10 days after the e-mail, computed as for
     * [REFUSED]. The presentation is not counted ([BillingInvoice.presentation] unchanged) and no transfer is ever asked.
     * Its debit is the one that failed, or none when no debit row was created for the attempt or when that debit may
     * already carry a notice (contestation lifted too late).
     */
    RETRY,
}

/**
 * Where one debit of a monthly invoice stands (billing sprint F5, [BillingDebit], CHECK in V119, identical to these
 * entries; C73). Qonto's own status of the collection is kept as text next to it ([BillingDebit.qontoStatus]).
 */
enum class BillingDebitStatus {
    /** Written before the creation call at Qonto: the debit may exist there. Never created again before a search. */
    REQUESTED,

    /** Created at Qonto with the invoice's amount; its collection is `pending`. */
    SCHEDULED,

    /** Debited from the association's account, funds held by Qonto (`on_hold`). */
    COLLECTED,

    /** Collected and settled on CommonLink's account (`completed`). */
    SETTLED,

    /** Declined, rejected or canceled at Qonto (`declined`, `rejected`, `canceled`). Final. */
    FAILED,

    /** Returned by the bank or refunded to the debtor after collection (`returned`, `refunded`). Final. */
    REVERSED,

    /** Qonto refused the creation, or none was created within the window: nothing exists at Qonto. Final. */
    REFUSED,

    /**
     * Canceled by CommonLink at Qonto: amount different from the invoice's (C79), a transfer received for the invoice, or
     * a contestation (F6). Never followed again, so that its `canceled` collection is never read as a rejection. Final.
     */
    CANCELED,
}
