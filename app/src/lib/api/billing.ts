import api from '@/lib/api';
import { fileNameFromDisposition } from '@/lib/api/association-documents';
import type {
  AssociationBillingSummaryDto,
  AssociationInvoiceDetailDto,
  AssociationInvoicesPage,
  AssociationInvoicesQuery,
} from '@/types/billing';

const BASE = '/api/association/billing';

/** Every call is `silentErrors`: the Billing screen shows its own message for each failure. */
const SILENT = { silentErrors: true } as const;

/**
 * One page of the association's invoices, sorted by the API on the whole set before paging (`sort` = period | amount,
 * `direction` = asc | desc; anything else → 400).
 * `GET /api/association/billing/invoices`
 */
export const getAssociationInvoices = (query: AssociationInvoicesQuery = {}): Promise<AssociationInvoicesPage> =>
  api
    .get<AssociationInvoicesPage>(`${BASE}/invoices`, { params: { page: 0, size: 20, ...query }, ...SILENT })
    .then((r) => r.data);

/**
 * One invoice with its lines, their donations and, when it is to pay by transfer, CommonLink's bank details.
 * `GET /api/association/billing/invoices/{id}`
 */
export const getAssociationInvoice = (invoiceId: string): Promise<AssociationInvoiceDetailDto> =>
  api.get<AssociationInvoiceDetailDto>(`${BASE}/invoices/${encodeURIComponent(invoiceId)}`, SILENT).then((r) => r.data);

/**
 * Header of the Billing screen: estimate of the current month, next invoice and debit dates, transfer flag.
 * `GET /api/association/billing/summary`
 */
export const getAssociationBillingSummary = (): Promise<AssociationBillingSummaryDto> =>
  api.get<AssociationBillingSummaryDto>(`${BASE}/summary`, SILENT).then((r) => r.data);

/**
 * Downloads the stored PDF of one invoice, named by the API's `Content-Disposition` (`facture-<number>.pdf`), else
 * after [number]. Rejects on failure: the caller tells the user.
 * `GET /api/association/billing/invoices/{id}/pdf`
 */
export const downloadAssociationInvoicePdf = async (invoiceId: string, number: string | null): Promise<void> => {
  const response = await api.get(`${BASE}/invoices/${encodeURIComponent(invoiceId)}/pdf`, {
    responseType: 'blob',
    ...SILENT,
  });
  const disposition = String(response.headers?.['content-disposition'] ?? '');
  const fileName = fileNameFromDisposition(disposition) ?? (number ? `facture-${number}.pdf` : 'facture.pdf');
  const url = URL.createObjectURL(response.data as Blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  a.click();
  URL.revokeObjectURL(url);
};
