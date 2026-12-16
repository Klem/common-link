import { describe, it, expect, vi, beforeEach } from 'vitest';
import { contestAdminInvoice, getAdminInvoices, resumeAdminInvoice } from '../adminBilling';

const { mockGet, mockPost } = vi.hoisted(() => ({ mockGet: vi.fn(), mockPost: vi.fn() }));
vi.mock('@/lib/api', () => ({ default: { get: mockGet, post: mockPost } }));

const BASE = '/api/admin/associations/assoc-1/billing/invoices';
const SILENT = { silentErrors: true };

beforeEach(() => {
  mockGet.mockReset();
  mockPost.mockReset();
});

describe('adminBilling API — routes, no body, every call silent (the card explains each failure)', () => {
  it('lists the invoices of the association', async () => {
    mockGet.mockResolvedValue({ data: [{ id: 'inv-1' }] });

    await expect(getAdminInvoices('assoc-1')).resolves.toEqual([{ id: 'inv-1' }]);
    expect(mockGet).toHaveBeenCalledWith(BASE, SILENT);
  });

  it('contests an invoice and returns the invoice with debitAlreadySent', async () => {
    const result = { invoice: { id: 'inv-1' }, debitAlreadySent: true };
    mockPost.mockResolvedValue({ data: result });

    await expect(contestAdminInvoice('assoc-1', 'inv-1')).resolves.toEqual(result);
    expect(mockPost).toHaveBeenCalledWith(`${BASE}/inv-1/contest`, null, SILENT);
  });

  it('lifts the contestation of an invoice and returns the invoice', async () => {
    mockPost.mockResolvedValue({ data: { id: 'inv-1' } });

    await expect(resumeAdminInvoice('assoc-1', 'inv-1')).resolves.toEqual({ id: 'inv-1' });
    expect(mockPost).toHaveBeenCalledWith(`${BASE}/inv-1/resume`, null, SILENT);
  });

  it('encodes the ids in the path', async () => {
    mockPost.mockResolvedValue({ data: {} });

    await contestAdminInvoice('a/b', 'c d');
    expect(mockPost).toHaveBeenCalledWith('/api/admin/associations/a%2Fb/billing/invoices/c%20d/contest', null, SILENT);
  });

  it('rejects with the API error (a 409 reaches the caller)', async () => {
    const conflict = { response: { status: 409, data: { code: 'BILLING_INVOICE_ALREADY_CONTESTED' } } };
    mockPost.mockRejectedValue(conflict);

    await expect(contestAdminInvoice('assoc-1', 'inv-1')).rejects.toBe(conflict);
  });
});
