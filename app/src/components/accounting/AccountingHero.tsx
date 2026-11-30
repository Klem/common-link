'use client';

import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { useLocale, useTranslations } from 'next-intl';
import type { AccountingResource } from '@/hooks/accounting/useAccountingResource';
import { useExportFormatInfo } from '@/hooks/accounting/useExportFormatInfo';
import { useExportRunner } from '@/hooks/accounting/useExportRunner';
import { downloadExportFile, saveDownloadedFile } from '@/lib/api/accounting';
import {
  AccountingHeroState,
  exportPartCount,
  firstExportRequest,
  formatParisDate,
  heroStateOf,
  quickExportRequest,
  type ExportPreset,
} from '@/lib/accountingExport';
import { formatKeyOfProfile } from '@/lib/accountingPreferences';
import { useToastStore } from '@/stores/toastStore';
import {
  BASICOMPTA_FORMAT,
  ExportPeriod,
  type AccountingSummaryDto,
  type ExportProfileDto,
} from '@/types/accounting';
import { ExportProfileEditor } from './ExportProfileEditor';

/** Props of {@link AccountingHero}. */
export interface AccountingHeroProps {
  /** Page summary (`useAccountingSummary()`, loaded once by the page). */
  summary: AccountingResource<AccountingSummaryDto>;
  /** The association's custom formats (`useExportProfiles()`, loaded once by the page). */
  profiles: AccountingResource<ExportProfileDto[]>;
  /** Association profile id, null while loading. */
  associationId: string | null;
  /** True when the association profile failed to load. */
  associationFailed: boolean;
  /** Resolved default format key (`useDefaultExportFormat().formatKey`), null while it cannot be resolved yet. */
  defaultFormatKey: string | null;
  /** The menu picked another default format. */
  onDefaultFormatChange: (key: string) => void;
  /** The editor deleted a format (the stored default may have fallen back to BasiCompta): re-read it. */
  onDefaultFormatReload: () => void;
  /** Opens the export window, optionally preset (« Choisir une campagne… », « Modifier » of the first export). */
  onOpenExport: (preset?: ExportPreset) => void;
  /** Opens « Tous les exports ». */
  onOpenHistory: () => void;
  /** An export succeeded (file saved, toast shown): refresh the page; first export → `formatKey` becomes the default. */
  onExported: (formatKey: string) => void;
  /** « Réessayer » of the error state: reload what failed. */
  onRetry: () => void;
}

/**
 * Action banner of the accounting page (mock-up `renderHero` / `renderFirst`, l.762-854), in six states:
 * - `loading` (skeleton), `error` (« Réessayer »), `empty` (no operation at all);
 * - `first` (never exported): guided first export in three steps — pick BasiCompta or a custom format (the format
 *   editor opens and comes back with it), recap with « Modifier » (export window preset on « depuis le début » and
 *   the picked format), export button disabled until a format is picked; the export makes that format the default;
 * - `new`: « N nouvelles opérations depuis votre dernier export » (tooltip, sprint §0.4), split button: one-click
 *   export (since the last export, both directions, every campaign, default format, reference export) and a ▾ menu
 *   of formats (`menuitemradio`, picking one changes the default, not exporting) + « Choisir une campagne, une
 *   période ou un format… »; BasiCompta split alert when the new operations need several files;
 * - `uptodate`: « Tout est à jour » + « Faire un autre export… ».
 * `new` and `uptodate` end with the last reference export (re-download) and « Tous les exports ».
 *
 * The menu closes on an outside click, Escape (focus back on ▾) and Tab; arrows / Home / End move between items.
 *
 * The export buttons stay disabled while an export runs and until the summary it triggers is reloaded: a second
 * one-click export on the stale counters would only get a 422 `EXPORT_NO_OPERATIONS`.
 *
 * Screen readers: state changes are announced by a visually hidden `role="status"` holding the current headline,
 * not by a live region around the whole banner — the formats menu lives in the banner and its opening must not be
 * announced.
 */
export function AccountingHero(props: AccountingHeroProps) {
  const {
    summary, profiles, associationId, associationFailed, defaultFormatKey,
    onDefaultFormatChange, onDefaultFormatReload, onOpenExport, onOpenHistory, onExported, onRetry,
  } = props;
  const t = useTranslations('dashboard.association.accounting');
  const locale = useLocale();
  const addToast = useToastStore((s) => s.addToast);
  // Format just created from the first export: shown at once, before the formats refetch lands.
  const [createdProfile, setCreatedProfile] = useState<ExportProfileDto | null>(null);
  const knownProfiles = useMemo(() => {
    const list = profiles.data ?? [];
    return createdProfile && !list.some((p) => p.id === createdProfile.id) ? [...list, createdProfile] : list;
  }, [profiles.data, createdProfile]);
  const formatInfo = useExportFormatInfo(knownProfiles);
  const runner = useExportRunner();
  const [menuOpen, setMenuOpen] = useState(false);
  const [firstPick, setFirstPick] = useState<string | null>(null);
  const [editor, setEditor] = useState<{ profile: ExportProfileDto | null } | null>(null);
  const splitRef = useRef<HTMLDivElement>(null);
  const toggleRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);

  const state = heroStateOf({
    summary: summary.data,
    failed: (!!summary.error && !summary.data) || (!!profiles.error && !profiles.data) || associationFailed,
    formatsReady: defaultFormatKey !== null,
  });

  /** Items of the open menu, in order (format radios, then « Choisir une campagne… »). */
  const menuItems = () =>
    Array.from(menuRef.current?.querySelectorAll<HTMLElement>('[role^="menuitem"]') ?? []);

  // Outside click closes the menu.
  useEffect(() => {
    if (!menuOpen) return;
    const onDown = (e: MouseEvent) => {
      if (splitRef.current && !splitRef.current.contains(e.target as Node)) setMenuOpen(false);
    };
    document.addEventListener('mousedown', onDown);
    return () => document.removeEventListener('mousedown', onDown);
  }, [menuOpen]);

  // Opening the menu focuses the current format.
  useEffect(() => {
    if (!menuOpen || !menuRef.current) return;
    const items = menuItems();
    (items.find((el) => el.getAttribute('aria-checked') === 'true') ?? items[0])?.focus();
  }, [menuOpen]);

  const closeMenu = (focusToggle: boolean) => {
    setMenuOpen(false);
    if (focusToggle) toggleRef.current?.focus();
  };

  const onMenuKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const items = menuItems();
    const index = items.indexOf(document.activeElement as HTMLElement);
    const target = {
      ArrowDown: items[(index + 1) % items.length],
      ArrowUp: items[(index - 1 + items.length) % items.length],
      Home: items[0],
      End: items[items.length - 1],
    }[e.key];
    if (target) {
      e.preventDefault();
      target.focus();
      return;
    }
    if (e.key === 'Escape') {
      e.preventDefault();
      e.stopPropagation();
      closeMenu(true);
    } else if (e.key === 'Tab') {
      setMenuOpen(false);
    }
  };

  const pickFormat = (key: string) => {
    closeMenu(true);
    onDefaultFormatChange(key);
    addToast('success', 'accountingFormatChosen', { name: formatInfo(key).name });
  };

  const openExportFromMenu = () => {
    // Focus on ▾ first: the export window records it and gives it back on close (the menu item unmounts).
    closeMenu(true);
    onOpenExport();
  };

  const quickExport = async () => {
    if (!summary.data || !defaultFormatKey) return;
    const ok = await runner.run(quickExportRequest(defaultFormatKey), {
      formatKey: defaultFormatKey,
      rowsPerFile: summary.data.basicomptaRowsPerFile,
      expectedCount: summary.data.newCount,
    });
    if (ok) onExported(defaultFormatKey);
  };

  const firstExport = async () => {
    if (!summary.data || !firstPick) return;
    const ok = await runner.run(firstExportRequest(firstPick), {
      formatKey: firstPick,
      rowsPerFile: summary.data.basicomptaRowsPerFile,
      expectedCount: summary.data.totalCount,
      firstGuided: true,
    });
    if (ok) onExported(firstPick);
  };

  const redownloadLast = async () => {
    const last = summary.data?.lastBaselineExport;
    if (!last) return;
    try {
      saveDownloadedFile(await downloadExportFile(last.id, last.fileName));
    } catch {
      addToast('error', 'accountingExportErrors.download');
    }
  };

  /** An export runs, or the summary it refreshes is reloading (its counters are stale until then). */
  const exportBusy = runner.exporting || summary.isLoading;

  /** Headline of the current state, announced by the status region (empty while loading). */
  const announcement = (): string => {
    const data = summary.data;
    switch (state) {
      case AccountingHeroState.LOADING: return '';
      case AccountingHeroState.ERROR: return t('hero.loadErrorTitle');
      case AccountingHeroState.EMPTY: return t('hero.emptyTitle');
      case AccountingHeroState.FIRST: return t('hero.first.title');
      case AccountingHeroState.NEW: return t('hero.newTitle', { count: data?.newCount ?? 0 });
      default: return t('hero.upToDateTitle');
    }
  };

  const tip = t('newOperationsTip');
  const tipBadge = <span className="tip acx-tip" tabIndex={0} role="img" aria-label={tip} data-tip={tip}>?</span>;
  const number = (n: number) => new Intl.NumberFormat(locale).format(n);

  const renderFoot = (data: AccountingSummaryDto) => {
    const last = data.lastBaselineExport;
    if (!last) return null;
    return (
      <div className="acx-hero-foot">
        <span>
          {t.rich('hero.foot', {
            date: formatParisDate(last.createdAt, locale),
            count: last.operationCount,
            format: last.formatName,
            b: (chunks) => <b>{chunks}</b>,
          })}
        </span>
        <span aria-hidden="true">—</span>
        <button type="button" className="acx-link" onClick={() => void redownloadLast()}>{t('hero.redownload')}</button>
        <span aria-hidden="true">·</span>
        <button type="button" className="acx-link" onClick={onOpenHistory}>{t('hero.allExports')}</button>
      </div>
    );
  };

  const renderFirst = (data: AccountingSummaryDto) => {
    const picked = firstPick !== null;
    const customPicked = picked && firstPick !== BASICOMPTA_FORMAT;
    const customInfo = customPicked ? formatInfo(firstPick) : null;
    return (
      <>
        <div className="acx-hero-row">
          <div className="acx-hero-main">
            <div className="acx-hero-ic" aria-hidden="true">👋</div>
            <div>
              <h2>{t('hero.first.title')}</h2>
              <div className="acx-hero-sub">{t('hero.first.subtitle')}</div>
            </div>
          </div>
        </div>
        <div className="acx-steps">
          <div className="acx-stepline">
            <span className={`acx-step${picked ? ' done' : ''}`} aria-hidden="true">{picked ? '✓' : '1'}</span>
            <div className="acx-stepline-b">
              <div className="acx-stepline-t">{t('hero.first.step1')}</div>
              <div className="acx-choice acx-choice-2">
                <button
                  type="button"
                  className={firstPick === BASICOMPTA_FORMAT ? 'on' : undefined}
                  aria-pressed={firstPick === BASICOMPTA_FORMAT}
                  onClick={() => setFirstPick(BASICOMPTA_FORMAT)}
                >
                  <span className="acx-ico" aria-hidden="true">📘</span>
                  <b>{t('hero.first.basicomptaTitle')}</b>
                  <span>{t('hero.first.basicomptaText')}</span>
                </button>
                <button
                  type="button"
                  className={customPicked ? 'on' : undefined}
                  aria-pressed={customPicked}
                  onClick={() => setEditor({ profile: customInfo?.profile ?? null })}
                >
                  <span className="acx-ico" aria-hidden="true">🛠️</span>
                  <b>{customInfo ? t('hero.first.customPickedTitle', { name: customInfo.name }) : t('hero.first.customTitle')}</b>
                  <span>
                    {customInfo
                      ? t.rich('hero.first.customPickedText', {
                          description: customInfo.description,
                          u: (chunks) => <u>{chunks}</u>,
                        })
                      : t('hero.first.customText')}
                  </span>
                </button>
              </div>
              {firstPick === BASICOMPTA_FORMAT && (
                <p className="acx-step-tip"><span aria-hidden="true">💡</span> {t('hero.first.duplicatesTip')}</p>
              )}
            </div>
          </div>
          <div className="acx-stepline">
            <span className={`acx-step${picked ? ' done' : ' todo'}`} aria-hidden="true">2</span>
            <div className="acx-stepline-b">
              <div className="acx-stepline-t acx-tight">{t('hero.first.step2')}</div>
              <div className="acx-recap">
                {t.rich('hero.first.recap', { count: data.totalCount, b: (chunks) => <b>{chunks}</b> })}
                {picked && (
                  <>
                    {' · '}
                    <button
                      type="button"
                      className="acx-link"
                      onClick={() => onOpenExport({ period: ExportPeriod.ALL, formatKey: firstPick })}
                    >
                      {t('hero.first.modify')}
                    </button>
                  </>
                )}
              </div>
            </div>
          </div>
          <div className="acx-stepline">
            <span className={`acx-step${picked ? '' : ' todo'}`} aria-hidden="true">3</span>
            <div className="acx-stepline-b">
              <button
                type="button"
                className="btn btn-primary"
                disabled={!picked || exportBusy}
                aria-busy={exportBusy}
                onClick={() => void firstExport()}
              >
                ⬇ {t('hero.first.exportButton', { count: data.totalCount })}
              </button>
              {!picked && <span className="acx-step-hint">{t('hero.first.pickFirst')}</span>}
            </div>
          </div>
        </div>
      </>
    );
  };

  const renderNew = (data: AccountingSummaryDto, formatKey: string) => {
    const parts = exportPartCount(formatKey, data.newCount, data.basicomptaRowsPerFile);
    const keys = [BASICOMPTA_FORMAT, ...(profiles.data ?? []).map((p) => formatKeyOfProfile(p.id))];
    return (
      <>
        <div className="acx-hero-row">
          <div className="acx-hero-main">
            <div className="acx-hero-ic" aria-hidden="true">🆕</div>
            <div>
              <h2>{t('hero.newTitle', { count: data.newCount })}{tipBadge}</h2>
              <div className="acx-hero-sub">{t('hero.newDetail', { donations: data.newIn, payouts: data.newOut })}</div>
            </div>
          </div>
          <div className="acx-split" ref={splitRef}>
            <button
              type="button"
              className="btn btn-primary"
              disabled={exportBusy}
              aria-busy={exportBusy}
              onClick={() => void quickExport()}
            >
              ⬇ {t('hero.exportFor', { format: formatInfo(formatKey).name })}
            </button>
            <button
              ref={toggleRef}
              type="button"
              className="btn btn-primary acx-split-more"
              aria-label={t('hero.changeFormat')}
              aria-haspopup="menu"
              aria-expanded={menuOpen}
              onClick={() => setMenuOpen((o) => !o)}
            >
              ▾
            </button>
            <div
              ref={menuRef}
              className={`acx-menu${menuOpen ? ' on' : ''}`}
              role="menu"
              aria-label={t('hero.menuLabel')}
              onKeyDown={onMenuKeyDown}
            >
              {menuOpen && (
                <>
                  {keys.map((key) => {
                    const info = formatInfo(key);
                    const on = key === formatKey;
                    return (
                      <button
                        key={key}
                        type="button"
                        role="menuitemradio"
                        aria-checked={on}
                        tabIndex={-1}
                        className={`acx-mi${on ? ' on' : ''}`}
                        onClick={() => pickFormat(key)}
                      >
                        <span className="acx-mi-ck" aria-hidden="true">{on ? '✓' : ''}</span>
                        <span>
                          {info.icon} {info.name}
                          <small>{info.description}</small>
                        </span>
                      </button>
                    );
                  })}
                  <div className="acx-menu-sep" role="separator" />
                  <button type="button" role="menuitem" tabIndex={-1} onClick={openExportFromMenu}>
                    {t('hero.moreSettings')}
                    <small>{t('hero.moreSettingsHint')}</small>
                  </button>
                </>
              )}
            </div>
          </div>
        </div>
        {parts > 1 && (
          <div className="acx-big">
            <span aria-hidden="true">📦</span>{' '}
            {t.rich('basicomptaSplit', { parts, b: (chunks) => <b>{chunks}</b> })}
          </div>
        )}
        {renderFoot(data)}
      </>
    );
  };

  const renderUpToDate = (data: AccountingSummaryDto) => (
    <>
      <div className="acx-hero-row">
        <div className="acx-hero-main">
          <div className="acx-hero-ic ok" aria-hidden="true">✓</div>
          <div>
            <h2>{t('hero.upToDateTitle')}</h2>
            <div className="acx-hero-sub">
              {t('hero.upToDateText', {
                date: data.lastBaselineExport ? formatParisDate(data.lastBaselineExport.createdAt, locale) : '',
              })}
            </div>
          </div>
        </div>
        <button type="button" className="btn btn-secondary" onClick={() => onOpenExport()}>
          {t('hero.anotherExport')}
        </button>
      </div>
      {renderFoot(data)}
    </>
  );

  const renderContent = () => {
    const data = summary.data;
    switch (state) {
      case AccountingHeroState.LOADING:
        return (
          <div className="acx-hero-row" aria-busy="true" data-testid="accounting-hero-loading">
            <div className="acx-hero-main">
              <div className="acx-hero-ic muted" />
              <div className="acx-grow">
                <div className="acx-skel acx-skel-title" />
                <div className="acx-skel acx-skel-sub" />
              </div>
            </div>
          </div>
        );
      case AccountingHeroState.ERROR:
        return (
          <div className="acx-hero-row">
            <div className="acx-hero-main">
              <div className="acx-hero-ic muted" aria-hidden="true">⚠️</div>
              <div>
                <h2>{t('hero.loadErrorTitle')}</h2>
                <div className="acx-hero-sub">{t('hero.loadErrorText')}</div>
              </div>
            </div>
            <button type="button" className="btn btn-secondary" onClick={onRetry}>{t('hero.retry')}</button>
          </div>
        );
      case AccountingHeroState.EMPTY:
        return (
          <div className="acx-hero-row">
            <div className="acx-hero-main">
              <div className="acx-hero-ic muted" aria-hidden="true">📒</div>
              <div>
                <h2>{t('hero.emptyTitle')}</h2>
                <div className="acx-hero-sub">{t('hero.emptyText')}</div>
              </div>
            </div>
          </div>
        );
      case AccountingHeroState.FIRST:
        return renderFirst(data!);
      case AccountingHeroState.NEW:
        return renderNew(data!, defaultFormatKey!);
      default:
        return renderUpToDate(data!);
    }
  };

  return (
    <section className="acx-hero" data-testid="accounting-hero" data-state={state}>
      <p className="sr-only" role="status" data-testid="accounting-hero-status">{announcement()}</p>
      {renderContent()}
      {associationId && (
        <ExportProfileEditor
          open={editor !== null}
          profile={editor?.profile ?? null}
          profiles={profiles.data ?? []}
          associationId={associationId}
          onClose={() => setEditor(null)}
          onSaved={(profile) => {
            setCreatedProfile(profile);
            setFirstPick(formatKeyOfProfile(profile.id));
            void profiles.refetch();
          }}
          onDeleted={(profileId) => {
            setFirstPick((pick) => (pick === formatKeyOfProfile(profileId) ? null : pick));
            void profiles.refetch();
            onDefaultFormatReload();
          }}
          onStale={() => void profiles.refetch()}
        />
      )}
    </section>
  );
}
