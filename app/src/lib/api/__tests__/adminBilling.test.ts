import { describe, it, expect, vi, beforeEach } from 'vitest';
import {
  contestAdminInvoice,
  getAdminInvoices,
  liftAdminSuspension,
  resumeAdminInvoice,
  suspendAdminAssociation,
} from '../adminBilling';

const { mockGet, mockPost, mockDelete } = vi.hoisted(() => ({ mockGet: vi.fn(), mockPost: vi.fn(), mockDelete: vi.fn() }));
vi.mock('@/lib/api', () => ({ default: { get: mockGet, post: mockPost, delete: mockDelete } }));

const BASE = '/api/admin/associations/assoc-1/billing/invoices';
const SUSPENSION = '/api/admin/associations/assoc-1/billing/suspension';
const SILENT = { silentErrors: true };

beforeEach(() => {
  mockGet.mockReset();
  mockPost.mockReset();
  mockDelete.mockReset();
});

describe('adminBilling API — routes, bodies, every call silent (the card explains each failure)', () => {
  it('lists the invoices of the association', async () => {
    mockGet.mockResolvedValue({ data: [{ id: 'inv-1' }] });

    await expect(getAdminInvoices('assoc-1')).resolves.toEqual([{ id: 'inv-1' }]);
    expect(mockGet).toHaveBeenCalledWith(BASE, SILENT);
  });

  it('contests an invoice with the day the message was received, and returns the invoice with debitAlreadySent', async () => {
    const result = { invoice: { id: 'inv-1' }, debitAlreadySent: true };
    mockPost.mockResolvedValue({ data: result });

    await expect(contestAdminInvoice('assoc-1', 'inv-1', '2027-01-10')).resolves.toEqual(result);
    expect(mockPost).toHaveBeenCalledWith(`${BASE}/inv-1/contest`, { messageSentOn: '2027-01-10' }, SILENT);
  });

  it('lifts the contestation of an invoice with the answer given, and returns the invoice', async () => {
    mockPost.mockResolvedValue({ data: { id: 'inv-1' } });

    await expect(resumeAdminInvoice('assoc-1', 'inv-1', 'Erreur reconnue')).resolves.toEqual({ id: 'inv-1' });
    expect(mockPost).toHaveBeenCalledWith(`${BASE}/inv-1/resume`, { answer: 'Erreur reconnue' }, SILENT);
  });

  it('encodes the ids in the path', async () => {
    mockPost.mockResolvedValue({ data: {} });

    await contestAdminInvoice('a/b', 'c d', '2027-01-10');
    expect(mockPost).toHaveBeenCalledWith(
      '/api/admin/associations/a%2Fb/billing/invoices/c%20d/contest', { messageSentOn: '2027-01-10' }, SILENT,
    );
  });

  it('rejects with the API error (a 409 reaches the caller)', async () => {
    const conflict = { response: { status: 409, data: { code: 'BILLING_INVOICE_ALREADY_CONTESTED' } } };
    mockPost.mockRejectedValue(conflict);

    await expect(contestAdminInvoice('assoc-1', 'inv-1', '2027-01-10')).rejects.toBe(conflict);
  });

  it('suspends with the reason and the day the formal notice was sent', async () => {
    mockPost.mockResolvedValue({ data: { suspended: true } });

    await expect(suspendAdminAssociation('assoc-1', 'Relance', '2027-01-20')).resolves.toEqual({ suspended: true });
    expect(mockPost).toHaveBeenCalledWith(SUSPENSION, { reason: 'Relance', formalNoticeSentOn: '2027-01-20' }, SILENT);
  });

  it('lifts the suspension with the reason only', async () => {
    mockDelete.mockResolvedValue({ data: { suspended: false } });

    await expect(liftAdminSuspension('assoc-1', 'Échéancier')).resolves.toEqual({ suspended: false });
    expect(mockDelete).toHaveBeenCalledWith(SUSPENSION, { ...SILENT, data: { reason: 'Échéancier' } });
  });
});
