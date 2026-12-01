'use client';

import { getAccountingCategories } from '@/lib/api/accounting';
import type { AccountingCategoryDto } from '@/types/accounting';
import { useAccountingResource, type AccountingResource } from './useAccountingResource';

/**
 * Loads the reference table of accounting categories (`GET /api/association/accounting/categories`) once on mount.
 * Used by the campaign budget editor to suggest an account when a section is added.
 *
 * @returns accounts sorted by code (`data`), loading flag, i18n error key and `refetch`.
 */
export function useAccountingCategories(): AccountingResource<AccountingCategoryDto[]> {
  return useAccountingResource(getAccountingCategories, 'categories');
}
