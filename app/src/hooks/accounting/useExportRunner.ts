'use client';

import { useCallback, useRef, useState } from 'react';
import { createExport, saveDownloadedFile } from '@/lib/api/accounting';
import { exportErrorKey, exportPartCount } from '@/lib/accountingExport';
import { useToastStore } from '@/stores/toastStore';
import type { AccountingExportRequest } from '@/types/accounting';

/** Context of one export, for its toast. */
export interface ExportRunContext {
  /** Format key exported (`basicompta` or `p:<profileId>`). */
  formatKey: string;
  /** `summary.basicomptaRowsPerFile`: a BasiCompta export beyond it arrives as a .zip of several files. */
  rowsPerFile: number;
  /** Operations expected (preview or summary), used when the `X-Operation-Count` header is unreadable. */
  expectedCount: number;
  /** Guided first export: its toast adds « La prochaine fois, un clic suffira. » (mock-up l.840). */
  firstGuided?: boolean;
}

/** State and action of {@link useExportRunner}. */
export interface ExportRunner {
  /** True while an export is generated (buttons disabled). */
  exporting: boolean;
  /**
   * Generates the export, saves the returned file and toasts the outcome: « Export prêt : N fichiers dans un .zip »
   * (warning) for a split BasiCompta export, « Export prêt : N opérations. » (success) otherwise; a refusal toasts
   * its mapped message (`exportErrorKey`).
   *
   * @return true when the file was produced and saved.
   */
  run: (request: AccountingExportRequest, context: ExportRunContext) => Promise<boolean>;
}

/**
 * Runs an export for the action banner (one-click and guided first export) and the export window (mock-up
 * `quickExport`, `firstExport`, `doExport`, toasts l.840 / l.845 / l.1121). A second call while one runs is ignored.
 * The caller refreshes the page (summary, operations) when `run` resolves to true.
 */
export function useExportRunner(): ExportRunner {
  const addToast = useToastStore((s) => s.addToast);
  const [exporting, setExporting] = useState(false);
  const running = useRef(false);

  const run = useCallback(async (request: AccountingExportRequest, context: ExportRunContext) => {
    if (running.current) return false;
    running.current = true;
    setExporting(true);
    try {
      const file = await createExport(request);
      saveDownloadedFile(file);
      const count = file.operationCount ?? context.expectedCount;
      const parts = exportPartCount(context.formatKey, count, context.rowsPerFile);
      if (parts > 1) addToast('warning', 'accountingExportReadyZip', { parts });
      else addToast('success', context.firstGuided ? 'accountingExportReadyFirst' : 'accountingExportReady', { count });
      return true;
    } catch (error) {
      addToast('error', exportErrorKey(error));
      return false;
    } finally {
      running.current = false;
      setExporting(false);
    }
  }, [addToast]);

  return { exporting, run };
}
