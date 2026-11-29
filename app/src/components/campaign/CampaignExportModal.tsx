'use client';

import { useMemo } from 'react';
import { ExportModal } from '@/components/accounting/ExportModal';
import { useAccountingExport } from '@/hooks/accounting/useAccountingExport';
import { useAccountingSummary } from '@/hooks/accounting/useAccountingSummary';
import type { ExportPreset } from '@/lib/accountingExport';
import { ExportOperationType, ExportPeriod } from '@/types/accounting';

interface Props {
  /** Campaign preselected in the window. */
  campaignId: string;
  /** Closes the window (the caller unmounts this component). */
  onClose: () => void;
}

/**
 * « Exporter cette campagne » (accounting-export EXP-12, mock-up l.551-563): the accounting export window opened from
 * a campaign's payments journal, preset on that campaign, its expenses and the whole history. Everything stays
 * editable, and the format editor opens from it ({@link ExportModal} owns it).
 *
 * Mounted by the caller only while the window is open, so its data hooks (summary, custom formats, association
 * profile — and the window's own campaign list and preview) never load on a mere visit of the payments tab; each
 * opening reloads them, which also retries a load that failed. {@link useAccountingExport}'s `onExported` keeps the
 * « first export sets the default format » rule; there is no accounting page here to refresh.
 */
export function CampaignExportModal({ campaignId, onClose }: Props) {
  const summary = useAccountingSummary();
  const accountingExport = useAccountingExport(summary);
  const preset = useMemo<ExportPreset>(
    () => ({ campaignId, type: ExportOperationType.OUT, period: ExportPeriod.ALL }),
    [campaignId],
  );

  return (
    <ExportModal
      open
      preset={preset}
      {...accountingExport.modalProps}
      onExported={accountingExport.onExported}
      onClose={onClose}
    />
  );
}
