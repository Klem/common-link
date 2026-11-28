'use client';

import { getAccountingSummary } from '@/lib/api/accounting';
import type { AccountingSummaryDto } from '@/types/accounting';
import { useAccountingResource, type AccountingResource } from './useAccountingResource';

/**
 * Loads the header of the accounting page (`GET /api/association/accounting/summary`) once on mount.
 * Call `refetch` after an export: new-operation counters and the last reference export change.
 *
 * @returns summary (`data`), loading flag, i18n error key and `refetch`.
 */
export function useAccountingSummary(): AccountingResource<AccountingSummaryDto> {
  return useAccountingResource(getAccountingSummary, 'summary');
}
