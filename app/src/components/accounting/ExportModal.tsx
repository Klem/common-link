'use client';

import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useLocale, useTranslations } from 'next-intl';
import { useCampaigns } from '@/hooks/campaign/useCampaigns';
import { useExportFormatInfo } from '@/hooks/accounting/useExportFormatInfo';
import { useExportPreview } from '@/hooks/accounting/useExportPreview';
import { useExportRunner } from '@/hooks/accounting/useExportRunner';
import { parisToday } from '@/lib/accountingChart';
import {
  buildExportRequest,
  customPeriodErrorCode,
  formatParisDate,
  initialExportSettings,
  isBaselineExport,
  periodLabelValues,
  type ExportPreset,
  type ExportSettings,
} from '@/lib/accountingExport';
import {
  apiFormatOfKey,
  formatKeyOfProfile,
  readDuplicateWarningDismissed,
  writeDuplicateWarningDismissed,
} from '@/lib/accountingPreferences';
import {
  BASICOMPTA_FORMAT,
  ExportOperationType,
  ExportPeriod,
  type AccountingSummaryDto,
  type ExportProfileDto,
} from '@/types/accounting';
import { ExportProfileEditor } from './ExportProfileEditor';

/** Props of {@link ExportModal}. Every data prop may still be loading (null): the window waits for it. */
export interface ExportModalProps {
  /** Whether the window is shown; every opening starts again from `preset` and the defaults. */
  open: boolean;
  /** Optional preset (campaign, direction, period, format, custom days); everything stays editable. */
  preset?: ExportPreset | null;
  /** Page summary (`useAccountingSummary().data`): whether an export exists, last reference export, rows per file. */
  summary: AccountingSummaryDto | null;
  /** The association's custom formats (`useExportProfiles().data`). */
  profiles: readonly ExportProfileDto[] | null;
  /** Association profile id (`useAssociationProfile().profile?.id`): key of the browser preferences. */
  associationId: string | null;
  /** Resolved default format key (`useDefaultExportFormat().formatKey`). */
  defaultFormatKey: string | null;
  /** A format was created, edited or deleted from the window: reload the formats. */
  onProfilesChanged: () => void;
  /** The editor deleted a format (and possibly reset the stored default): re-read the default format. */
  onDefaultFormatReload: () => void;
  /**
   * A data prop above failed to load (`useAccountingExport().modalProps.loadFailed`): while the window has nothing to
   * show, it displays an error with « Réessayer » instead of its loading skeleton; the export stays disabled.
   */
  loadFailed: boolean;
  /** « Réessayer » of that error: reload whatever failed (`useAccountingExport().modalProps.onRetryLoad`). */
  onRetryLoad: () => void;
  /**
   * The export succeeded (file saved, toast shown), just before the window closes: refresh what depends on it and,
   * while the association never exported, make `formatKey` the default format (mock-up l.1116).
   */
  onExported: (formatKey: string) => void;
  /** Closes the window (Escape, ×, « Annuler », backdrop, after an export). */
  onClose: () => void;
  /** Europe/Paris day (tests); defaults to the current day. */
  today?: string;
}

/** Elements the focus cycles through inside the window. */
const FOCUSABLE = 'button:not([disabled]), input:not([disabled]), select:not([disabled]), summary, [tabindex="0"]';
/** Direction buttons, in display order. */
const TYPES: readonly ExportOperationType[] = [ExportOperationType.BOTH, ExportOperationType.IN, ExportOperationType.OUT];

/**
 * Export window « Exporter mes opérations » (mock-up `#ov-export`, `openExport` / `renderEx` / `doExport`,
 * l.602-613 and l.1055-1129): direction, campaign, period (« depuis votre dernier export » once an export exists,
 * previous month, current year, since the beginning, custom days from the 1st of M-2 to today) and format
 * (BasiCompta, custom formats with « Modifier », « ＋ Créer mon format » opening {@link ExportProfileEditor} above it).
 *
 * The counter comes from the server preview (debounced; the last count stays shown, `aria-busy`, while newer settings
 * load — the export stays disabled until they are answered); its 422 refusals and the invalid custom days (checked
 * here first, rule 8) are explained inline and disable the export. Alerts: nothing to export, BasiCompta split into
 * several files (server `fileCount`), bank duplicates when receipts are included (« Ne plus afficher » remembered per
 * association). « Plus d'options » joins the proofs. The export is a reference export exactly when
 * {@link isBaselineExport} says so.
 *
 * Self-contained (props only, its own editor): the accounting page opens it from the action banner, EXP-12 from a
 * campaign's payments journal with a preset. Until its data is loaded it shows a skeleton, or an error with
 * « Réessayer » when a load failed (`loadFailed` / `onRetryLoad`). Rendered in a portal on `<body>`; Escape (document, bubble phase, ignored
 * while its editor is open) and a backdrop click close it; the focus stays inside.
 */
export function ExportModal(props: ExportModalProps) {
  if (!props.open) return null;
  return <ExportModalDialog {...props} />;
}

function ExportModalDialog({
  preset,
  summary,
  profiles,
  associationId,
  defaultFormatKey,
  onProfilesChanged,
  onDefaultFormatReload,
  loadFailed,
  onRetryLoad,
  onExported,
  onClose,
  today: todayProp,
}: ExportModalProps) {
  const t = useTranslations('dashboard.association.accounting');
  const tc = useTranslations('common');
  const locale = useLocale();
  const ids = useId();
  const [today] = useState(() => todayProp ?? parisToday());
  const { campaigns } = useCampaigns();
  const formatInfo = useExportFormatInfo(profiles ?? []);
  const runner = useExportRunner();
  const ready = summary !== null && profiles !== null && associationId !== null && defaultFormatKey !== null;

  const [settings, setSettings] = useState<ExportSettings | null>(() =>
    ready ? initialExportSettings(preset, summary.hasExports, defaultFormatKey, today) : null,
  );
  const [dupDismissed, setDupDismissed] = useState(() =>
    associationId ? readDuplicateWarningDismissed(associationId) : false,
  );
  const [editor, setEditor] = useState<{ profile: ExportProfileDto | null } | null>(null);
  const dialogRef = useRef<HTMLDivElement>(null);
  const editorOpenRef = useRef(false);
  editorOpenRef.current = editor !== null;
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  // Data still loading when opened (EXP-12 opens it from another page): initialise once everything is there.
  useEffect(() => {
    if (settings === null && ready) {
      setSettings(initialExportSettings(preset, summary.hasExports, defaultFormatKey, today));
    }
  }, [ready]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (associationId) setDupDismissed(readDuplicateWarningDismissed(associationId));
  }, [associationId]);

  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    dialogRef.current?.focus();
    return () => previous?.focus?.();
  }, []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      // The editor above handles its own keys (Escape is stopped there; Tab is trapped there).
      if (editorOpenRef.current) return;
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

  const hasExports = summary?.hasExports ?? false;
  const customError = settings ? customPeriodErrorCode(settings) : null;
  const baseline = settings && defaultFormatKey ? isBaselineExport(settings, hasExports, defaultFormatKey) : false;
  const request = useMemo(
    () => (settings && !customError ? buildExportRequest(settings, baseline) : null),
    [settings, customError, baseline],
  );
  const preview = useExportPreview(request);

  const update = (patch: Partial<ExportSettings>) => setSettings((s) => (s ? { ...s, ...patch } : s));
  const number = (n: number) => new Intl.NumberFormat(locale).format(n);

  const isBasicompta = settings ? apiFormatOfKey(settings.formatKey) === BASICOMPTA_FORMAT : false;
  // Fresh answer for the current settings: drives the export button and the alerts.
  const counted = !preview.isLoading && preview.data !== null && !customError ? preview.data : null;
  const count = counted?.count ?? 0;
  // Counter display: keeps the last answer during the debounce (no « … » flicker on each change), aria-busy marks it.
  const shownCount = !customError && preview.data !== null ? preview.data.count : null;
  const split = counted !== null && isBasicompta && counted.fileCount > 1;
  const zip = (settings?.withProofs ?? false) || split;
  const canExport = counted !== null && count > 0 && !runner.exporting;

  const doExport = async () => {
    if (!settings || !request || !canExport || !summary) return;
    const ok = await runner.run(request, {
      formatKey: settings.formatKey,
      rowsPerFile: summary.basicomptaRowsPerFile,
      expectedCount: count,
    });
    if (ok) {
      onExported(settings.formatKey);
      onClose();
    }
  };

  const dismissDuplicates = () => {
    if (associationId) writeDuplicateWarningDismissed(associationId);
    setDupDismissed(true);
  };

  const onEditorSaved = (profile: ExportProfileDto) => {
    update({ formatKey: formatKeyOfProfile(profile.id) });
    onProfilesChanged();
  };

  const onEditorDeleted = (profileId: string) => {
    setSettings((s) => (s && s.formatKey === formatKeyOfProfile(profileId) ? { ...s, formatKey: BASICOMPTA_FORMAT } : s));
    onProfilesChanged();
    onDefaultFormatReload();
  };

  const titleId = `${ids}-title`;
  const rowLabel = (key: string) => `${ids}-row-${key}`;
  const periodValues = periodLabelValues(today, locale);
  const lastExportDay = summary?.lastBaselineExport ? formatParisDate(summary.lastBaselineExport.createdAt, locale) : null;
  const sinceTip = t('newOperationsTip');

  const renderBody = () => {
    if (!settings || !summary) {
      if (loadFailed) {
        return (
          <p className="cm-table-error" role="alert" data-testid="export-modal-error">
            {tc('errors.serverError')}{' '}
            <button type="button" className="acx-link" onClick={onRetryLoad}>{t('exportModal.retry')}</button>
          </p>
        );
      }
      return (
        <div aria-busy="true" data-testid="export-modal-loading">
          <span className="sr-only">{t('exportModal.loading')}</span>
          <div className="acx-skel acx-skel-title" />
          <div className="acx-skel acx-skel-sub" />
        </div>
      );
    }
    return (
      <>
        <div className="acx-sum">
          <div className="acx-frow">
            <span className="acx-sum-k" id={rowLabel('type')}>{t('exportModal.rows.type')}</span>
            <div className="acx-frow-c">
              <div className="acx-seg" role="group" aria-labelledby={rowLabel('type')}>
                {TYPES.map((type) => (
                  <button
                    key={type}
                    type="button"
                    className={settings.type === type ? 'on' : undefined}
                    aria-pressed={settings.type === type}
                    onClick={() => update({ type })}
                  >
                    {t(`exportModal.types.${type}`)}
                  </button>
                ))}
              </div>
            </div>
          </div>
          <div className="acx-frow">
            <span className="acx-sum-k" id={rowLabel('campaign')}>{t('exportModal.rows.campaign')}</span>
            <div className="acx-frow-c">
              <select
                className="cm-fi"
                aria-labelledby={rowLabel('campaign')}
                value={settings.campaignId ?? ''}
                onChange={(e) => update({ campaignId: e.target.value || null })}
              >
                <option value="">{t('exportModal.allCampaigns')}</option>
                {campaigns.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
                {settings.campaignId && !campaigns.some((c) => c.id === settings.campaignId) && (
                  // Preset campaign while the list loads: keep it selected.
                  <option value={settings.campaignId}>{t('exportModal.loading')}</option>
                )}
              </select>
            </div>
          </div>
          <div className="acx-frow">
            <span className="acx-sum-k" id={rowLabel('period')}>
              {t('exportModal.rows.period')}
              {settings.period === ExportPeriod.SINCE && (
                <span className="tip acx-tip" tabIndex={0} role="img" aria-label={sinceTip} data-tip={sinceTip}>?</span>
              )}
            </span>
            <div className="acx-frow-c">
              <select
                className="cm-fi"
                aria-labelledby={rowLabel('period')}
                value={settings.period}
                onChange={(e) => update({ period: e.target.value as ExportPeriod })}
              >
                {hasExports && lastExportDay && (
                  <option value={ExportPeriod.SINCE}>{t('exportModal.periods.SINCE', { date: lastExportDay })}</option>
                )}
                <option value={ExportPeriod.LAST_MONTH}>
                  {t('exportModal.periods.LAST_MONTH', { month: periodValues.month, year: periodValues.monthYear })}
                </option>
                <option value={ExportPeriod.YEAR}>{t('exportModal.periods.YEAR', { year: periodValues.year })}</option>
                <option value={ExportPeriod.ALL}>{t('exportModal.periods.ALL')}</option>
                <option value={ExportPeriod.CUSTOM}>{t('exportModal.periods.CUSTOM')}</option>
              </select>
              {settings.period === ExportPeriod.CUSTOM && (
                <div className="frow acx-dates">
                  <input
                    type="date"
                    className="cm-fi"
                    aria-label={t('exportModal.customFrom')}
                    value={settings.from}
                    onChange={(e) => update({ from: e.target.value })}
                  />
                  <input
                    type="date"
                    className="cm-fi"
                    aria-label={t('exportModal.customTo')}
                    value={settings.to}
                    onChange={(e) => update({ to: e.target.value })}
                  />
                </div>
              )}
            </div>
          </div>
          <div className="acx-frow">
            <span className="acx-sum-k" id={rowLabel('format')}>{t('exportModal.rows.format')}</span>
            <div className="acx-frow-c">
              <div className="acx-fmts" role="radiogroup" aria-labelledby={rowLabel('format')}>
                {[BASICOMPTA_FORMAT, ...(profiles ?? []).map((p) => formatKeyOfProfile(p.id))].map((key) => {
                  const info = formatInfo(key);
                  const on = settings.formatKey === key;
                  return (
                    <label key={key} className={`acx-fmt${on ? ' on' : ''}`}>
                      <input
                        type="radio"
                        name={`${ids}-format`}
                        checked={on}
                        onChange={() => update({ formatKey: key })}
                      />
                      <span className="acx-fmt-b">
                        <b>{info.icon} {info.name}</b>
                        <small>{info.description}</small>
                      </span>
                      {info.profile && (
                        <button
                          type="button"
                          className="acx-link acx-fmt-edit"
                          aria-label={t('exportModal.editTitle', { name: info.name })}
                          onClick={(e) => {
                            e.preventDefault();
                            setEditor({ profile: info.profile });
                          }}
                        >
                          {t('exportModal.edit')}
                        </button>
                      )}
                    </label>
                  );
                })}
                <button type="button" className="acx-fmt-new" onClick={() => setEditor({ profile: null })}>
                  ＋ {t('exportModal.createFormat')}
                </button>
              </div>
            </div>
          </div>
        </div>
        <div className="acx-count" aria-live="polite" aria-busy={preview.isLoading}>
          <b>{shownCount !== null ? number(shownCount) : '…'}</b>
          <span>{t('exportModal.countLabel', { count: shownCount ?? 0 })}</span>
        </div>
        {customError && (
          <div className="alert alert-error acx-inline-alert" role="alert">
            <span className="alert-icon">⚠️</span><span>{tc(`accountingExportErrors.${customError}`)}</span>
          </div>
        )}
        {!customError && preview.errorKey && (
          <div className="alert alert-error acx-inline-alert" role="alert">
            <span className="alert-icon">⚠️</span>
            <span>
              {preview.errorKey.startsWith('accountingExportErrors.')
                ? tc(preview.errorKey)
                : t('exportModal.previewError')}{' '}
              <button type="button" className="acx-link" onClick={preview.retry}>{t('exportModal.retry')}</button>
            </span>
          </div>
        )}
        {counted && count === 0 && (
          <div className="alert alert-info acx-inline-alert">
            <span className="alert-icon">✓</span>
            <span>{t(settings.period === ExportPeriod.SINCE ? 'exportModal.nothingSince' : 'exportModal.nothing')}</span>
          </div>
        )}
        {split && (
          <div className="alert alert-warning acx-inline-alert">
            <span className="alert-icon">📦</span>
            <span>{t.rich('basicomptaSplit', { parts: counted.fileCount, b: (chunks) => <b>{chunks}</b> })}</span>
          </div>
        )}
        {settings.type !== ExportOperationType.OUT && !dupDismissed && count > 0 && (
          <div className="alert alert-warning acx-inline-alert" data-testid="duplicates-warning">
            <span className="alert-icon">⚠️</span>
            <span>
              {t('exportModal.duplicates')}{' '}
              <button type="button" className="acx-link" onClick={dismissDuplicates}>{t('exportModal.dismiss')}</button>
            </span>
          </div>
        )}
        <details className="acx-opts">
          <summary>{t('exportModal.moreOptions')}</summary>
          <label className="acx-check">
            <input
              type="checkbox"
              checked={settings.withProofs}
              onChange={(e) => update({ withProofs: e.target.checked })}
            />
            <span>
              {t('exportModal.withProofs')}
              <small>{t('exportModal.withProofsHint')}</small>
            </span>
          </label>
        </details>
      </>
    );
  };

  const buttonLabel = counted
    ? t(zip ? 'exportModal.exportButtonZip' : 'exportModal.exportButton', { count })
    : t('exportModal.exportButtonPending');

  return createPortal(
    <>
      <div className="ov on" onClick={(e) => { if (e.target === e.currentTarget) onClose(); }}>
        <div
          ref={dialogRef}
          className="mod mod-sm"
          role="dialog"
          aria-modal="true"
          aria-labelledby={titleId}
          tabIndex={-1}
        >
          <div className="mod-h">
            <h3 id={titleId}>{t('exportModal.title')}</h3>
            <button type="button" className="mod-x" aria-label={t('exportModal.close')} onClick={onClose}>×</button>
          </div>
          <div className="mod-b">{renderBody()}</div>
          <div className="mod-f">
            <button type="button" className="btn btn-secondary btn-sm" onClick={onClose}>{t('exportModal.cancel')}</button>
            <button
              type="button"
              className="btn btn-primary btn-sm"
              disabled={!canExport}
              aria-busy={runner.exporting}
              onClick={() => void doExport()}
            >
              ⬇ {buttonLabel}
            </button>
          </div>
        </div>
      </div>
      {associationId && (
        <ExportProfileEditor
          open={editor !== null}
          profile={editor?.profile ?? null}
          profiles={profiles ?? []}
          associationId={associationId}
          onClose={() => setEditor(null)}
          onSaved={onEditorSaved}
          onDeleted={onEditorDeleted}
          onStale={onProfilesChanged}
        />
      )}
    </>,
    document.body,
  );
}
