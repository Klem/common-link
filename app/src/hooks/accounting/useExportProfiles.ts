'use client';

import { listExportProfiles } from '@/lib/api/accounting';
import type { ExportProfileDto } from '@/types/accounting';
import { useAccountingResource, type AccountingResource } from './useAccountingResource';

/**
 * Loads the association's custom export formats (`GET …/accounting/export-profiles`, sorted by name) once on
 * mount. Call `refetch` after creating, updating or deleting a format.
 *
 * @returns formats (`data`), loading flag, i18n error key and `refetch`.
 */
export function useExportProfiles(): AccountingResource<ExportProfileDto[]> {
  return useAccountingResource(listExportProfiles, 'export-profiles');
}
