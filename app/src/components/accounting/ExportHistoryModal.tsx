'use client';

import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useLocale, useTranslations } from 'next-intl';
import { useExportHistory } from '@/hooks/accounting/useExportHistory';
import { downloadExportFile, saveDownloadedFile } from '@/lib/api/accounting';
import {
  ExportHistorySortKey,
  fileExtensionOf,
  formatParisDate,
  formatParisDateTime,
  historyDefaultDirection,
  sortExportHistory,
} from '@/lib/accountingExport';
import { useToastStore } from '@/stores/toastStore';
import { SortDirection, type AccountingExportHistoryDto } from '@/types/accounting';

/** Props of {@link ExportHistoryModal}. */
export interface ExportHistoryModalProps {
  /** Whether the window is shown; the history is (re)loaded at each opening. */
  open: boolean;
  onClose: () => void;
}

/** Elements the focus cycles through inside the window. */
const FOCUSABLE = 'button:not([disabled]), [tabindex="0"]';
/** Number of columns (empty / error rows span them all). */
const COLUMN_COUNT = 5;

/**
 * « Tous les exports » window (mock-up `#ov-history`, `openHistory`, l.630-643 and l.1286-1297): every past export,
 * re-downloadable byte for byte. Table standard of `DonationHistoryTable` (th-sort, caption, cm-table in `.tw`); Date
 * (default, newest first), Format and Opérations are sortable (sprint Q1). The history is loaded whole (not
 * paginated) when the window opens, so the sort applies to the complete list. Format shows the real file extension
 * (read from the file name: a BasiCompta export delivered as a .zip keeps the XLSX file type).
 *
 * Rendered in a portal on `<body>`; Escape (document, bubble phase) and a backdrop click close it.
 */
export function ExportHistoryModal({ open, onClose }: ExportHistoryModalProps) {
  const history = useExportHistory(open);
  if (!open) return null;
  return <ExportHistoryDialog history={history} onClose={onClose} />;
}

function ExportHistoryDialog({
  history,
  onClose,
}: {
  history: ReturnType<typeof useExportHistory>;
  onClose: () => void;
}) {
  const t = useTranslations('dashboard.association.accounting');
  const locale = useLocale();
  const addToast = useToastStore((s) => s.addToast);
  const ids = useId();
  const [sort, setSort] = useState<ExportHistorySortKey>(ExportHistorySortKey.DATE);
  const [dir, setDir] = useState<SortDirection>(historyDefaultDirection(ExportHistorySortKey.DATE));
  const [downloading, setDownloading] = useState<string | null>(null);
  const dialogRef = useRef<HTMLDivElement>(null);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    dialogRef.current?.focus();
    return () => previous?.focus?.();
  }, []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') { onCloseRef.current(); return; }
      if (e.key !== 'Tab' || !dialogRef.current) return;
      const focusable = Array.from(dialogRef.current.querySelectorAll<HTMLElement>(FOCUSABLE));
      if (focusable.length === 0) return;
      const first = focusable[0];
      const last = focusable[focusable.length - 1];
      if (e.shiftKey && (document.activeElement === first || document.activeElement === dialogRef.current)) {
        e.preventDefault();
        last.focus();
      } else if (!e.shiftKey && document.activeElement === last) {
        e.preventDefault();
        first.focus();
      }
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, []);

  const rows = useMemo(
    () => (history.data ? sortExportHistory(history.data, sort, dir) : []),
    [history.data, sort, dir],
  );

  /** Same column → flips the direction; another column → its own first direction. */
  const handleSort = (key: ExportHistorySortKey) => {
    if (key === sort) {
      setDir((d) => (d === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC));
      return;
    }
    setSort(key);
    setDir(historyDefaultDirection(key));
  };

  const sortHeader = (key: ExportHistorySortKey, className?: string) => {
    const active = sort === key;
    const label = t(`history.col.${key}`);
    const next = active ? (dir === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC) : historyDefaultDirection(key);
    return (
      <th
        scope="col"
        className={className}
        aria-sort={active ? (dir === SortDirection.ASC ? 'ascending' : 'descending') : 'none'}
      >
        <button
          type="button"
          className={`th-sort${active ? ' active' : ''}`}
          onClick={() => handleSort(key)}
          aria-label={t(next === SortDirection.ASC ? 'data.sortAscending' : 'data.sortDescending', { column: label })}
        >
          {label}
          <span className={`th-sort-chev${active && dir === SortDirection.DESC ? ' desc' : ''}`} aria-hidden="true">
            ▲
          </span>
        </button>
      </th>
    );
  };

  const redownload = async (row: AccountingExportHistoryDto) => {
    if (downloading) return;
    setDownloading(row.id);
    try {
      saveDownloadedFile(await downloadExportFile(row.id, row.fileName));
    } catch {
      addToast('error', 'accountingExportErrors.download');
    } finally {
      setDownloading(null);
    }
  };

  const renderBody = () => {
    if (history.error && !history.data) {
      return (
        <tr>
          <td colSpan={COLUMN_COUNT}>
            <div className="cm-table-error">
              {t('card.states.loadError')}{' '}
              <button type="button" className="cm-btn cm-btn-ghost cm-btn-sm" onClick={() => void history.refetch()}>
                {t('card.states.retry')}
              </button>
            </div>
          </td>
        </tr>
      );
    }
    if (!history.data) {
      return <tr><td colSpan={COLUMN_COUNT} className="cm-table-empty">{t('history.loading')}</td></tr>;
    }
    if (rows.length === 0) {
      return <tr><td colSpan={COLUMN_COUNT} className="cm-table-empty">{t('history.empty')}</td></tr>;
    }
    return rows.map((row) => (
      <tr key={row.id}>
        <td className="acx-pl"><div className="pj-date">{formatParisDateTime(row.createdAt, locale)}</div></td>
        <td className="acx-cell-md">
          {row.formatName}
          <div className="acx-camp">{fileExtensionOf(row.fileName)}</div>
        </td>
        <td className="acx-cell-sm">
          {t(`history.content.${row.operationType}`)}
          <div className="acx-camp">{row.campaignName ?? t('history.allCampaigns')}</div>
        </td>
        <td>{new Intl.NumberFormat(locale).format(row.operationCount)}</td>
        <td className="col-right acx-pr">
          <button
            type="button"
            className="cm-btn cm-btn-ghost cm-btn-sm"
            disabled={downloading === row.id}
            aria-label={t('history.redownloadLabel', { date: formatParisDate(row.createdAt, locale) })}
            onClick={() => void redownload(row)}
          >
            ⬇ {t('history.redownload')}
          </button>
        </td>
      </tr>
    ));
  };

  const titleId = `${ids}-title`;

  return createPortal(
    <div className="ov on" onClick={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div ref={dialogRef} className="mod" role="dialog" aria-modal="true" aria-labelledby={titleId} tabIndex={-1}>
        <div className="mod-h">
          <h3 id={titleId}>{t('history.title')}</h3>
          <button type="button" className="mod-x" aria-label={t('history.close')} onClick={onClose}>×</button>
        </div>
        <div className="mod-b acx-history-b">
          <p className="acx-history-intro">{t('history.intro')}</p>
          <div className="overflow-x-auto tw">
            <table className="cm-table" aria-busy={history.isLoading}>
              <caption className="sr-only">{t('history.caption')}</caption>
              <thead>
                <tr>
                  {sortHeader(ExportHistorySortKey.DATE, 'acx-pl')}
                  {sortHeader(ExportHistorySortKey.FORMAT)}
                  <th scope="col">{t('history.col.content')}</th>
                  {sortHeader(ExportHistorySortKey.OPERATIONS)}
                  <th scope="col"><span className="sr-only">{t('history.col.action')}</span></th>
                </tr>
              </thead>
              <tbody>{renderBody()}</tbody>
            </table>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
