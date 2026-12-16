'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { getAdminInvoices } from '@/lib/api/adminBilling';
import type { AdminBillingInvoiceDto } from '@/types/adminBilling';

interface UseAdminInvoicesReturn {
  /** Last list received, kept while a reload runs; null until the first answer. */
  invoices: AdminBillingInvoiceDto[] | null;
  isLoading: boolean;
  /** The last load failed. */
  loadFailed: boolean;
  /** Reads the list again (after a contestation, a lifting or a 409). */
  reload: () => void;
}

/**
 * The invoices of association [associationId] for the curator's « Factures CommonLink » card: the whole list (most
 * recent month first), read on mount and on every [UseAdminInvoicesReturn.reload]. An answer arriving after a newer
 * request was sent is dropped.
 */
export function useAdminInvoices(associationId: string): UseAdminInvoicesReturn {
  const [invoices, setInvoices] = useState<AdminBillingInvoiceDto[] | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);
  const [version, setVersion] = useState(0);
  const latest = useRef(0);

  useEffect(() => {
    const request = ++latest.current;
    setIsLoading(true);
    setLoadFailed(false);
    getAdminInvoices(associationId)
      .then((data) => {
        if (request === latest.current) setInvoices(data);
      })
      .catch(() => {
        if (request === latest.current) setLoadFailed(true);
      })
      .finally(() => {
        if (request === latest.current) setIsLoading(false);
      });
  }, [associationId, version]);

  useEffect(() => () => {
    // Unmounted: no answer is applied any more.
    latest.current += 1;
  }, []);

  const reload = useCallback(() => setVersion((v) => v + 1), []);

  return { invoices, isLoading, loadFailed, reload };
}
