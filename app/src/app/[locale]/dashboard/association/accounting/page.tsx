'use client';

import { useState } from 'react';
import { useTranslations } from 'next-intl';
import { Topbar } from '@/components/dashboard';
import { AccountingCard } from '@/components/accounting/AccountingCard';
import { AccountingFaq } from '@/components/accounting/AccountingFaq';
import { AccountingHero } from '@/components/accounting/AccountingHero';
import { ExportHistoryModal } from '@/components/accounting/ExportHistoryModal';
import { ExportModal } from '@/components/accounting/ExportModal';
import { useAccountingExport } from '@/hooks/accounting/useAccountingExport';
import { useAccountingSummary } from '@/hooks/accounting/useAccountingSummary';
import type { ExportPreset } from '@/lib/accountingExport';

/**
 * Accounting page (« Comptabilité ») of the association: receipts and expenses of every campaign, ready for the
 * treasurer (accounting-export sprint). Holds the page-level state shared by its parts, each loaded once here:
 * summary, then {@link useAccountingExport} (custom formats, association id, default format — browser preference,
 * §0.7 — and the after-export rule).
 *
 * - {@link AccountingHero} (action banner) exports in one click / guides the first export and opens the windows.
 * - {@link ExportModal} (export window) and {@link ExportHistoryModal} (« Tous les exports ») are mounted here.
 * - {@link AccountingCard} reads the same summary; `refreshKey` reloads its Données tab after an export (the « Nouveau »
 *   chips change). The chart is not reloaded: an export never changes the operations.
 * - {@link AccountingFaq} (« Vos questions ») closes the page: sending to BasiCompta or another software, donations not
 *   arrived yet, the two dates of an operation.
 *
 * After any export: while the association never exported, its format becomes the default (mock-up l.1116,
 * `firstExport`); the summary reloads (new counters, last reference export); the Données tab reloads.
 */
export default function AccountingPage() {
  const t = useTranslations('dashboard');
  const summary = useAccountingSummary();
  const accountingExport = useAccountingExport(summary);
  const { profiles, associationId, defaultFormat } = accountingExport;
  const [exportPreset, setExportPreset] = useState<ExportPreset | null>(null);
  const [historyOpen, setHistoryOpen] = useState(false);
  const [refreshKey, setRefreshKey] = useState(0);

  const onExported = (formatKey: string) => {
    accountingExport.onExported(formatKey);
    setRefreshKey((k) => k + 1);
  };

  return (
    <div>
      <Topbar title={t('nav.accounting')} />
      <div className="page">
        <div className="page-head">
          <div>
            <h1>{t('nav.accounting')}</h1>
            <p>{t('association.accounting.page.subtitle')}</p>
          </div>
        </div>
        <AccountingHero
          summary={summary}
          profiles={profiles}
          associationId={associationId}
          associationFailed={accountingExport.associationFailed}
          defaultFormatKey={defaultFormat.formatKey}
          onDefaultFormatChange={defaultFormat.setFormatKey}
          onDefaultFormatReload={defaultFormat.reload}
          onOpenExport={(preset) => setExportPreset(preset ?? {})}
          onOpenHistory={() => setHistoryOpen(true)}
          onExported={onExported}
          onRetry={accountingExport.retryLoad}
        />
        <AccountingCard summary={summary} refreshKey={refreshKey} />
        <AccountingFaq />
      </div>
      <ExportModal
        open={exportPreset !== null}
        preset={exportPreset}
        {...accountingExport.modalProps}
        onExported={onExported}
        onClose={() => setExportPreset(null)}
      />
      <ExportHistoryModal open={historyOpen} onClose={() => setHistoryOpen(false)} />
    </div>
  );
}
