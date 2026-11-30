import api from '@/lib/api';
import { fileNameFromDisposition } from '@/lib/api/association-documents';
import type { DownloadedFile } from '@/types/accounting';
import type { CreatePayoutRequest, Page, PayoutBlockingReason, PayoutDto, PayoutSummaryDto } from '@/types/payment';

const base = (campaignId: string) => `/api/campaigns/${campaignId}/payments`;

/**
 * Creates a new PENDING payout for a campaign.
 * Calls `POST /api/campaigns/{campaignId}/payments`. Silent: every caller toasts its own failure, and a
 * `409 FUNDS_NOT_AVAILABLE` is explained by the form (no generic conflict toast on top).
 */
export const createPayment = (
  campaignId: string,
  data: CreatePayoutRequest,
): Promise<PayoutDto> =>
  api.post<PayoutDto>(base(campaignId), data, { silentErrors: true }).then((r) => r.data);

/**
 * Transitions a PENDING payout to CONFIRMED and enqueues an on-chain job.
 * Calls `POST /api/campaigns/{campaignId}/payments/{payoutId}/confirm`. Silent, like {@link createPayment}.
 */
export const confirmPayment = (campaignId: string, payoutId: string): Promise<PayoutDto> =>
  api.post<PayoutDto>(`${base(campaignId)}/${payoutId}/confirm`, null, { silentErrors: true }).then((r) => r.data);

/**
 * Cancels a PENDING payout with no transfer in progress; its amount is no longer reserved.
 * Calls `POST /api/campaigns/{campaignId}/payments/{payoutId}/cancel` — 409 if a transfer is in
 * progress or the payout already left PENDING.
 */
export const cancelPayment = (campaignId: string, payoutId: string): Promise<PayoutDto> =>
  api.post<PayoutDto>(`${base(campaignId)}/${payoutId}/cancel`).then((r) => r.data);

/**
 * Returns a paginated list of payouts for a campaign, newest first.
 * Calls `GET /api/campaigns/{campaignId}/payments`.
 */
export const listPayments = (
  campaignId: string,
  page = 0,
  size = 20,
): Promise<Page<PayoutDto>> =>
  api
    .get<Page<PayoutDto>>(base(campaignId), { params: { page, size } })
    .then((r) => r.data);

/**
 * Returns aggregated KPIs for the Payments tab.
 * Calls `GET /api/campaigns/{campaignId}/payments/summary`.
 */
export const getPaymentSummary = (campaignId: string): Promise<PayoutSummaryDto> =>
  api.get<PayoutSummaryDto>(`${base(campaignId)}/summary`).then((r) => r.data);

/**
 * Returns the business rules currently preventing this amount/IBAN combination from being paid out.
 * Calls `GET /api/campaigns/{campaignId}/payments/blocking-reasons`.
 */
export const getBlockingReasons = (
  campaignId: string,
  payeeIbanId: string,
  amount: number,
  label: string,
): Promise<PayoutBlockingReason[]> =>
  api
    .get<{ reasons: PayoutBlockingReason[] }>(`${base(campaignId)}/blocking-reasons`, {
      params: { payeeIbanId, amount, label },
    })
    .then((r) => r.data.reasons);

/** Proof fields sent by {@link savePaymentProof}; every one is optional. */
export interface PaymentProofInput {
  /** Date printed on the proof (ISO `yyyy-MM-dd`); empty / absent clears it. */
  date?: string | null;
  /** Reference (≤ 100 characters); empty / absent clears it. */
  reference?: string | null;
  /** New file (PDF, JPEG or PNG, ≤ 10 MB); absent keeps the stored one. */
  file?: File | null;
  /** True drops the stored file (« Retirer le fichier »); never together with {@link file} (422). */
  removeFile?: boolean;
}

/**
 * Creates, replaces or deletes the proof (« justificatif ») of a payout, whatever its status, PUT semantics: date and
 * reference are always overwritten (absent clears them), a new file replaces the stored one, no file keeps it unless
 * `removeFile` drops it, and the proof is deleted when nothing is left. `removeFile=true` is sent only when set.
 * Client-side checks (type, 10 MB, reference length, no removal with a new file) are the caller's; the backend
 * re-validates: 422 (reference too long, file type / size / bytes, removal with a new file), 413 (request over the
 * multipart limit), 400 (unreadable date), 404. Silent (no global 409 / 5xx toast): the proof dialog explains every
 * refusal itself, and the issuance form reports a proof it could not store after issuing the payment.
 * Calls `PUT /api/campaigns/{campaignId}/payments/{payoutId}/proof` as multipart form data.
 *
 * @return the payout with its `proof` (null once deleted).
 */
export const savePaymentProof = (
  campaignId: string,
  payoutId: string,
  input: PaymentProofInput,
): Promise<PayoutDto> => {
  const form = new FormData();
  if (input.date) form.append('date', input.date);
  if (input.reference && input.reference.trim()) form.append('reference', input.reference.trim());
  if (input.file) form.append('file', input.file);
  if (input.removeFile) form.append('removeFile', 'true');
  return api.put<PayoutDto>(`${base(campaignId)}/${payoutId}/proof`, form, { silentErrors: true }).then((r) => r.data);
};

/**
 * Downloads the proof file of a payout under its original name (404 when it has none). Silent (no global 5xx
 * toast): the proof dialog explains a failed download itself.
 * Calls `GET /api/campaigns/{campaignId}/payments/{payoutId}/proof/file`.
 *
 * @param fallbackName file name used when the response carries none (e.g. the proof's `fileName`).
 */
export async function downloadPaymentProof(
  campaignId: string,
  payoutId: string,
  fallbackName: string,
): Promise<DownloadedFile> {
  const response = await api.get<Blob>(`${base(campaignId)}/${payoutId}/proof/file`, {
    responseType: 'blob',
    silentErrors: true,
  });
  const disposition = String(response.headers?.['content-disposition'] ?? '');
  return { blob: response.data, fileName: fileNameFromDisposition(disposition) ?? fallbackName };
}
