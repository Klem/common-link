import { describe, it, expect, vi, beforeEach } from 'vitest';
import { AxiosError, type AxiosResponse, type InternalAxiosRequestConfig } from 'axios';
import {
  createExport,
  createExportProfile,
  deleteExportProfile,
  downloadExportFile,
  getAccountingEntries,
  isExportProfileConflict,
  isNotFoundError,
  previewExport,
  problemCodeOf,
  saveDownloadedFile,
  updateExportProfile,
} from '../accounting';
import { downloadPaymentProof, savePaymentProof } from '../payment';
import { AccountingExportErrorCode, ExportOperationType, ExportPeriod } from '@/types/accounting';

const { mockGet, mockPost, mockPut, mockDelete } = vi.hoisted(() => ({
  mockGet: vi.fn(), mockPost: vi.fn(), mockPut: vi.fn(), mockDelete: vi.fn(),
}));
vi.mock('@/lib/api', () => ({ default: { get: mockGet, post: mockPost, put: mockPut, delete: mockDelete } }));

/** An axios error as the response interceptor rejects it. */
function axiosError(status: number, data: unknown): AxiosError {
  const config = { headers: {} } as InternalAxiosRequestConfig;
  const response = { status, data, headers: {}, config, statusText: '' } as AxiosResponse;
  return new AxiosError('failed', 'ERR_BAD_RESPONSE', config, null, response);
}

const quickExport = {
  format: 'basicompta',
  type: ExportOperationType.BOTH,
  period: ExportPeriod.SINCE,
  withProofs: false,
  baseline: true,
};

describe('accounting API', () => {
  beforeEach(() => {
    mockGet.mockReset();
    mockPost.mockReset();
    mockPut.mockReset();
    mockDelete.mockReset();
  });

  it('sends the custom format calls silently: the format editor explains every refusal itself', async () => {
    const request = { name: 'Cabinet Morel', fileType: 'CSV' as const, separator: ';' as const, columns: [] };
    mockPost.mockResolvedValue({ data: { id: 'p1' } });
    mockPut.mockResolvedValue({ data: { id: 'p1' } });
    mockDelete.mockResolvedValue({});

    await createExportProfile(request);
    await updateExportProfile({ id: 'p1', version: 7 }, request);
    await deleteExportProfile('p1');

    const url = '/api/association/accounting/export-profiles';
    expect(mockPost).toHaveBeenCalledWith(url, request, { silentErrors: true });
    // The PUT carries the version the format was read with (optimistic locking).
    expect(mockPut).toHaveBeenCalledWith(`${url}/p1`, { ...request, version: 7 }, { silentErrors: true });
    expect(mockDelete).toHaveBeenCalledWith(`${url}/p1`, { silentErrors: true });
  });

  it('sends the entries query without null or blank parameters', async () => {
    mockGet.mockResolvedValue({ data: { items: [], total: 0, counts: { ALL: 0, IN: 0, OUT: 0 } } });

    await getAccountingEntries({
      campaignId: null,
      from: '2026-11-01',
      to: '2026-11-30',
      type: 'ALL',
      q: '  ',
      sort: 'date',
      direction: 'desc',
      offset: 0,
      limit: 15,
    });

    expect(mockGet).toHaveBeenCalledWith('/api/association/accounting/entries', {
      params: { from: '2026-11-01', to: '2026-11-30', type: 'ALL', sort: 'date', direction: 'desc', offset: 0, limit: 15 },
    });
  });

  it('sends the entries query silently only when asked (format editor samples)', async () => {
    mockGet.mockResolvedValue({ data: { items: [], total: 0, counts: { ALL: 0, IN: 0, OUT: 0 } } });

    await getAccountingEntries({ type: 'IN', sort: 'date', direction: 'desc', offset: 0, limit: 2 }, { silentErrors: true });

    expect(mockGet).toHaveBeenCalledWith('/api/association/accounting/entries', {
      params: { type: 'IN', sort: 'date', direction: 'desc', offset: 0, limit: 2 },
      silentErrors: true,
    });
  });

  it('recognises a concurrent-edit conflict only by its 409 status and code', () => {
    expect(isExportProfileConflict(axiosError(409, { code: 'EXPORT_PROFILE_CONFLICT' }))).toBe(true);
    expect(isExportProfileConflict(axiosError(409, {}))).toBe(false);
    expect(isExportProfileConflict(axiosError(422, { code: 'EXPORT_PROFILE_CONFLICT' }))).toBe(false);
    expect(isExportProfileConflict(new Error('network'))).toBe(false);
  });

  it('tells a 404 apart from any other failure', () => {
    expect(isNotFoundError(axiosError(404, {}))).toBe(true);
    expect(isNotFoundError(axiosError(422, { code: 'X' }))).toBe(false);
    expect(isNotFoundError(new Error('network'))).toBe(false);
  });

  it('sends the preview settings as query parameters', async () => {
    mockGet.mockResolvedValue({ data: { count: 3, fileCount: 1 } });

    await expect(previewExport({ ...quickExport, campaignId: 'c1', from: null })).resolves.toEqual({
      count: 3,
      fileCount: 1,
    });
    expect(mockGet).toHaveBeenCalledWith('/api/association/accounting/exports/preview', {
      params: { format: 'basicompta', type: 'BOTH', period: 'SINCE', withProofs: false, baseline: true, campaignId: 'c1' },
      silentErrors: true,
    });
  });

  it('returns the export file with its name, id and operation count read from the headers', async () => {
    const blob = new Blob(['x']);
    mockPost.mockResolvedValue({
      data: blob,
      headers: {
        'content-disposition': "attachment; filename*=UTF-8''basicompta-2026-11.xlsx",
        'x-export-id': 'exp-1',
        'x-operation-count': '12',
      },
    });

    const file = await createExport(quickExport);

    expect(mockPost).toHaveBeenCalledWith('/api/association/accounting/exports', quickExport, { responseType: 'blob', silentErrors: true });
    expect(file).toEqual({ blob, fileName: 'basicompta-2026-11.xlsx', exportId: 'exp-1', operationCount: 12 });
  });

  it('reads the 422 code of an export refused with a blob body', async () => {
    const body = new Blob([JSON.stringify({ status: 422, code: 'EXPORT_NO_OPERATIONS' })], {
      type: 'application/problem+json',
    });
    mockPost.mockRejectedValue(axiosError(422, body));

    const error = await createExport(quickExport).catch((e: unknown) => e);

    expect(problemCodeOf(error)).toBe(AccountingExportErrorCode.NO_OPERATIONS);
  });

  it('has no code for an error without Problem Detail', () => {
    expect(problemCodeOf(new Error('network'))).toBeNull();
    expect(problemCodeOf(axiosError(404, new Blob(['not json'])))).toBeNull();
  });

  it('downloads a past export under the server name, or the fallback', async () => {
    mockGet.mockResolvedValue({ data: new Blob(['x']), headers: {} });

    const file = await downloadExportFile('exp-1', 'basicompta-2026-10.zip');

    expect(mockGet).toHaveBeenCalledWith('/api/association/accounting/exports/exp-1/file', { responseType: 'blob', silentErrors: true });
    expect(file.fileName).toBe('basicompta-2026-10.zip');
  });

  it('saves a downloaded file through an anchor', () => {
    const clicked: string[] = [];
    URL.createObjectURL = vi.fn(() => 'blob:x');
    URL.revokeObjectURL = vi.fn();
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      clicked.push(this.download);
    });

    saveDownloadedFile({ blob: new Blob(['x']), fileName: 'export.csv' });

    expect(clicked).toEqual(['export.csv']);
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:x');
  });
});

describe('payment proof API', () => {
  beforeEach(() => {
    mockGet.mockReset();
    mockPut.mockReset();
  });

  it('sends only the given proof parts as multipart form data', async () => {
    mockPut.mockResolvedValue({ data: { id: 'p1' } });
    const file = new File(['%PDF'], 'facture.pdf', { type: 'application/pdf' });

    await savePaymentProof('c1', 'p1', { date: '2026-11-02', reference: ' FAC-1 ', file });

    const [url, form, config] = mockPut.mock.calls[0] as [string, FormData, unknown];
    expect(url).toBe('/api/campaigns/c1/payments/p1/proof');
    // Silent: the proof dialog explains a 409 / 5xx itself, no global toast on top.
    expect(config).toEqual({ silentErrors: true });
    expect(form.get('date')).toBe('2026-11-02');
    expect(form.get('reference')).toBe('FAC-1');
    expect((form.get('file') as File).name).toBe('facture.pdf');
  });

  it('sends removeFile=true only when the stored file is removed', async () => {
    mockPut.mockResolvedValue({ data: { id: 'p1', proof: null } });

    await savePaymentProof('c1', 'p1', { date: '2026-11-02', reference: 'FAC-1', file: null, removeFile: true });
    await savePaymentProof('c1', 'p1', { date: '2026-11-02', reference: 'FAC-1', file: null, removeFile: false });

    const removing = mockPut.mock.calls[0][1] as FormData;
    expect(removing.get('removeFile')).toBe('true');
    expect(removing.get('file')).toBeNull();
    expect((mockPut.mock.calls[1][1] as FormData).has('removeFile')).toBe(false);
  });

  it('sends an empty form to delete the proof (date and reference cleared, no file)', async () => {
    mockPut.mockResolvedValue({ data: { id: 'p1', proof: null } });

    await savePaymentProof('c1', 'p1', { date: '', reference: '', file: null });

    const form = mockPut.mock.calls[0][1] as FormData;
    expect(Array.from(form.keys())).toEqual([]);
  });

  it('downloads the proof file under its server name', async () => {
    mockGet.mockResolvedValue({
      data: new Blob(['x']),
      headers: { 'content-disposition': 'attachment; filename="facture.pdf"' },
    });

    const file = await downloadPaymentProof('c1', 'p1', 'justificatif');

    expect(mockGet).toHaveBeenCalledWith('/api/campaigns/c1/payments/p1/proof/file', {
      responseType: 'blob',
      silentErrors: true,
    });
    expect(file.fileName).toBe('facture.pdf');
  });
});
