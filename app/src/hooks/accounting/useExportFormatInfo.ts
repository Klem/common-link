'use client';

import { useCallback } from 'react';
import { useTranslations } from 'next-intl';
import { profileIdOfFormatKey } from '@/lib/accountingPreferences';
import { ExportFileType, type ExportProfileDto } from '@/types/accounting';

/** How a format is shown in the banner menu, the export window and the first export (mock-up `fmtInfo`). */
export interface ExportFormatInfo {
  /** 📘 for BasiCompta, 🛠️ for a custom format. */
  icon: string;
  name: string;
  /** « Prêt à importer, rien à régler. » or « N colonnes · CSV ; ». */
  description: string;
  /** The custom format, null for BasiCompta (or a key whose format is not loaded). */
  profile: ExportProfileDto | null;
}

/**
 * Display information of a format key (mock-up `fmtInfo`, l.728-732): BasiCompta, or a custom format's name with its
 * column count and file type. A `p:` key whose format is not (or no longer) loaded is shown as BasiCompta.
 *
 * @param profiles the association's custom formats.
 * @returns a function of the format key.
 */
export function useExportFormatInfo(profiles: readonly ExportProfileDto[]): (key: string) => ExportFormatInfo {
  const t = useTranslations('dashboard.association.accounting.formats');
  return useCallback((key: string) => {
    const id = profileIdOfFormatKey(key);
    const profile = id ? profiles.find((p) => p.id === id) ?? null : null;
    if (!profile) {
      return { icon: '📘', name: t('basicomptaName'), description: t('basicomptaDescription'), profile: null };
    }
    const file = profile.fileType === ExportFileType.CSV
      ? t('fileLabel.CSV', { separator: profile.separator ?? '' })
      : t(`fileLabel.${profile.fileType}`);
    return {
      icon: '🛠️',
      name: profile.name,
      description: t('customDescription', { count: profile.columns.length, file }),
      profile,
    };
  }, [profiles, t]);
}
