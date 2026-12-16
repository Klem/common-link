import { describe, it, expect, vi, beforeEach } from 'vitest';
import { AxiosError, AxiosHeaders } from 'axios';
import {
  cancelDirectDebitMandateRequest,
  directDebitMandateFailureOf,
  downloadDirectDebitMandatePdf,
  getDirectDebitMandateState,
  requestDirectDebitMandateSignature,
  resumeDirectDebitMandateSignature,
  revokeDirectDebitMandate,
} from '../directDebitMandate';
import { DirectDebitMandateSignatureKind } from '@/types/directDebitMandate';

const { mockGet, mockPost } = vi.hoisted(() => ({ mockGet: vi.fn(), mockPost: vi.fn() }));
vi.mock('@/lib/api', () => ({ default: { get: mockGet, post: mockPost } }));

const BASE = '/api/association/direct-debit-mandate';
const SILENT = { silentErrors: true };
const declaration = { signerName: 'Marie Galante', signerRole: 'Trésorière', signaturePlace: 'Paris', authorised: true as const };

/** An Axios error carrying the API's answer, as the interceptor passes it on. */
function axiosError(status: number, data: unknown): AxiosError {
  const config = { headers: new AxiosHeaders() };
  return new AxiosError('refused', 'ERR_BAD_RESPONSE', config, null, { status, statusText: '', headers: {}, config, data });
}

beforeEach(() => {
  mockGet.mockReset();
  mockPost.mockReset();
});

describe('directDebitMandate API — routes, every call silent (the tab explains each refusal)', () => {
  it('reads the state', async () => {
    mockGet.mockResolvedValue({ data: { state: 'NONE' } });

    await expect(getDirectDebitMandateState()).resolves.toEqual({ state: 'NONE' });
    expect(mockGet).toHaveBeenCalledWith(BASE, SILENT);
  });

  it('sends a first signature to /signature and a replacement to /replacement', async () => {
    mockPost.mockResolvedValue({ data: { signUrl: 'https://qonto/sign' } });

    await expect(requestDirectDebitMandateSignature(DirectDebitMandateSignatureKind.SIGNATURE, declaration))
      .resolves.toEqual({ signUrl: 'https://qonto/sign' });
    await requestDirectDebitMandateSignature(DirectDebitMandateSignatureKind.REPLACEMENT, declaration);

    expect(mockPost).toHaveBeenNthCalledWith(1, `${BASE}/signature`, declaration, SILENT);
    expect(mockPost).toHaveBeenNthCalledWith(2, `${BASE}/replacement`, declaration, SILENT);
  });

  it('resumes the signature without a body', async () => {
    mockPost.mockResolvedValue({ data: { signUrl: 'https://qonto/sign' } });

    await resumeDirectDebitMandateSignature();

    expect(mockPost).toHaveBeenCalledWith(`${BASE}/signature/resume`, undefined, SILENT);
  });

  it('revokes and returns the new state', async () => {
    mockPost.mockResolvedValue({ data: { state: 'REVOKED' } });

    await expect(revokeDirectDebitMandate()).resolves.toEqual({ state: 'REVOKED' });
    expect(mockPost).toHaveBeenCalledWith(`${BASE}/revocation`, undefined, SILENT);
  });

  it('cancels the request awaiting its signature and returns the new state', async () => {
    mockPost.mockResolvedValue({ data: { state: 'NONE' } });

    await expect(cancelDirectDebitMandateRequest()).resolves.toEqual({ state: 'NONE' });
    expect(mockPost).toHaveBeenCalledWith(`${BASE}/signature/cancellation`, undefined, SILENT);
  });
});

describe('downloadDirectDebitMandatePdf', () => {
  let downloads: string[];

  beforeEach(() => {
    downloads = [];
    URL.createObjectURL = vi.fn(() => 'blob:x');
    URL.revokeObjectURL = vi.fn();
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      downloads.push(this.download);
    });
  });

  it('keeps the name sent by the API', async () => {
    mockGet.mockResolvedValue({
      data: new Blob(['%PDF'], { type: 'application/pdf' }),
      headers: { 'content-disposition': 'attachment; filename="mandat-RUM-4X7K.pdf"' },
    });

    await downloadDirectDebitMandatePdf();

    expect(mockGet).toHaveBeenCalledWith(`${BASE}/pdf`, { responseType: 'blob', silentErrors: true });
    expect(downloads).toEqual(['mandat-RUM-4X7K.pdf']);
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:x');
  });

  it('falls back to a generic name when the header is unreadable', async () => {
    mockGet.mockResolvedValue({ data: new Blob(['%PDF']), headers: {} });

    await downloadDirectDebitMandatePdf();

    expect(downloads).toEqual(['mandat-de-prelevement.pdf']);
  });
});

describe('directDebitMandateFailureOf', () => {
  it('reads the status and the code of the API', () => {
    expect(directDebitMandateFailureOf(axiosError(409, { code: 'SIGNATURE_LINK_EXPIRED' })))
      .toEqual({ status: 409, code: 'SIGNATURE_LINK_EXPIRED' });
  });

  it('keeps the status alone when the body has no code', () => {
    expect(directDebitMandateFailureOf(axiosError(409, { message: 'x' }))).toEqual({ status: 409, code: null });
    expect(directDebitMandateFailureOf(axiosError(502, { code: 42 }))).toEqual({ status: 502, code: null });
  });

  it('gives nothing when the API did not answer, or for a non-Axios error', () => {
    expect(directDebitMandateFailureOf(new AxiosError('Network Error'))).toEqual({ status: null, code: null });
    expect(directDebitMandateFailureOf(new Error('boom'))).toEqual({ status: null, code: null });
  });
});
