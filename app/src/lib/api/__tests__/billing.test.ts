import { describe, it, expect, vi, beforeEach } from 'vitest';
import {
  downloadAssociationInvoicePdf,
  getAssociationBillingSummary,
  getAssociationInvoice,
  getAssociationInvoices,
} from '../billing';
import { AssociationInvoiceSortKey } from '@/types/billing';
import { SortDirection } from '@/types/donor-campaign';

const { mockGet } = vi.hoisted(() => ({ mockGet: vi.fn() }));
vi.mock('@/lib/api', () => ({ default: { get: mockGet } }));

const BASE = '/api/association/billing';
const SILENT = { silentErrors: true };

beforeEach(() => {
  mockGet.mockReset();
});

describe('billing API — routes and parameters, every call silent (the screen explains each failure)', () => {
  it('lists the invoices with the page, size, sort and direction asked', async () => {
    const page = { content: [], totalElements: 0, totalPages: 0, number: 1, size: 10, first: false, last: true };
    mockGet.mockResolvedValue({ data: page });

    await expect(getAssociationInvoices({
      page: 1, size: 10, sort: AssociationInvoiceSortKey.AMOUNT, direction: SortDirection.ASC,
    })).resolves.toEqual(page);

    expect(mockGet).toHaveBeenCalledWith(`${BASE}/invoices`, {
      params: { page: 1, size: 10, sort: 'amount', direction: 'asc' },
      silentErrors: true,
    });
  });

  it('defaults to the first page of 20', async () => {
    mockGet.mockResolvedValue({ data: {} });

    await getAssociationInvoices();

    expect(mockGet).toHaveBeenCalledWith(`${BASE}/invoices`, { params: { page: 0, size: 20 }, silentErrors: true });
  });

  it('reads one invoice', async () => {
    mockGet.mockResolvedValue({ data: { id: 'inv-1' } });

    await expect(getAssociationInvoice('inv-1')).resolves.toEqual({ id: 'inv-1' });
    expect(mockGet).toHaveBeenCalledWith(`${BASE}/invoices/inv-1`, SILENT);
  });

  it('reads the summary', async () => {
    mockGet.mockResolvedValue({ data: { period: '2027-03' } });

    await expect(getAssociationBillingSummary()).resolves.toEqual({ period: '2027-03' });
    expect(mockGet).toHaveBeenCalledWith(`${BASE}/summary`, SILENT);
  });
});

describe('downloadAssociationInvoicePdf', () => {
  let downloads: string[];

  beforeEach(() => {
    downloads = [];
    URL.createObjectURL = vi.fn(() => 'blob:x');
    URL.revokeObjectURL = vi.fn();
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      downloads.push(this.download);
    });
  });

  it('downloads the PDF under the name sent by the API', async () => {
    mockGet.mockResolvedValue({
      data: new Blob(['%PDF'], { type: 'application/pdf' }),
      headers: { 'content-disposition': 'attachment; filename="facture-F-2027-001.pdf"' },
    });

    await downloadAssociationInvoicePdf('inv-1', 'F-2027-001');

    expect(mockGet).toHaveBeenCalledWith(`${BASE}/invoices/inv-1/pdf`, { responseType: 'blob', silentErrors: true });
    expect(downloads).toEqual(['facture-F-2027-001.pdf']);
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:x');
  });

  it('falls back to the invoice number, then to a generic name, when the header is unreadable', async () => {
    mockGet.mockResolvedValue({ data: new Blob(['%PDF']), headers: {} });

    await downloadAssociationInvoicePdf('inv-1', 'F-2027-002');
    await downloadAssociationInvoicePdf('inv-2', null);

    expect(downloads).toEqual(['facture-F-2027-002.pdf', 'facture.pdf']);
  });

  it('rejects when the download fails (the caller tells the user)', async () => {
    mockGet.mockRejectedValue(new Error('404'));

    await expect(downloadAssociationInvoicePdf('inv-1', null)).rejects.toThrow('404');
    expect(downloads).toEqual([]);
  });
});
