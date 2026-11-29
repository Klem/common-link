'use client';

import { useCallback } from 'react';
import { useAssociationProfile } from '@/hooks/dashboard/useAssociationProfile';
import type { AccountingSummaryDto, ExportProfileDto } from '@/types/accounting';
import type { AccountingResource } from './useAccountingResource';
import { useDefaultExportFormat, type DefaultExportFormat } from './useDefaultExportFormat';
import { useExportProfiles } from './useExportProfiles';

/** Data props of `ExportModal`, ready to spread (`open`, `preset`, `onExported`, `onClose` stay with the caller). */
export interface ExportModalDataProps {
  summary: AccountingSummaryDto | null;
  profiles: readonly ExportProfileDto[] | null;
  associationId: string | null;
  defaultFormatKey: string | null;
  onProfilesChanged: () => void;
  onDefaultFormatReload: () => void;
}

/** What a page opening the export window needs (see {@link useAccountingExport}). */
export interface AccountingExportState {
  /** The association's custom formats. */
  profiles: AccountingResource<ExportProfileDto[]>;
  /** Association profile id, null while loading. */
  associationId: string | null;
  /** True when the association profile failed to load (nothing to show). */
  associationFailed: boolean;
  /** Reloads the association profile (« Réessayer »). */
  retryAssociation: () => void;
  /** Default export format (browser preference, §0.7). */
  defaultFormat: DefaultExportFormat;
  /** Props of `ExportModal` derived from the above (spread them). */
  modalProps: ExportModalDataProps;
  /**
   * To call after every successful export: while the association never exported, the exported format becomes the
   * default (mock-up l.1116, `firstExport`); the summary reloads (new counters, last reference export).
   */
  onExported: (formatKey: string) => void;
}

/**
 * Export-side state shared by every place that exports: the accounting page (banner + export window) and EXP-12's
 * « Exporter cette campagne » (payments journal of a campaign). Loads the custom formats and the association once,
 * resolves the default format, and owns the « first export sets the default format » rule so that no caller
 * re-implements it.
 *
 * Usage outside the accounting page (EXP-12):
 * ```tsx
 * const summary = useAccountingSummary();
 * const accountingExport = useAccountingExport(summary);
 * <ExportModal open={open} preset={{ campaignId, type: ExportOperationType.OUT, period: ExportPeriod.ALL }}
 *   {...accountingExport.modalProps} onExported={accountingExport.onExported} onClose={() => setOpen(false)} />
 * ```
 *
 * @param summary the page's summary (`useAccountingSummary()`, called once by the page and passed here).
 */
export function useAccountingExport(summary: AccountingResource<AccountingSummaryDto>): AccountingExportState {
  const profiles = useExportProfiles();
  const association = useAssociationProfile();
  const associationId = association.profile?.id ?? null;
  const defaultFormat = useDefaultExportFormat(associationId, profiles.data);
  const { setFormatKey } = defaultFormat;
  const { refreshProfile } = association;
  const hasExports = summary.data?.hasExports;
  const refetchSummary = summary.refetch;
  const refetchProfiles = profiles.refetch;

  const onExported = useCallback((formatKey: string) => {
    if (hasExports === false) setFormatKey(formatKey);
    void refetchSummary();
  }, [hasExports, setFormatKey, refetchSummary]);

  const onProfilesChanged = useCallback(() => { void refetchProfiles(); }, [refetchProfiles]);
  const retryAssociation = useCallback(() => { void refreshProfile(); }, [refreshProfile]);

  return {
    profiles,
    associationId,
    associationFailed: !association.profile && association.error !== null,
    retryAssociation,
    defaultFormat,
    modalProps: {
      summary: summary.data,
      profiles: profiles.data,
      associationId,
      defaultFormatKey: defaultFormat.formatKey,
      onProfilesChanged,
      onDefaultFormatReload: defaultFormat.reload,
    },
    onExported,
  };
}
