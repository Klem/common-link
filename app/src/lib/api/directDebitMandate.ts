import { isAxiosError } from 'axios';
import api from '@/lib/api';
import { fileNameFromDisposition } from '@/lib/api/association-documents';
import {
  DirectDebitMandateSignatureKind,
  type DirectDebitMandateFailure,
  type DirectDebitMandateSignatureRequest,
  type DirectDebitMandateSignatureResponse,
  type DirectDebitMandateStateDto,
} from '@/types/directDebitMandate';

const BASE = '/api/association/direct-debit-mandate';

/**
 * Every call is `silentErrors`: the tab shows its own message for each refusal (and the periodic re-read must not
 * toast an outage).
 */
const SILENT = { silentErrors: true } as const;

/**
 * State of the association's SEPA direct debit mandate (database only, never Qonto).
 * `GET /api/association/direct-debit-mandate`
 */
export const getDirectDebitMandateState = (): Promise<DirectDebitMandateStateDto> =>
  api.get<DirectDebitMandateStateDto>(BASE, SILENT).then((r) => r.data);

/**
 * Records the signer declaration and returns Qonto's signing page: a first signature (`POST …/signature`) or the
 * replacement of the signed mandate (`POST …/replacement`, account change or lapsed mandate).
 */
export const requestDirectDebitMandateSignature = (
  kind: DirectDebitMandateSignatureKind,
  request: DirectDebitMandateSignatureRequest,
): Promise<DirectDebitMandateSignatureResponse> =>
  api
    .post<DirectDebitMandateSignatureResponse>(
      kind === DirectDebitMandateSignatureKind.REPLACEMENT ? `${BASE}/replacement` : `${BASE}/signature`,
      request,
      SILENT,
    )
    .then((r) => r.data);

/**
 * "Reprendre la signature": the signing page of the mandate awaiting its signature. Never creates a mandate: 409
 * `SIGNATURE_LINK_EXPIRED` when Qonto no longer offers it.
 * `POST /api/association/direct-debit-mandate/signature/resume`
 */
export const resumeDirectDebitMandateSignature = (): Promise<DirectDebitMandateSignatureResponse> =>
  api.post<DirectDebitMandateSignatureResponse>(`${BASE}/signature/resume`, undefined, SILENT).then((r) => r.data);

/**
 * « Annuler cette demande » (Q6): cancels at Qonto the mandate awaiting its signature and returns the new state; the
 * signed mandate, if any, stays in force. 409 `NO_PENDING_REQUEST` when nothing awaits a signature any more.
 * `POST /api/association/direct-debit-mandate/signature/cancellation`
 */
export const cancelDirectDebitMandateRequest = (): Promise<DirectDebitMandateStateDto> =>
  api.post<DirectDebitMandateStateDto>(`${BASE}/signature/cancellation`, undefined, SILENT).then((r) => r.data);

/**
 * Revokes the mandate at Qonto (the one awaiting its signature, then the signed one) and returns the new state.
 * `POST /api/association/direct-debit-mandate/revocation`
 */
export const revokeDirectDebitMandate = (): Promise<DirectDebitMandateStateDto> =>
  api.post<DirectDebitMandateStateDto>(`${BASE}/revocation`, undefined, SILENT).then((r) => r.data);

/**
 * Downloads the stored PDF of the mandate shown in the tab, named by the API's `Content-Disposition`.
 * `GET /api/association/direct-debit-mandate/pdf`
 */
export const downloadDirectDebitMandatePdf = async (): Promise<void> => {
  const response = await api.get(`${BASE}/pdf`, { responseType: 'blob', ...SILENT });
  const disposition = String(response.headers?.['content-disposition'] ?? '');
  const fileName = fileNameFromDisposition(disposition) ?? 'mandat-de-prelevement.pdf';
  const url = URL.createObjectURL(response.data as Blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  a.click();
  URL.revokeObjectURL(url);
};

/** The status and `code` of a refused call; both null when the API did not answer (network error). */
export function directDebitMandateFailureOf(error: unknown): DirectDebitMandateFailure {
  if (!isAxiosError(error) || !error.response) return { status: null, code: null };
  const code = (error.response.data as { code?: unknown } | undefined)?.code;
  return { status: error.response.status, code: typeof code === 'string' ? code : null };
}
