/**
 * The association's Billing screen (« Facturation », billing sprint F8): its monthly invoices and the estimate of the
 * current month, read from `/api/association/billing` (`AssociationBillingDtos.kt` in the API). Amounts are euros,
 * dates `yyyy-MM-dd`, months `YYYY-MM`.
 */
import type { Page } from '@/types/payment';
import { SortDirection } from '@/types/donor-campaign';

/**
 * Where one invoice stands, as the association reads it (`BillingInvoiceDisplayStatus` in the API). API contract: never
 * rename a value; the French labels live in `dashboard.association.billing.status.*`.
 */
export const BillingInvoiceDisplayStatus = {
  /** « Prélèvement prévu le {date} ». */
  DEBIT_SCHEDULED: 'DEBIT_SCHEDULED',
  /** « Refusé, nouvelle tentative le {date} ». */
  REFUSED_RETRY: 'REFUSED_RETRY',
  /** « Remboursé par votre banque, nouvelle tentative le {date} ». */
  REFUNDED_RETRY: 'REFUNDED_RETRY',
  /** « Reporté au prélèvement du {date} ». */
  POSTPONED: 'POSTPONED',
  /** « Prélèvement envoyé le {date} ». */
  DEBIT_SENT: 'DEBIT_SENT',
  /** « Refusé »: the notice of the new presentation is still to be sent. */
  REFUSED: 'REFUSED',
  /** « Remboursé par votre banque »: the notice of the new presentation is still to be sent. */
  REFUNDED: 'REFUNDED',
  /** « À régler par virement »: the bank details come with the detail. */
  TO_PAY_BY_TRANSFER: 'TO_PAY_BY_TRANSFER',
  /** « Contestée »: nothing is debited before CommonLink answers. */
  CONTESTED: 'CONTESTED',
  /** « Réglée le {date} ». */
  SETTLED: 'SETTLED',
} as const;
export type BillingInvoiceDisplayStatus = typeof BillingInvoiceDisplayStatus[keyof typeof BillingInvoiceDisplayStatus];

/** Kind of an invoice line (`AssociationInvoiceLineKind` in the API). */
export const AssociationInvoiceLineKind = {
  /** Donations of the billed month. */
  MONTH: 'MONTH',
  /** Donations of an earlier month, collected after that month was billed. */
  LATE: 'LATE',
} as const;
export type AssociationInvoiceLineKind = typeof AssociationInvoiceLineKind[keyof typeof AssociationInvoiceLineKind];

/** Sortable columns of the invoice list: the `sort` query parameter, whitelisted by the API (anything else → 400). */
export const AssociationInvoiceSortKey = {
  /** Billed month (the API's default). */
  PERIOD: 'period',
  /** Amount including VAT. */
  AMOUNT: 'amount',
} as const;
export type AssociationInvoiceSortKey = typeof AssociationInvoiceSortKey[keyof typeof AssociationInvoiceSortKey];

/**
 * First direction of each column (its first click and its button's label): newest month / largest amount first. The
 * `direction` query parameter takes the shared {@link SortDirection} (`asc` | `desc`).
 */
export const defaultAssociationInvoiceSortDirection: Record<AssociationInvoiceSortKey, SortDirection> = {
  [AssociationInvoiceSortKey.PERIOD]: SortDirection.DESC,
  [AssociationInvoiceSortKey.AMOUNT]: SortDirection.DESC,
};

/** One row of `GET /invoices`. */
export interface AssociationInvoiceSummaryDto {
  id: string;
  /** Qonto invoice number; null in theory only (an invoice is listed once sent). */
  number: string | null;
  periodMonth: string;
  totalAmount: number;
  displayStatus: BillingInvoiceDisplayStatus;
  /** Date of the status (settlement or debit day); null for the statuses without one. */
  displayDate: string | null;
  pdfAvailable: boolean;
}

/** A page of `GET /invoices` (the API's `PageResponse`). */
export type AssociationInvoicesPage = Page<AssociationInvoiceSummaryDto>;

/** One donation billed by a line, or counted in the estimate. No donor data. */
export interface AssociationBilledDonationDto {
  date: string;
  campaignTitle: string;
  amount: number;
}

/** One line of an invoice, with the donations it bills. */
export interface AssociationInvoiceLineDto {
  kind: AssociationInvoiceLineKind;
  /** Month of the line's donations. */
  sourceMonth: string;
  /** Billed month of the invoice. */
  periodMonth: string;
  baseAmount: number;
  /** Amount excluding VAT: base × fee rate. */
  netAmount: number;
  donations: AssociationBilledDonationDto[];
}

/**
 * CommonLink's bank details: an invoice to pay by transfer (« Régler par virement »), or one postponed by e-mail 5
 * that may still be paid early by transfer until [deadline] (« Régler plus tôt par virement »).
 */
export interface AssociationInvoiceTransferDto {
  beneficiary: string;
  iban: string;
  bic: string;
  /** The invoice number, to put on the transfer. */
  reference: string | null;
  /** Early transfer only: last day (`yyyy-MM-dd`) before the postponed debit is created; null otherwise. */
  deadline?: string | null;
}

/** `GET /invoices/{id}`: the invoice with its lines and their donations. */
export interface AssociationInvoiceDetailDto {
  id: string;
  number: string | null;
  periodMonth: string;
  displayStatus: BillingInvoiceDisplayStatus;
  displayDate: string | null;
  pdfAvailable: boolean;
  /** Fee rate frozen on the invoice, e.g. 0.08. */
  feeRate: number;
  /** VAT rate frozen on the invoice, e.g. 0.2. */
  vatRate: number;
  baseAmount: number;
  netAmount: number;
  vatAmount: number;
  totalAmount: number;
  /** Lines in the API's order (late lines before the month line). */
  lines: AssociationInvoiceLineDto[];
  /** Present only when the status is TO_PAY_BY_TRANSFER (and the details are configured). */
  transfer: AssociationInvoiceTransferDto | null;
}

/** What the next pass of the 1st would bill now. */
export interface AssociationBillingEstimateDto {
  base: number;
  net: number;
  vat: number;
  total: number;
  donationCount: number;
  donations: AssociationBilledDonationDto[];
}

/** `GET /summary`: header of the Billing screen. */
export interface AssociationBillingSummaryDto {
  /** Null when no donation would be billed. */
  estimate: AssociationBillingEstimateDto | null;
  /** Current month (Europe/Paris). */
  period: string;
  /** The 1st of the next month. */
  nextInvoiceDate: string;
  /** The 15th of the next month when a direct debit mandate is in force for it; null otherwise. */
  nextDebitDate: string | null;
  hasInvoiceToPayByTransfer: boolean;
  /** Day (`yyyy-MM-dd`, Paris) since which the collection is suspended for non-payment (banner B4c); null otherwise. */
  nonPaymentSuspendedOn: string | null;
  /**
   * The single debit day (`yyyy-MM-dd`) announced for the invoices taken up on a new direct debit mandate and not paid,
   * while the suspension is in force: second line of banner B4c when no invoice is to pay by transfer. Null otherwise,
   * when none is announced yet or when their dates differ.
   */
  dueInvoicesDebitOn: string | null;
}

/** Query of `GET /invoices`. */
export interface AssociationInvoicesQuery {
  page?: number;
  size?: number;
  sort?: AssociationInvoiceSortKey;
  direction?: SortDirection;
}
