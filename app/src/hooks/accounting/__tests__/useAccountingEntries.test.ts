import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { useAccountingEntries, type AccountingEntriesFilters } from '../useAccountingEntries';
import { AccountingSortKey, DirectionFilter, SortDirection } from '@/types/accounting';

vi.mock('@/lib/api/accounting', () => ({ getAccountingEntries: vi.fn() }));

import { getAccountingEntries } from '@/lib/api/accounting';

const mockEntries = getAccountingEntries as ReturnType<typeof vi.fn>;

const counts = { ALL: 40, IN: 30, OUT: 10 };
const rows = (from: number, n: number) => Array.from({ length: n }, (_, i) => ({ id: `op-${from + i}` }));

const filters: AccountingEntriesFilters = {
  campaignId: null,
  from: '2026-11-01',
  to: '2026-11-30',
  direction: DirectionFilter.ALL,
  q: '',
  sort: AccountingSortKey.DATE,
  dir: SortDirection.DESC,
};

describe('useAccountingEntries', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('loads the first 15 rows with the filters and sort', async () => {
    mockEntries.mockResolvedValue({ items: rows(0, 15), total: 40, counts });

    const { result } = renderHook(() => useAccountingEntries(filters));

    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(mockEntries).toHaveBeenCalledWith({ ...filters, offset: 0, limit: 15 });
    expect(result.current.items).toHaveLength(15);
    expect(result.current.total).toBe(40);
    expect(result.current.counts).toEqual(counts);
    expect(result.current.hasMore).toBe(true);
  });

  it('appends 20 rows per « Afficher plus », from the rows already loaded', async () => {
    mockEntries
      .mockResolvedValueOnce({ items: rows(0, 15), total: 40, counts })
      .mockResolvedValueOnce({ items: rows(15, 20), total: 40, counts })
      .mockResolvedValueOnce({ items: rows(35, 5), total: 40, counts });

    const { result } = renderHook(() => useAccountingEntries(filters));
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(() => result.current.loadMore());
    expect(mockEntries).toHaveBeenLastCalledWith({ ...filters, offset: 15, limit: 20 });
    expect(result.current.items).toHaveLength(35);

    await act(() => result.current.loadMore());
    expect(mockEntries).toHaveBeenLastCalledWith({ ...filters, offset: 35, limit: 20 });
    expect(result.current.items.map((r) => r.id)).toEqual(rows(0, 40).map((r) => r.id));
    expect(result.current.hasMore).toBe(false);
  });

  it('patches one loaded row in place, keeping the rows appended by « Afficher plus »', async () => {
    mockEntries
      .mockResolvedValueOnce({ items: rows(0, 15), total: 40, counts })
      .mockResolvedValueOnce({ items: rows(15, 20), total: 40, counts });

    const { result } = renderHook(() => useAccountingEntries(filters));
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    await act(() => result.current.loadMore());

    const proof = { date: null, reference: 'FAC-1', fileName: null, hasFile: false };
    act(() => result.current.updateItem('op-20', { proof }));

    expect(result.current.items).toHaveLength(35);
    expect(result.current.items[20]).toEqual({ id: 'op-20', proof });
    expect(result.current.items[19]).toEqual({ id: 'op-19' });
    expect(mockEntries).toHaveBeenCalledTimes(2);
  });

  it('reloads the first rows when a filter or the sort changes, and trims the search', async () => {
    mockEntries.mockResolvedValue({ items: rows(0, 15), total: 40, counts });

    const { result, rerender } = renderHook((f: AccountingEntriesFilters) => useAccountingEntries(f), {
      initialProps: filters,
    });
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    await act(() => result.current.loadMore());

    rerender({ ...filters, direction: DirectionFilter.OUT, q: ' loyer ', sort: AccountingSortKey.AMOUNT });

    await waitFor(() =>
      expect(mockEntries).toHaveBeenLastCalledWith({
        ...filters,
        direction: 'OUT',
        q: 'loyer',
        sort: 'amount',
        offset: 0,
        limit: 15,
      }),
    );
    await waitFor(() => expect(result.current.items).toHaveLength(15));
  });

  it('ignores « Afficher plus » while the first rows of a new query load', async () => {
    let resolveFirstPage!: (page: unknown) => void;
    mockEntries
      .mockResolvedValueOnce({ items: rows(0, 15), total: 40, counts })
      .mockResolvedValueOnce({ items: rows(15, 20), total: 40, counts })
      .mockReturnValueOnce(new Promise((r) => (resolveFirstPage = r)));

    const { result, rerender } = renderHook((f: AccountingEntriesFilters) => useAccountingEntries(f), {
      initialProps: filters,
    });
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    await act(() => result.current.loadMore());

    rerender({ ...filters, direction: DirectionFilter.IN });
    expect(result.current.hasMore).toBe(false);
    await act(() => result.current.loadMore());
    expect(mockEntries).toHaveBeenCalledTimes(3);

    await act(async () => resolveFirstPage({ items: rows(100, 15), total: 30, counts }));
    expect(result.current.items[0].id).toBe('op-100');
    expect(result.current.hasMore).toBe(true);

    mockEntries.mockResolvedValueOnce({ items: rows(115, 15), total: 30, counts });
    await act(() => result.current.loadMore());
    expect(mockEntries).toHaveBeenLastCalledWith({ ...filters, direction: 'IN', offset: 15, limit: 20 });
  });

  it('does not refetch when re-rendered with equal filters', async () => {
    mockEntries.mockResolvedValue({ items: [], total: 0, counts: { ALL: 0, IN: 0, OUT: 0 } });

    const { rerender } = renderHook(() => useAccountingEntries({ ...filters }));
    await waitFor(() => expect(mockEntries).toHaveBeenCalledTimes(1));
    rerender();

    expect(mockEntries).toHaveBeenCalledTimes(1);
  });

  it('exposes an error when the first rows fail', async () => {
    mockEntries.mockRejectedValue(new Error('boom'));

    const { result } = renderHook(() => useAccountingEntries(filters));

    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.error).toBe('common.errors.serverError');
    expect(result.current.items).toEqual([]);
  });

  it('keeps the loaded rows when « Afficher plus » fails', async () => {
    mockEntries
      .mockResolvedValueOnce({ items: rows(0, 15), total: 40, counts })
      .mockRejectedValueOnce(new Error('boom'));

    const { result } = renderHook(() => useAccountingEntries(filters));
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    await act(() => result.current.loadMore());

    expect(result.current.loadMoreError).toBe('common.errors.serverError');
    expect(result.current.error).toBeNull();
    expect(result.current.items).toHaveLength(15);
    expect(result.current.isLoadingMore).toBe(false);
  });
});
