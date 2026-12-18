import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { useAdminInvoices } from '../useAdminInvoices';
import { getAdminInvoices } from '@/lib/api/adminBilling';
import type { AdminBillingInvoiceDto } from '@/types/adminBilling';

vi.mock('@/lib/api/adminBilling', () => ({ getAdminInvoices: vi.fn() }));

const mockedGet = vi.mocked(getAdminInvoices);
const invoice = { id: 'inv-1' } as AdminBillingInvoiceDto;

describe('useAdminInvoices', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('reads the list of the association on mount', async () => {
    mockedGet.mockResolvedValue([invoice]);
    const { result } = renderHook(() => useAdminInvoices('assoc-1'));

    expect(result.current.isLoading).toBe(true);
    expect(result.current.invoices).toBeNull();
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.invoices).toEqual([invoice]);
    expect(result.current.loadFailed).toBe(false);
    expect(mockedGet).toHaveBeenCalledWith('assoc-1');
  });

  it('flags a failed load', async () => {
    mockedGet.mockRejectedValue(new Error('down'));
    const { result } = renderHook(() => useAdminInvoices('assoc-1'));

    await waitFor(() => expect(result.current.loadFailed).toBe(true));
    expect(result.current.isLoading).toBe(false);
  });

  it('reads the list again on reload, keeping the rows while it loads', async () => {
    mockedGet.mockResolvedValueOnce([invoice]);
    const { result } = renderHook(() => useAdminInvoices('assoc-1'));
    await waitFor(() => expect(result.current.invoices).toEqual([invoice]));

    let answer: (value: AdminBillingInvoiceDto[]) => void = () => {};
    mockedGet.mockReturnValueOnce(new Promise((resolve) => { answer = resolve; }));
    act(() => result.current.reload());

    await waitFor(() => expect(result.current.isLoading).toBe(true));
    expect(result.current.invoices).toEqual([invoice]);

    const updated = { ...invoice, contestedAt: '2026-12-16T12:00:00Z' };
    await act(async () => answer([updated]));
    expect(result.current.invoices).toEqual([updated]);
    expect(mockedGet).toHaveBeenCalledTimes(2);
  });

  it('drops an answer that arrives after a newer request', async () => {
    let first: (value: AdminBillingInvoiceDto[]) => void = () => {};
    mockedGet.mockReturnValueOnce(new Promise((resolve) => { first = resolve; }));
    const { result } = renderHook(() => useAdminInvoices('assoc-1'));

    const fresh = { ...invoice, id: 'inv-2' };
    mockedGet.mockResolvedValueOnce([fresh]);
    act(() => result.current.reload());
    await waitFor(() => expect(result.current.invoices).toEqual([fresh]));

    await act(async () => first([invoice]));
    expect(result.current.invoices).toEqual([fresh]);
  });
});
