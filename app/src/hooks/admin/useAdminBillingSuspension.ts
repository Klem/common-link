'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { getAdminSuspension } from '@/lib/api/adminBilling';
import type { AdminBillingSuspensionDto } from '@/types/adminBilling';

interface UseAdminBillingSuspensionReturn {
  /** Last state received (or set after an action); null until the first answer. */
  suspension: AdminBillingSuspensionDto | null;
  /** The last load failed. */
  loadFailed: boolean;
  /** Replaces the state with the one an action returned. */
  setSuspension: (suspension: AdminBillingSuspensionDto) => void;
}

/**
 * The suspension for non-payment of association [associationId] for the curator's « Factures CommonLink » card (billing
 * sprint part 2, point 4). Read each time a load of the card's invoice list has finished ([invoiceLoadsFinished] grew,
 * `useAdminInvoices.loadsFinished`): never in parallel with it (one request at a time), and read again whenever the
 * list is (a contestation or its lifting can change whether a suspension can be decided). An answer arriving after a
 * newer request was sent, or after an action set the state, is dropped.
 */
export function useAdminBillingSuspension(associationId: string, invoiceLoadsFinished: number): UseAdminBillingSuspensionReturn {
  const [suspension, setSuspensionState] = useState<AdminBillingSuspensionDto | null>(null);
  const [loadFailed, setLoadFailed] = useState(false);
  const latest = useRef(0);

  useEffect(() => {
    if (invoiceLoadsFinished === 0) return;
    const request = ++latest.current;
    setLoadFailed(false);
    getAdminSuspension(associationId)
      .then((data) => {
        if (request === latest.current) setSuspensionState(data);
      })
      .catch(() => {
        if (request === latest.current) setLoadFailed(true);
      });
  }, [associationId, invoiceLoadsFinished]);

  useEffect(() => () => {
    // Unmounted: no answer is applied any more.
    latest.current += 1;
  }, []);

  const setSuspension = useCallback((value: AdminBillingSuspensionDto) => {
    // A read still in flight would bring back an older state.
    latest.current += 1;
    setLoadFailed(false);
    setSuspensionState(value);
  }, []);

  return { suspension, loadFailed, setSuspension };
}
