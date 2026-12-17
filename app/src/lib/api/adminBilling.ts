import api from '@/lib/api';
import type {
  AdminBillingContestResultDto,
  AdminBillingInvoiceDto,
  AdminBillingSuspensionDto,
} from '@/types/adminBilling';

/** Base of the curator's invoice routes of one association. */
const base = (associationId: string) =>
  `/api/admin/associations/${encodeURIComponent(associationId)}/billing/invoices`;

/**
 * Every call is `silentErrors`: the « Factures CommonLink » card explains each failure itself (the global 409 toast,
 * « Cette ressource existe déjà », would be wrong here).
 */
const SILENT = { silentErrors: true } as const;

/**
 * The association's invoices, most recent month first, each with its last debit.
 * `GET /api/admin/associations/{associationId}/billing/invoices` (CURATOR, ADMIN; 404 for an unknown association)
 */
export const getAdminInvoices = (associationId: string): Promise<AdminBillingInvoiceDto[]> =>
  api.get<AdminBillingInvoiceDto[]>(base(associationId), SILENT).then((r) => r.data);

/**
 * Contests the invoice: nothing more is debited, reminded nor announced for it until the contestation is lifted.
 * `POST …/invoices/{invoiceId}/contest` with `{ messageSentOn }` (day the association sent its message, `yyyy-MM-dd`) →
 * the invoice and `debitAlreadySent`. 422 when `messageSentOn` is missing, or after today in Paris (code
 * `BILLING_CONTEST_MESSAGE_IN_FUTURE`); 409 `BILLING_INVOICE_NOT_CONTESTABLE` (not sent yet, or paid) or
 * `BILLING_INVOICE_ALREADY_CONTESTED`.
 */
export const contestAdminInvoice = (
  associationId: string,
  invoiceId: string,
  messageSentOn: string,
): Promise<AdminBillingContestResultDto> =>
  api
    .post<AdminBillingContestResultDto>(
      `${base(associationId)}/${encodeURIComponent(invoiceId)}/contest`,
      { messageSentOn },
      SILENT,
    )
    .then((r) => r.data);

/**
 * Lifts the contestation: the debit pass takes the invoice back where it was, or presents it again if too late.
 * `POST …/invoices/{invoiceId}/resume` with `{ answer }` (answer given to the association, at most 500 characters) →
 * the invoice as it now stands. 422 for a blank or too long answer; 409 `BILLING_INVOICE_NOT_CONTESTED`.
 */
export const resumeAdminInvoice = (associationId: string, invoiceId: string, answer: string): Promise<AdminBillingInvoiceDto> =>
  api
    .post<AdminBillingInvoiceDto>(`${base(associationId)}/${encodeURIComponent(invoiceId)}/resume`, { answer }, SILENT)
    .then((r) => r.data);

/** The suspension route of one association (billing sprint part 2, point 4). */
const suspensionUrl = (associationId: string) =>
  `/api/admin/associations/${encodeURIComponent(associationId)}/billing/suspension`;

/**
 * The association's suspension for non-payment: in force or not, and whether an invoice is « À régler par virement ».
 * `GET /api/admin/associations/{associationId}/billing/suspension` (CURATOR, ADMIN; 404 for an unknown association)
 */
export const getAdminSuspension = (associationId: string): Promise<AdminBillingSuspensionDto> =>
  api.get<AdminBillingSuspensionDto>(suspensionUrl(associationId), SILENT).then((r) => r.data);

/**
 * Suspends the association's collection for non-payment. `POST …/billing/suspension` with
 * `{ reason, formalNoticeSentOn }` (day the formal notice was sent, `yyyy-MM-dd`) → the state. 422 for a blank or too
 * long reason, a missing notice day, a notice after today in Paris (code `BILLING_FORMAL_NOTICE_IN_FUTURE`) or sent
 * less than 15 days ago (code `BILLING_FORMAL_NOTICE_TOO_RECENT`); 409 `BILLING_NOTHING_TO_PAY_BY_TRANSFER` or
 * `BILLING_ALREADY_SUSPENDED`.
 */
export const suspendAdminAssociation = (
  associationId: string,
  reason: string,
  formalNoticeSentOn: string,
): Promise<AdminBillingSuspensionDto> =>
  api.post<AdminBillingSuspensionDto>(suspensionUrl(associationId), { reason, formalNoticeSentOn }, SILENT).then((r) => r.data);

/**
 * Lifts the suspension by hand. `DELETE …/billing/suspension` with `{ reason }` → the state. 422 for a blank or too
 * long reason; 409 `BILLING_NOT_SUSPENDED`.
 */
export const liftAdminSuspension = (associationId: string, reason: string): Promise<AdminBillingSuspensionDto> =>
  api.delete<AdminBillingSuspensionDto>(suspensionUrl(associationId), { ...SILENT, data: { reason } }).then((r) => r.data);
