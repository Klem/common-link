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
  /** « Contestation en cours »: marks the invoice as contested. */
  CONTEST: 'contest',
  /** « Reprendre »: lifts the contestation. */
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
