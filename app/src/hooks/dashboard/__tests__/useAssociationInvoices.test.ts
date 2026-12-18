import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { useAssociationInvoices } from '../useAssociationInvoices';
import { getAssociationInvoices } from '@/lib/api/billing';
import {
  AssociationInvoiceSortKey,
  BillingInvoiceDisplayStatus,
  type AssociationInvoicesPage,
} from '@/types/billing';
import { SortDirection } from '@/types/donor-campaign';

vi.mock('@/lib/api/billing', () => ({ getAssociationInvoices: vi.fn() }));
const mockList = vi.mocked(getAssociationInvoices);

function pageOf(ids: string[], totalPages = 3): AssociationInvoicesPage {
  return {
    content: ids.map((id) => ({
      id,
      number: id,
      periodMonth: '2027-02',
      totalAmount: 10,
      displayStatus: BillingInvoiceDisplayStatus.SETTLED,
      displayDate: '2027-03-26',
      pdfAvailable: true,
    })),
    totalElements: ids.length,
    totalPages,
    number: 0,
    size: 20,
    first: true,
    last: false,
  };
}

beforeEach(() => {
  mockList.mockReset();
  mockList.mockResolvedValue(pageOf(['a']));
});

describe('useAssociationInvoices', () => {
  it('asks for the first page in the API default order, billed month newest first, sent explicitly', async () => {
    const { result } = renderHook(() => useAssociationInvoices());

    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(mockList).toHaveBeenCalledWith({ page: 0, size: 20, sort: 'period', direction: 'desc' });
    expect(result.current.sort).toBe(AssociationInvoiceSortKey.PERIOD);
    expect(result.current.direction).toBe(SortDirection.DESC);
    expect(result.current.invoicesPage?.content.map((i) => i.id)).toEqual(['a']);
  });

  it('flips the direction on the same column, takes its first direction on another one', async () => {
    const { result } = renderHook(() => useAssociationInvoices());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    act(() => result.current.toggleSort(AssociationInvoiceSortKey.PERIOD));
    await waitFor(() => expect(mockList).toHaveBeenLastCalledWith({ page: 0, size: 20, sort: 'period', direction: 'asc' }));

    act(() => result.current.toggleSort(AssociationInvoiceSortKey.AMOUNT));
    await waitFor(() => expect(mockList).toHaveBeenLastCalledWith({ page: 0, size: 20, sort: 'amount', direction: 'desc' }));

    act(() => result.current.toggleSort(AssociationInvoiceSortKey.AMOUNT));
    await waitFor(() => expect(mockList).toHaveBeenLastCalledWith({ page: 0, size: 20, sort: 'amount', direction: 'asc' }));
  });

  it('goes back to page 0 when the sort changes', async () => {
    const { result } = renderHook(() => useAssociationInvoices());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    act(() => result.current.setPage(2));
    await waitFor(() => expect(mockList).toHaveBeenLastCalledWith({ page: 2, size: 20, sort: 'period', direction: 'desc' }));

    act(() => result.current.toggleSort(AssociationInvoiceSortKey.AMOUNT));
    await waitFor(() => expect(result.current.page).toBe(0));
    expect(mockList).toHaveBeenLastCalledWith({ page: 0, size: 20, sort: 'amount', direction: 'desc' });
  });

  it('keeps the rows received while the next page loads', async () => {
    const { result } = renderHook(() => useAssociationInvoices());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    let resolveNext: (page: AssociationInvoicesPage) => void = () => {};
    mockList.mockReturnValueOnce(new Promise((resolve) => { resolveNext = resolve; }));
    act(() => result.current.setPage(1));

    await waitFor(() => expect(result.current.isLoading).toBe(true));
    expect(result.current.invoicesPage?.content.map((i) => i.id)).toEqual(['a']);

    await act(async () => resolveNext(pageOf(['b'])));
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.invoicesPage?.content.map((i) => i.id)).toEqual(['b']);
  });

  it('reports a failed load', async () => {
    mockList.mockRejectedValue(new Error('500'));
    const { result } = renderHook(() => useAssociationInvoices());

    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.loadFailed).toBe(true);
    expect(result.current.invoicesPage).toBeNull();
  });
});
