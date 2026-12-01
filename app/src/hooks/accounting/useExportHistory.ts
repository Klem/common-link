'use client';

import { listExports } from '@/lib/api/accounting';
import type { AccountingExportHistoryDto } from '@/types/accounting';
import { useAccountingResource, type AccountingResource } from './useAccountingResource';

/**
 * Loads the complete export history (`GET …/accounting/exports`, newest first, not paginated: sort it client-side
 * on the whole list). `enabled` lets the history modal load it only when opened.
 *
 * @param enabled false skips loading until the history is needed.
 * @returns exports (`data`), loading flag, i18n error key and `refetch`.
 */
export function useExportHistory(enabled = true): AccountingResource<AccountingExportHistoryDto[]> {
  return useAccountingResource(listExports, 'exports', enabled);
}
