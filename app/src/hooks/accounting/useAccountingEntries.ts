'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { getAccountingEntries } from '@/lib/api/accounting';
import {
  ENTRIES_INITIAL_LIMIT,
  ENTRIES_MORE_LIMIT,
  type AccountingCountsDto,
  type AccountingEntryDto,
  type AccountingSortKey,
  type DirectionFilter,
  type SortDirection,
} from '@/types/accounting';
import { ACCOUNTING_LOAD_ERROR_KEY } from './useAccountingResource';

/** Filters and sort of the operations table; every value is applied server-side to the whole dataset. */
export interface AccountingEntriesFilters {
  /** One campaign, or null for every campaign. */
  campaignId: string | null;
  /** First day of the card's window (ISO `yyyy-MM-dd`), inclusive. */
  from: string;
  /** Last day of the card's window (ISO `yyyy-MM-dd`), inclusive. */
  to: string;
  /** Receipts, expenses or both. */
  type: DirectionFilter;
  /** Search text (≤ 200 characters: cap the input); blank → no search. */
  q: string;
  sort: AccountingSortKey;
  direction: SortDirection;
}

/** State and actions of {@link useAccountingEntries}. */
export interface UseAccountingEntriesResult {
  /** Rows loaded so far (first page, then every « Afficher plus » appended). */
  items: AccountingEntryDto[];
  /** Operations matching every filter (before slicing); null before the first load. */
  total: number | null;
  /** Pill counters (campaign + period only); null before the first load. */
  counts: AccountingCountsDto | null;
  /** True while the first page loads (initial load, filter / sort change, refetch). */
  isLoading: boolean;
  /** True while « Afficher plus » loads. */
  isLoadingMore: boolean;
  /** i18n key when the first page failed, null otherwise. */
  error: string | null;
  /** i18n key when the last « Afficher plus » failed (loaded rows are kept), null otherwise. */
  loadMoreError: string | null;
  /** Whether rows remain beyond the loaded ones (false while the first page loads). */
  hasMore: boolean;
  /** Appends the next {@link ENTRIES_MORE_LIMIT} rows (`offset` = rows already loaded); no-op while a first page loads. */
  loadMore: () => Promise<void>;
  /** Reloads the first {@link ENTRIES_INITIAL_LIMIT} rows with the current filters. */
  refetch: () => Promise<void>;
  /**
   * Patches one loaded row in place (e.g. its `proof` after a save), keeping every row appended by « Afficher plus »
   * — a {@link refetch} would drop them. No-op when the row is not loaded.
   */
  updateItem: (id: string, patch: Partial<AccountingEntryDto>) => void;
}

/**
 * Loads the operations table of the accounting page (`GET …/accounting/entries`) with incremental pagination:
 * {@link ENTRIES_INITIAL_LIMIT} rows first, then {@link ENTRIES_MORE_LIMIT} more per `loadMore`, appended. Any
 * filter or sort change reloads the first rows. Sorting and filtering are server-side on the whole dataset
 * (app/CLAUDE.md, Tables). Responses of a superseded query are ignored.
 *
 * @param filters current filters and sort; pass a new object freely, only its values are compared.
 */
export function useAccountingEntries(filters: AccountingEntriesFilters): UseAccountingEntriesResult {
  const { campaignId, from, to, type, q, sort, direction } = filters;
  const [items, setItems] = useState<AccountingEntryDto[]>([]);
  const [total, setTotal] = useState<number | null>(null);
  const [counts, setCounts] = useState<AccountingCountsDto | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [isLoadingMore, setIsLoadingMore] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [loadMoreError, setLoadMoreError] = useState<string | null>(null);
  const requestId = useRef(0);
  const loadedCount = useRef(0);
  const loadingMore = useRef(false);
  /** True while a first page loads: « Afficher plus » must wait for it, or it would page the previous query. */
  const loadingFirstPage = useRef(false);

  const query = useCallback(
    (offset: number, limit: number) =>
      getAccountingEntries({ campaignId, from, to, type, q: q.trim(), sort, direction, offset, limit }),
    [campaignId, from, to, type, q, sort, direction],
  );

  const refetch = useCallback(async () => {
    const id = ++requestId.current;
    loadingMore.current = false;
    loadingFirstPage.current = true;
    loadedCount.current = 0;
    setIsLoading(true);
    setIsLoadingMore(false);
    setError(null);
    setLoadMoreError(null);
    try {
      const page = await query(0, ENTRIES_INITIAL_LIMIT);
      if (id !== requestId.current) return;
      loadedCount.current = page.items.length;
      setItems(page.items);
      setTotal(page.total);
      setCounts(page.counts);
    } catch {
      if (id === requestId.current) setError(ACCOUNTING_LOAD_ERROR_KEY);
    } finally {
      if (id === requestId.current) {
        loadingFirstPage.current = false;
        setIsLoading(false);
      }
    }
  }, [query]);

  const loadMore = useCallback(async () => {
    if (loadingMore.current || loadingFirstPage.current) return;
    const id = requestId.current;
    loadingMore.current = true;
    setIsLoadingMore(true);
    setLoadMoreError(null);
    try {
      const page = await query(loadedCount.current, ENTRIES_MORE_LIMIT);
      if (id !== requestId.current) return;
      loadedCount.current += page.items.length;
      setItems((previous) => [...previous, ...page.items]);
      setTotal(page.total);
      setCounts(page.counts);
    } catch {
      if (id === requestId.current) setLoadMoreError(ACCOUNTING_LOAD_ERROR_KEY);
    } finally {
      if (id === requestId.current) {
        loadingMore.current = false;
        setIsLoadingMore(false);
      }
    }
  }, [query]);

  const updateItem = useCallback((id: string, patch: Partial<AccountingEntryDto>) => {
    setItems((previous) => previous.map((item) => (item.id === id ? { ...item, ...patch } : item)));
  }, []);

  useEffect(() => {
    void refetch();
    return () => {
      requestId.current++;
    };
  }, [refetch]);

  return {
    items,
    total,
    counts,
    isLoading,
    isLoadingMore,
    error,
    loadMoreError,
    hasMore: !isLoading && total !== null && items.length < total,
    loadMore,
    refetch,
    updateItem,
  };
}
