'use client';

import { useCallback, useEffect, useState } from 'react';
import { getAssociationInvoices } from '@/lib/api/billing';
import {
  AssociationInvoiceSortKey,
  defaultAssociationInvoiceSortDirection,
  type AssociationInvoicesPage,
} from '@/types/billing';
import { SortDirection } from '@/types/donor-campaign';

interface UseAssociationInvoicesReturn {
  /** Last page received; kept while the next one loads (sort, page), null until the first answer. */
  invoicesPage: AssociationInvoicesPage | null;
  page: number;
  /** Column sorted server-side; starts on the API's default order (billed month, newest first). */
  sort: AssociationInvoiceSortKey;
  direction: SortDirection;
  isLoading: boolean;
  /** The last load failed. */
  loadFailed: boolean;
  setPage: (page: number) => void;
  /**
   * Same column → flip the direction; other column → its own first direction
   * ({@link defaultAssociationInvoiceSortDirection}). Always back to page 0.
   */
  toggleSort: (sort: AssociationInvoiceSortKey) => void;
}

/**
 * Pages of the authenticated association's invoices (Billing screen). Sorting is server-side over every invoice (the
 * API sorts before paging); the state starts on the API's default order, billed month newest first, sent explicitly
 * so the « Mois » header shows it. Back to page 0 whenever the sort changes.
 *
 * @param size invoices per page.
 */
export function useAssociationInvoices(size = 20): UseAssociationInvoicesReturn {
  const [invoicesPage, setInvoicesPage] = useState<AssociationInvoicesPage | null>(null);
  const [page, setPage] = useState(0);
  const [sort, setSort] = useState<AssociationInvoiceSortKey>(AssociationInvoiceSortKey.PERIOD);
  const [direction, setDirection] = useState<SortDirection>(
    defaultAssociationInvoiceSortDirection[AssociationInvoiceSortKey.PERIOD],
  );
  const [isLoading, setIsLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);

  const toggleSort = useCallback(
    (key: AssociationInvoiceSortKey) => {
      if (key === sort) {
        setDirection((d) => (d === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC));
      } else {
        setSort(key);
        setDirection(defaultAssociationInvoiceSortDirection[key]);
      }
      setPage(0);
    },
    [sort],
  );

  useEffect(() => {
    let cancelled = false;
    setIsLoading(true);
    setLoadFailed(false);
    getAssociationInvoices({ page, size, sort, direction })
      .then((data) => {
        if (!cancelled) setInvoicesPage(data);
      })
      .catch(() => {
        if (!cancelled) setLoadFailed(true);
      })
      .finally(() => {
        if (!cancelled) setIsLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [page, size, sort, direction]);

  return { invoicesPage, page, sort, direction, isLoading, loadFailed, setPage, toggleSort };
}
