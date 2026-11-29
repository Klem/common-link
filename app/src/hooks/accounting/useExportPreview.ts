'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { previewExport } from '@/lib/api/accounting';
import { exportErrorKey } from '@/lib/accountingExport';
import type { AccountingExportPreviewDto, AccountingExportRequest } from '@/types/accounting';

/** Delay between the last settings change and the preview request. */
export const PREVIEW_DEBOUNCE_MS = 300;

/** State of {@link useExportPreview}. */
export interface ExportPreview {
  /**
   * Counter of the last answered settings (kept while newer settings load: check `isLoading` before trusting it);
   * null before the first answer, after a refusal or without a valid request.
   */
  data: AccountingExportPreviewDto | null;
  /** True from a settings change until its answer (debounce included). */
  isLoading: boolean;
  /** i18n key (namespace `common`) of the last refusal (422 code, 404, network, server), null otherwise. */
  errorKey: string | null;
  /** Asks again for the current settings, without debounce. */
  retry: () => void;
}

/**
 * Counter of the export window (`GET …/exports/preview`, mock-up `countEx`): debounced on settings changes, an answer
 * to older settings is ignored. A null request (invalid custom dates, checked client-side) sends nothing.
 *
 * @param request preview request, null when the settings are invalid or not ready.
 */
export function useExportPreview(request: AccountingExportRequest | null): ExportPreview {
  const key = request ? JSON.stringify(request) : null;
  const [data, setData] = useState<AccountingExportPreviewDto | null>(null);
  const [isLoading, setIsLoading] = useState(key !== null);
  const [errorKey, setErrorKey] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  const requestId = useRef(0);
  const debounced = useRef(true);

  useEffect(() => {
    const id = ++requestId.current;
    setErrorKey(null);
    if (key === null) {
      setData(null);
      setIsLoading(false);
      return;
    }
    setIsLoading(true);
    const delay = debounced.current ? PREVIEW_DEBOUNCE_MS : 0;
    debounced.current = true;
    const timer = setTimeout(() => {
      previewExport(JSON.parse(key) as AccountingExportRequest)
        .then((result) => { if (id === requestId.current) setData(result); })
        .catch((error: unknown) => {
          if (id !== requestId.current) return;
          setData(null);
          setErrorKey(exportErrorKey(error));
        })
        .finally(() => { if (id === requestId.current) setIsLoading(false); });
    }, delay);
    return () => {
      clearTimeout(timer);
      requestId.current++;
    };
  }, [key, attempt]);

  const retry = useCallback(() => {
    debounced.current = false;
    setAttempt((a) => a + 1);
  }, []);

  return { data, isLoading, errorKey, retry };
}
