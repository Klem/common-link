/**
 * Curator view of an association's monthly invoices and their contestation (billing sprint F6, point 3 of part 2), read
 * from `/api/admin/associations/{associationId}/billing/invoices` (`AdminBillingInvoiceDtos.kt` in the API). Amounts are
 * euros, days `yyyy-MM-dd`, months `YYYY-MM`, instants ISO-8601.
 */
import { SortDirection } from '@/types/donor-campaign';

/**
 * Internal status of an invoice (`BillingInvoiceStatus` in the API). API contract: never rename a value; the French
 * labels live in `curator.dossier.billing.status.*`.
 */
export const AdminBillingInvoiceStatus = {
  /** Calculated by the pass of the 1st, not issued at Qonto yet. */
  CALCULATED: 'CALCULATED',
  /** Being created at Qonto. */
  ISSUING: 'ISSUING',
  /** Created at Qonto, not sent yet. */
  ISSUED: 'ISSUED',
  /** Our e-mail left; waiting for its debit (or its transfer). */
  SENT: 'SENT',
  /** A debit of the invoice exists and is followed until settled or failed. */
  DEBITING: 'DEBITING',
  /** Presented again; the notice of that presentation is still to be sent. */
  NOTICE_DUE: 'NOTICE_DUE',
  /** « À régler par virement »: the reason is in `transferReason`. */
  TRANSFER_DUE: 'TRANSFER_DUE',
  /** Paid. */
  PAID: 'PAID',
  /** Handled by hand: the reason is in `settlementProblem`. */
  SETTLEMENT_FAILED: 'SETTLEMENT_FAILED',
  /** Not usable at Qonto, never sent nor debited. */
  BLOCKED: 'BLOCKED',
} as const;
export type AdminBillingInvoiceStatus = typeof AdminBillingInvoiceStatus[keyof typeof AdminBillingInvoiceStatus];

/**
 * Statuses of an invoice due from the association, hence contestable: mirror of `BillingContestStore.CONTESTABLE` in the
 * API (anything else → 409 `BILLING_INVOICE_NOT_CONTESTABLE`).
 */
export const CONTESTABLE_INVOICE_STATUSES: ReadonlySet<AdminBillingInvoiceStatus> = new Set([
  AdminBillingInvoiceStatus.SENT,
  AdminBillingInvoiceStatus.DEBITING,
  AdminBillingInvoiceStatus.NOTICE_DUE,
  AdminBillingInvoiceStatus.TRANSFER_DUE,
  AdminBillingInvoiceStatus.SETTLEMENT_FAILED,
]);

/** The action a row offers the curator (value = i18n key under `curator.dossier.billing.action`). */
export const AdminInvoiceAction = {
  /** « Contestation en cours »: marks the invoice as contested, with the day the association sent its message. */
  CONTEST: 'contest',
  /** « Reprendre »: lifts the contestation, with the answer given to the association. */
  RESUME: 'resume',
} as const;
export type AdminInvoiceAction = typeof AdminInvoiceAction[keyof typeof AdminInvoiceAction];

/** Why an invoice is to pay by transfer (`BillingInvoiceTransferReason` in the API). */
export const AdminBillingTransferReason = {
  POSTPONEMENT_FAILED: 'POSTPONEMENT_FAILED',
  REFUND_WITHOUT_MANDATE: 'REFUND_WITHOUT_MANDATE',
  MANDATE_REVOKED: 'MANDATE_REVOKED',
  NO_MANDATE_IN_FORCE: 'NO_MANDATE_IN_FORCE',
} as const;
export type AdminBillingTransferReason = typeof AdminBillingTransferReason[keyof typeof AdminBillingTransferReason];

/** Why an invoice is handled by hand (`BillingInvoiceSettlementProblem` in the API). */
export const AdminBillingSettlementProblem = {
  NO_MANDATE_IN_FORCE: 'NO_MANDATE_IN_FORCE',
  MANDATE_REPLACED: 'MANDATE_REPLACED',
  QONTO_INVOICE_NOT_PAYABLE: 'QONTO_INVOICE_NOT_PAYABLE',
  DEBIT_REVERSED: 'DEBIT_REVERSED',
} as const;
export type AdminBillingSettlementProblem = typeof AdminBillingSettlementProblem[keyof typeof AdminBillingSettlementProblem];

/** How the settlement under way was announced to the association (`BillingInvoiceSettlement` in the API). */
export const AdminBillingSettlement = {
  DIRECT_DEBIT: 'DIRECT_DEBIT',
  TRANSFER: 'TRANSFER',
} as const;
export type AdminBillingSettlement = typeof AdminBillingSettlement[keyof typeof AdminBillingSettlement];

/** Status of the last debit of an invoice (`BillingDebitStatus` in the API). */
export const AdminBillingDebitStatus = {
  REQUESTED: 'REQUESTED',
  SCHEDULED: 'SCHEDULED',
  COLLECTED: 'COLLECTED',
  SETTLED: 'SETTLED',
  FAILED: 'FAILED',
  REVERSED: 'REVERSED',
  REFUSED: 'REFUSED',
  CANCELED: 'CANCELED',
} as const;
export type AdminBillingDebitStatus = typeof AdminBillingDebitStatus[keyof typeof AdminBillingDebitStatus];

/** One invoice of `GET …/billing/invoices`, and the invoice returned by `POST …/resume` (`AdminBillingInvoiceDto`). */
export interface AdminBillingInvoiceDto {
  id: string;
  /** Qonto invoice number, null before issue. */
  number: string | null;
  /** Month of the donations billed, `YYYY-MM`. */
  periodMonth: string;
  /** Amount including VAT. */
  totalAmount: number;
  status: AdminBillingInvoiceStatus;
  /** Set when the status is SETTLEMENT_FAILED. */
  settlementProblem: AdminBillingSettlementProblem | null;
  /** Set when the status is TRANSFER_DUE. */
  transferReason: AdminBillingTransferReason | null;
  /** Presentation of the debit under way: 1 (invoice e-mail), 2 (new presentation), 3 (postponement). */
  presentation: number;
  announcedSettlement: AdminBillingSettlement | null;
  /** Day announced to the association for the settlement under way, `yyyy-MM-dd`. */
  announcedSettlementDate: string | null;
  paidAt: string | null;
  /** When a curator contested it; null when not contested. */
  contestedAt: string | null;
  lastDebitStatus: AdminBillingDebitStatus | null;
  lastDebitCollectionDate: string | null;
  /** The association reads « À régler par virement » for it (`BillingInvoiceDisplay.isToPayByTransfer`; contested: false). */
  toPayByTransfer: boolean;
  /** Since when it is « À régler par virement » (instant); null when it is not, or when not recorded (before V124). */
  toPayByTransferSince: string | null;
  /** Its contestations, oldest first, the one in force (not lifted) included; never erased. */
  contests: AdminBillingContestDto[];
}

/**
 * One contestation of an invoice (`AdminBillingContestDto`), kept after its lifting (article 36 of the terms: the
 * association's message is acknowledged within 10 working days and answered within 2 months of its sending).
 */
export interface AdminBillingContestDto {
  /** Day the association sent its message, `yyyy-MM-dd`, entered by the curator: the article 36 delays start there. */
  messageSentOn: string;
  /** When the curator recorded the contestation (instant). */
  contestedAt: string;
  /** E-mail of that curator; null when unknown. */
  contestedByEmail: string | null;
  /** When the contestation was lifted (« Reprendre »), instant; null while it is in force. */
  liftedAt: string | null;
  /** E-mail of the curator who lifted it; null while in force or when unknown. */
  liftedByEmail: string | null;
  /** Answer given to the association, entered at the lifting; null while in force. */
  answer: string | null;
  /** Last day to acknowledge receipt: `messageSentOn` + 10 working days (Monday to Saturday, public holidays excluded). */
  acknowledgeBy: string;
  /** Last day to answer: `messageSentOn` + 2 months. */
  answerBy: string;
}

/**
 * Maximum length of the answer given to the association when a contestation is lifted, after trim (mirror of
 * `BillingContestService.ANSWER_MAX_LENGTH`; blank or longer → 422).
 */
export const BILLING_CONTEST_ANSWER_MAX_LENGTH = 500;

/**
 * Minimum number of days between the formal notice sent to the association and its suspension for non-payment (mirror
 * of `BillingSuspensionService.FORMAL_NOTICE_MIN_DAYS`): a notice of 01/03 allows a suspension from 16/03.
 */
export const BILLING_FORMAL_NOTICE_MIN_DAYS = 15;

/** Codes of the 422 refusals of the suspension and contestation routes the card explains in words. */
export const AdminBillingErrorCode = {
  /** `formalNoticeSentOn` is after today (Paris). */
  FORMAL_NOTICE_IN_FUTURE: 'BILLING_FORMAL_NOTICE_IN_FUTURE',
  /** `formalNoticeSentOn` is less than {@link BILLING_FORMAL_NOTICE_MIN_DAYS} days ago. */
  FORMAL_NOTICE_TOO_RECENT: 'BILLING_FORMAL_NOTICE_TOO_RECENT',
  /** `messageSentOn` of a contestation is after today (Paris). */
  CONTEST_MESSAGE_IN_FUTURE: 'BILLING_CONTEST_MESSAGE_IN_FUTURE',
} as const;
export type AdminBillingErrorCode = typeof AdminBillingErrorCode[keyof typeof AdminBillingErrorCode];

/** Error of a day field of the card (value = i18n key suffix, see the card). */
export const AdminBillingDayError = {
  REQUIRED: 'Required',
  IN_FUTURE: 'InFuture',
  TOO_RECENT: 'TooRecent',
} as const;
export type AdminBillingDayError = typeof AdminBillingDayError[keyof typeof AdminBillingDayError];

/**
 * Day [days] days after [day], both `yyyy-MM-dd` (calendar arithmetic in UTC, so no daylight-saving shift).
 *
 * @param day ISO day.
 * @param days number of days to add (may be negative).
 */
export function addDaysToDay(day: string, days: number): string {
  const [y, m, d] = day.split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, d + days)).toISOString().slice(0, 10);
}

/**
 * First day a suspension is allowed after a formal notice sent on [formalNoticeSentOn]: that day +
 * {@link BILLING_FORMAL_NOTICE_MIN_DAYS}.
 */
export function firstSuspensionDay(formalNoticeSentOn: string): string {
  return addDaysToDay(formalNoticeSentOn, BILLING_FORMAL_NOTICE_MIN_DAYS);
}

/**
 * Check of « Préavis envoyé le », mirror of `BillingSuspensionService` (rule 8): required, not after [today], and
 * `formalNoticeSentOn + 15 days <= today`.
 *
 * @param formalNoticeSentOn value of the date field, `yyyy-MM-dd` or empty.
 * @param today Europe/Paris day (`parisToday`).
 * @returns the error, or null when the server would accept it.
 */
export function formalNoticeErrorOf(formalNoticeSentOn: string, today: string): AdminBillingDayError | null {
  if (!formalNoticeSentOn) return AdminBillingDayError.REQUIRED;
  if (formalNoticeSentOn > today) return AdminBillingDayError.IN_FUTURE;
  if (firstSuspensionDay(formalNoticeSentOn) > today) return AdminBillingDayError.TOO_RECENT;
  return null;
}

/**
 * Check of « Message de l'association envoyé le », mirror of `BillingContestService` (rule 8): required, not after
 * [today].
 *
 * @param messageSentOn value of the date field, `yyyy-MM-dd` or empty.
 * @param today Europe/Paris day (`parisToday`).
 */
export function contestMessageSentOnErrorOf(messageSentOn: string, today: string): AdminBillingDayError | null {
  if (!messageSentOn) return AdminBillingDayError.REQUIRED;
  if (messageSentOn > today) return AdminBillingDayError.IN_FUTURE;
  return null;
}

/**
 * Maximum length of a curator's reason to suspend or lift a suspension for non-payment, after trim (mirror of
 * `BillingSuspensionService.REASON_MAX_LENGTH`; longer → 422).
 */
export const BILLING_SUSPENSION_REASON_MAX_LENGTH = 500;

/**
 * Suspension for non-payment of an association (billing sprint part 2, point 4), `GET`, `POST` and `DELETE
 * /api/admin/associations/{associationId}/billing/suspension` (`AdminBillingSuspensionDto`).
 */
export interface AdminBillingSuspensionDto {
  /** The collection is suspended for non-payment. */
  suspended: boolean;
  /** When the suspension in force was decided (instant); null when not suspended. */
  suspendedAt: string | null;
  /** E-mail of the curator who decided it; null when not suspended or unknown. */
  suspendedByEmail: string | null;
  /** The curator's reason; null when not suspended. */
  reason: string | null;
  /** Day the formal notice was sent to the association (`yyyy-MM-dd`, entered at the suspension); null when not suspended. */
  formalNoticeSentOn: string | null;
  /** An invoice is « À régler par virement »: the condition of a suspension (409 otherwise). */
  hasInvoiceToPayByTransfer: boolean;
}

/** The suspension action the card offers (value = i18n key under `curator.dossier.billing.suspension`). */
export const AdminSuspensionAction = {
  /** « Suspendre pour impayé ». */
  SUSPEND: 'suspend',
  /** « Lever la suspension ». */
  LIFT: 'lift',
} as const;
export type AdminSuspensionAction = typeof AdminSuspensionAction[keyof typeof AdminSuspensionAction];

/**
 * The suspension action of [suspension], mirror of `BillingSuspensionStore` in the API: suspended → lift it; not
 * suspended and an invoice « À régler par virement » → suspend; otherwise none (409 `BILLING_NOTHING_TO_PAY_BY_TRANSFER`).
 */
export function adminSuspensionActionOf(suspension: AdminBillingSuspensionDto): AdminSuspensionAction | null {
  if (suspension.suspended) return AdminSuspensionAction.LIFT;
  if (suspension.hasInvoiceToPayByTransfer) return AdminSuspensionAction.SUSPEND;
  return null;
}

/**
 * The action of [invoice], mirror of `BillingContestStore` in the API: contested → lift it (`lift` checks nothing else,
 * a contested invoice paid meanwhile included); not contested and due from the association
 * ({@link CONTESTABLE_INVOICE_STATUSES}) → contest it; otherwise none.
 */
export function adminInvoiceActionOf(invoice: AdminBillingInvoiceDto): AdminInvoiceAction | null {
  if (invoice.contestedAt !== null) return AdminInvoiceAction.RESUME;
  if (CONTESTABLE_INVOICE_STATUSES.has(invoice.status)) return AdminInvoiceAction.CONTEST;
  return null;
}

/** `POST …/contest` (`BillingContestResultDto`). */
export interface AdminBillingContestResultDto {
  invoice: AdminBillingInvoiceDto;
  /** Its last debit already left for the bank: it can no longer be stopped (transfer back by hand if founded). */
  debitAlreadySent: boolean;
}

/** Sortable columns of the curator's invoice list, sorted client-side (the API returns the whole list). */
export const AdminInvoiceSortKey = {
  /** Billed month (the API's order, newest first). */
  PERIOD: 'period',
  /** Amount including VAT. */
  AMOUNT: 'amount',
} as const;
export type AdminInvoiceSortKey = typeof AdminInvoiceSortKey[keyof typeof AdminInvoiceSortKey];

/** First direction of each column (its first click and its button's label): newest month / largest amount first. */
export const defaultAdminInvoiceSortDirection: Record<AdminInvoiceSortKey, SortDirection> = {
  [AdminInvoiceSortKey.PERIOD]: SortDirection.DESC,
  [AdminInvoiceSortKey.AMOUNT]: SortDirection.DESC,
};
