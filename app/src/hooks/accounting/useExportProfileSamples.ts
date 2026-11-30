'use client';

import { useEffect, useState } from 'react';
import { getAccountingEntries } from '@/lib/api/accounting';
import { sampleOfEntry, type SampleOperation } from '@/lib/exportProfileEditor';
import { AccountingSortKey, DirectionFilter, SortDirection } from '@/types/accounting';

/** Real operations the format editor's preview shows (see `composeSamples`). */
export interface ExportProfileSamples {
  /** Two latest donations at most, newest first. */
  donations: SampleOperation[];
  /** Latest expense, when any. */
  expenses: SampleOperation[];
}

const EMPTY: ExportProfileSamples = { donations: [], expenses: [] };
const SILENT = { silentErrors: true } as const;

/**
 * Loads, once on mount, the real operations shown in the format editor's spreadsheet preview: the two latest
 * donations (`GET …/entries?direction=IN&limit=2`), then the latest expense (`direction=OUT&limit=1`), every date and
 * campaign. The two requests run one after the other (single Axios instance, never in parallel). Any failure leaves
 * the lists empty: the editor then shows its fixed samples. Both requests are silent (no global error toast).
 */
export function useExportProfileSamples(): ExportProfileSamples {
  const [samples, setSamples] = useState<ExportProfileSamples>(EMPTY);

  useEffect(() => {
    let cancelled = false;
    const latest = { sort: AccountingSortKey.DATE, dir: SortDirection.DESC, offset: 0 } as const;
    void (async () => {
      try {
        // Silent: a failure only means fixed samples, no global error toast.
        const donations = await getAccountingEntries({ ...latest, direction: DirectionFilter.IN, limit: 2 }, SILENT);
        const expenses = await getAccountingEntries({ ...latest, direction: DirectionFilter.OUT, limit: 1 }, SILENT);
        // No real operation: keep the initial empty lists (no re-render).
        if (!cancelled && (donations.items.length > 0 || expenses.items.length > 0)) {
          setSamples({ donations: donations.items.map(sampleOfEntry), expenses: expenses.items.map(sampleOfEntry) });
        }
      } catch {
        // The preview falls back to its fixed samples.
      }
    })();
    return () => {
      cancelled = true;
    };
  }, []);

  return samples;
}
