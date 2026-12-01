'use client';

import { useCallback, useEffect, useRef, useState } from 'react';

/** i18n key (root namespace) set as `error` when a read of the accounting page fails. */
export const ACCOUNTING_LOAD_ERROR_KEY = 'common.errors.serverError';

/** State returned by the accounting read hooks. */
export interface AccountingResource<T> {
  /** Last loaded value; kept while a refetch or a new query loads (lets the chart animate from it). */
  data: T | null;
  isLoading: boolean;
  /** i18n key ({@link ACCOUNTING_LOAD_ERROR_KEY}) when the last load failed, null otherwise. */
  error: string | null;
  /** Reloads with the current query. */
  refetch: () => Promise<void>;
}

/**
 * Shared loader of the accounting read hooks: vanilla React (useState + useEffect, no React Query), like
 * `useAssociationDashboard`, plus a `refetch` and a request counter so that a response arriving after a newer
 * request (fast navigation, debounced search) or after unmount is ignored.
 *
 * @param load fetches the resource for the current query (the latest function is always used).
 * @param key primitive identity of the query: a change reloads. Callers build it from primitive values, never an
 *   inline object, so a re-render does not refetch.
 * @param enabled false skips loading (e.g. missing parameters); `isLoading` then stays false.
 */
export function useAccountingResource<T>(
  load: () => Promise<T>,
  key: string,
  enabled = true,
): AccountingResource<T> {
  const [data, setData] = useState<T | null>(null);
  const [isLoading, setIsLoading] = useState(enabled);
  const [error, setError] = useState<string | null>(null);
  const requestId = useRef(0);
  const loadRef = useRef(load);

  useEffect(() => {
    loadRef.current = load;
  });

  const refetch = useCallback(async () => {
    const id = ++requestId.current;
    setIsLoading(true);
    setError(null);
    try {
      const result = await loadRef.current();
      if (id === requestId.current) setData(result);
    } catch {
      if (id === requestId.current) setError(ACCOUNTING_LOAD_ERROR_KEY);
    } finally {
      if (id === requestId.current) setIsLoading(false);
    }
  }, []);

  useEffect(() => {
    if (!enabled) {
      setIsLoading(false);
      return;
    }
    void refetch();
    return () => {
      // Invalidates the in-flight request: its response belongs to a previous query.
      requestId.current++;
    };
  }, [key, enabled, refetch]);

  return { data, isLoading, error, refetch };
}
