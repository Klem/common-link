/**
 * SEPA direct debit mandate of the association (SEPA mandate sprint), signed on Qonto's page. Not the fiscal mandate
 * (`types/mandate.ts`): two different objects, never shortened to "mandat" in the UI.
 */

/** State of the "Mandat de prélèvement" tab (`DirectDebitMandateTabState` in the API). */
export const DirectDebitMandateTabState = {
  /** No mandate signed, none awaiting its signature, collection not suspended. */
  NONE: 'NONE',
  /** A mandate awaits its signature on Qonto's page, no signed mandate (first signature, or after a revocation). */
  SIGNATURE_IN_PROGRESS: 'SIGNATURE_IN_PROGRESS',
  /** A signed mandate, not lapsed: publication allowed. */
  ACTIVE: 'ACTIVE',
  /** A signed mandate, lapsed (36 months without a debit): publication refused, collection not blocked. */
  LAPSED: 'LAPSED',
  /** The last signed mandate was revoked, none replaces it: publication refused, collection suspended. */
  REVOKED: 'REVOKED',
} as const;
export type DirectDebitMandateTabState = typeof DirectDebitMandateTabState[keyof typeof DirectDebitMandateTabState];

/** `code` of the Problem Details the direct debit mandate endpoints answer (`DirectDebitMandateErrorCode` in the API). */
export const DirectDebitMandateErrorCode = {
  SIGNER_NAME_REQUIRED: 'SIGNER_NAME_REQUIRED',
  SIGNER_NAME_TOO_LONG: 'SIGNER_NAME_TOO_LONG',
  SIGNER_ROLE_REQUIRED: 'SIGNER_ROLE_REQUIRED',
  SIGNER_ROLE_TOO_LONG: 'SIGNER_ROLE_TOO_LONG',
  SIGNATURE_PLACE_REQUIRED: 'SIGNATURE_PLACE_REQUIRED',
  SIGNATURE_PLACE_TOO_LONG: 'SIGNATURE_PLACE_TOO_LONG',
  AUTHORISATION_REQUIRED: 'AUTHORISATION_REQUIRED',
  SIGNATURE_ALREADY_IN_PROGRESS: 'SIGNATURE_ALREADY_IN_PROGRESS',
  MANDATE_ALREADY_ACTIVE: 'MANDATE_ALREADY_ACTIVE',
  QONTO_UNAVAILABLE: 'QONTO_UNAVAILABLE',
  MANDATE_NOT_CANCELABLE: 'MANDATE_NOT_CANCELABLE',
  NO_ACTIVE_MANDATE: 'NO_ACTIVE_MANDATE',
  SIGNATURE_LINK_EXPIRED: 'SIGNATURE_LINK_EXPIRED',
  /** Revocation refused while a signed mandate must stay in force: a campaign is published or paused (F6 bis). */
  REVOCATION_BLOCKED_BY_CAMPAIGN: 'REVOCATION_BLOCKED_BY_CAMPAIGN',
  /** Revocation refused while a signed mandate must stay in force: an invoice is not paid, or a donation is still to bill. */
  REVOCATION_BLOCKED_BY_INVOICE: 'REVOCATION_BLOCKED_BY_INVOICE',
  /** « Annuler cette demande » with no request awaiting its signature: it was signed, expired or canceled meanwhile (Q6). */
  NO_PENDING_REQUEST: 'NO_PENDING_REQUEST',
  /** Answered by the Qonto connection check shared with the curator endpoints (`QontoErrorCode` in the API). */
  QONTO_NOT_CONFIGURED: 'QONTO_NOT_CONFIGURED',
} as const;
export type DirectDebitMandateErrorCode = typeof DirectDebitMandateErrorCode[keyof typeof DirectDebitMandateErrorCode];

/**
 * Maximum lengths of the signer declaration, counted once trimmed: mirror of the API rules
 * (`SIGNER_NAME_TOO_LONG`, `SIGNER_ROLE_TOO_LONG`, `SIGNATURE_PLACE_TOO_LONG`).
 */
export const SIGNER_NAME_MAX = 255;
export const SIGNER_ROLE_MAX = 100;
export const SIGNATURE_PLACE_MAX = 100;

/** What keeps the signed mandate in force (`DirectDebitMandateRevocationBlocker` in the API, F6 bis). */
export const DirectDebitMandateRevocationBlocker = {
  /** A campaign is published, paused, or waiting for a revert to draft. */
  CAMPAIGN: 'CAMPAIGN',
  /** An invoice is not paid yet, or a donation collected and not billed yet will be. */
  INVOICE: 'INVOICE',
} as const;
export type DirectDebitMandateRevocationBlocker =
  typeof DirectDebitMandateRevocationBlocker[keyof typeof DirectDebitMandateRevocationBlocker];

/** The request awaiting its signature, as CommonLink recorded it. `requestedAt` is an ISO instant. */
export interface DirectDebitMandatePendingRequest {
  requestedAt: string;
  signerName: string;
  signerRole: string;
}

/**
 * `GET /api/association/direct-debit-mandate`: read from the database only. The mandate fields describe the mandate
 * shown (the signed one, else the revoked one while it suspends the collection); dates are `yyyy-MM-dd`.
 */
export interface DirectDebitMandateStateDto {
  state: DirectDebitMandateTabState;
  /** A new mandate (account change, lapsed mandate) awaits its signature while the signed one stays in force. */
  replacementInProgress: boolean;
  uniqueMandateReference: string | null;
  /** First and last 4 characters of the IBAN, as the API masks it: shown as received. */
  maskedIban: string | null;
  signedOn: string | null;
  signerName: string | null;
  signerRole: string | null;
  signaturePlace: string | null;
  lapsesOn: string | null;
  lastDebitOn: string | null;
  revokedOn: string | null;
  pdfAvailable: boolean;
  collectSuspended: boolean;
  pendingRequest: DirectDebitMandatePendingRequest | null;
  /** Last signer declared by the association, to prefill the form. */
  lastSignerName: string | null;
  lastSignerRole: string | null;
  creditorName: string;
  creditorIdentifier: string;
  /** Whether the revocation would be accepted: a mandate to revoke or cancel, nothing keeping a signed one in force. */
  revocable: boolean;
  /** What keeps the signed mandate in force; null without a signed mandate or when nothing does. */
  revocationBlockedBy: DirectDebitMandateRevocationBlocker | null;
  /**
   * The revoked mandate suspending the collection was revoked with the « Révoquer » button: neutral information
   * (Q4, 15/12) instead of the J3 alert, in the tab and on the Billing screen.
   */
  revokedByAssociation: boolean;
  /**
   * An invoice is « À régler par virement »: the J3 sentence on invoices is shown only then, and it selects the bank
   * details line of banner B4c (over `dueInvoicesDebitOn`).
   */
  invoicesToPayByTransfer: boolean;
  /**
   * Day (`yyyy-MM-dd`, Paris) since which a curator suspended the collection for non-payment (billing sprint part 2,
   * point 4): banner B4c in the tab and on the Billing screen, publication blocked; null when not suspended.
   * Independent of `state` and `collectSuspended`, which are about a revocation only.
   */
  nonPaymentSuspendedOn: string | null;
  /**
   * The single debit day (`yyyy-MM-dd`) announced for the invoices taken up on a new direct debit mandate and not paid,
   * while the suspension is in force: second line of banner B4c when no invoice is to pay by transfer. Null otherwise,
   * when none is announced yet or when their dates differ.
   */
  dueInvoicesDebitOn: string | null;
}

/** Body of `POST …/signature` and `POST …/replacement`. */
export interface DirectDebitMandateSignatureRequest {
  signerName: string;
  signerRole: string;
  signaturePlace: string;
  authorised: boolean;
}

/** Answer of the signature, replacement and resume requests: Qonto's signing page. */
export interface DirectDebitMandateSignatureResponse {
  signUrl: string;
}

/** Which request a signer form sends: a first signature (or after a revocation), or the replacement of the signed one. */
export const DirectDebitMandateSignatureKind = {
  SIGNATURE: 'SIGNATURE',
  REPLACEMENT: 'REPLACEMENT',
} as const;
export type DirectDebitMandateSignatureKind =
  typeof DirectDebitMandateSignatureKind[keyof typeof DirectDebitMandateSignatureKind];

/** A refused request: its HTTP status and `code`, either null when the API did not answer. */
export interface DirectDebitMandateFailure {
  status: number | null;
  code: string | null;
}
