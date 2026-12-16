'use client';

import { useEffect, useState } from 'react';
import { getAssociationBillingSummary } from '@/lib/api/billing';
import type { AssociationBillingSummaryDto } from '@/types/billing';

interface UseAssociationBillingSummaryReturn {
  /** The summary, null until it is received. */
  summary: AssociationBillingSummaryDto | null;
  isLoading: boolean;
  loadFailed: boolean;
}

/** Loads the header of the Billing screen (`GET /api/association/billing/summary`) once on mount. */
export function useAssociationBillingSummary(): UseAssociationBillingSummaryReturn {
  const [summary, setSummary] = useState<AssociationBillingSummaryDto | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);

  useEffect(() => {
    let cancelled = false;
    getAssociationBillingSummary()
      .then((data) => {
        if (!cancelled) setSummary(data);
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
  }, []);

  return { summary, isLoading, loadFailed };
}
