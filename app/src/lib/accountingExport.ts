import { httpStatusOf } from '@/lib/api/helloasso';
import { problemCodeOf } from '@/lib/api/accounting';
import { chartWindow } from '@/lib/accountingChart';
import { apiFormatOfKey } from '@/lib/accountingPreferences';
import {
  AccountingExportErrorCode,
  BASICOMPTA_FORMAT,
  ChartScale,
  ExportOperationType,
  ExportPeriod,
  SortDirection,
  type AccountingExportHistoryDto,
  type AccountingExportRequest,
  type AccountingSummaryDto,
} from '@/types/accounting';

/**
 * Pure logic of the export side of the accounting page (EXP-11): action banner state, export window settings,
 * reference-export (« baseline ») rule, error mapping, dates and history sort. Kept free of React so that every rule
 * is unit-tested.
 */

/** Time zone of every accounting date (sprint §0.2). */
const PARIS = 'Europe/Paris';

// ── Action banner ─────────────────────────────────────────────────────────────

/** State of the action banner (mock-up `renderHero`, l.762-854). */
export const AccountingHeroState = {
  LOADING: 'loading',
  ERROR: 'error',
  EMPTY: 'empty',
  FIRST: 'first',
  NEW: 'new',
  UP_TO_DATE: 'uptodate',
} as const;
export type AccountingHeroState = (typeof AccountingHeroState)[keyof typeof AccountingHeroState];

/** What the banner state depends on: the summary and the browser preference inputs. */
export interface HeroStateInput {
  summary: AccountingSummaryDto | null;
  /** True when the summary, the formats or the association failed to load (and nothing is shown yet). */
  failed: boolean;
  /** True once the formats and the association are loaded (the default format can be resolved). */
  formatsReady: boolean;
}

/**
 * State of the action banner. `loading` is decided on missing data, not on `isLoading`, so that the refetch after an
 * export keeps the banner in place instead of flashing the skeleton.
 *
 * Order: error → loading → empty (no operation at all) → first (never exported) → new (operations never exported)
 * → up to date.
 */
export function heroStateOf({ summary, failed, formatsReady }: HeroStateInput): AccountingHeroState {
  if (failed) return AccountingHeroState.ERROR;
  if (!summary || !formatsReady) return AccountingHeroState.LOADING;
  if (summary.totalCount === 0) return AccountingHeroState.EMPTY;
  if (!summary.hasExports) return AccountingHeroState.FIRST;
  return summary.newCount > 0 ? AccountingHeroState.NEW : AccountingHeroState.UP_TO_DATE;
}

/**
 * Number of BasiCompta files an export of `count` operations produces (the server splits beyond `rowsPerFile`).
 * Always 1 for a custom format.
 *
 * @param formatKey format key (`basicompta` or `p:<id>`).
 * @param count operations exported.
 * @param rowsPerFile `summary.basicomptaRowsPerFile` (server constant, never duplicated here).
 */
export function exportPartCount(formatKey: string, count: number, rowsPerFile: number): number {
  if (apiFormatOfKey(formatKey) !== BASICOMPTA_FORMAT || count <= 0 || rowsPerFile <= 0) return count > 0 ? 1 : 0;
  return Math.ceil(count / rowsPerFile);
}

// ── Export window settings ───────────────────────────────────────────────────

/**
 * Preset of the export window: every field is optional and stays editable (mock-up `openExport(pre)`). Used by the
 * banner's « Modifier » of the first export (`{period: ALL, formatKey}`) and by EXP-12's « Exporter cette campagne »
 * (`{campaignId, type: OUT, period: ALL}`).
 */
export interface ExportPreset {
  /** One campaign; every campaign when null / absent. */
  campaignId?: string | null;
  type?: ExportOperationType;
  /** `SINCE` falls back to `ALL` while the association never exported (the option does not exist then). */
  period?: ExportPeriod;
  /** Format key (`basicompta` or `p:<profileId>`); the default format when absent. */
  formatKey?: string;
  /** First day of a CUSTOM period (ISO); the default range when absent. */
  from?: string;
  /** Last day of a CUSTOM period (ISO); the default range when absent. */
  to?: string;
}

/** Settings of the export window. */
export interface ExportSettings {
  type: ExportOperationType;
  campaignId: string | null;
  period: ExportPeriod;
  /** Format key (`basicompta` or `p:<profileId>`). */
  formatKey: string;
  /** First day of a CUSTOM period (ISO `yyyy-MM-dd`), kept when another period is chosen. */
  from: string;
  /** Last day of a CUSTOM period (ISO `yyyy-MM-dd`). */
  to: string;
  withProofs: boolean;
}

/**
 * Default range of « Dates personnalisées » (sprint Q4): the 1st day of month M-2 to today (Europe/Paris).
 *
 * @param today Europe/Paris day (`parisToday`).
 */
export function defaultCustomRange(today: string): { from: string; to: string } {
  return { from: chartWindow(ChartScale.MONTH, -2, today).from, to: today };
}

/**
 * Initial settings of the export window: the preset, then the defaults (both directions, every campaign, « depuis
 * votre dernier export » once an export exists, « depuis le début » otherwise, the default format, no proofs).
 *
 * @param preset optional preset.
 * @param hasExports `summary.hasExports`.
 * @param defaultFormatKey resolved default format key.
 * @param today Europe/Paris day.
 */
export function initialExportSettings(
  preset: ExportPreset | null | undefined,
  hasExports: boolean,
  defaultFormatKey: string,
  today: string,
): ExportSettings {
  const range = defaultCustomRange(today);
  const fallbackPeriod = hasExports ? ExportPeriod.SINCE : ExportPeriod.ALL;
  const period = preset?.period === ExportPeriod.SINCE && !hasExports ? ExportPeriod.ALL : preset?.period ?? fallbackPeriod;
  return {
    type: preset?.type ?? ExportOperationType.BOTH,
    campaignId: preset?.campaignId ?? null,
    period,
    formatKey: preset?.formatKey ?? defaultFormatKey,
    from: preset?.from ?? range.from,
    to: preset?.to ?? range.to,
    withProofs: false,
  };
}

/**
 * Whether an export is a reference export (sprint §0.4, mock-up `doExport` l.1114-1119): every export while the
 * association never exported; afterwards only « since the last export » + both directions + every campaign + the
 * default format. Sent as `baseline` to the preview and to the export: the server replays the first three conditions
 * (422 `EXPORT_BASELINE_NOT_ALLOWED`) and forces a baseline on the first export; the format one is a browser
 * preference it never sees.
 */
export function isBaselineExport(settings: ExportSettings, hasExports: boolean, defaultFormatKey: string): boolean {
  if (!hasExports) return true;
  return settings.period === ExportPeriod.SINCE
    && settings.type === ExportOperationType.BOTH
    && settings.campaignId === null
    && settings.formatKey === defaultFormatKey;
}

/**
 * Client mirror (rule 8) of the server's CUSTOM period checks: both days required, start not after end.
 *
 * @return the `AccountingExportErrorCode` the server would answer, null when the period is valid or not CUSTOM.
 */
export function customPeriodErrorCode(settings: ExportSettings): AccountingExportErrorCode | null {
  if (settings.period !== ExportPeriod.CUSTOM) return null;
  if (!settings.from || !settings.to) return AccountingExportErrorCode.PERIOD_DATES_REQUIRED;
  return settings.from > settings.to ? AccountingExportErrorCode.PERIOD_DATES_INVERTED : null;
}

/**
 * Request of the preview and of the export: API format value (bare profile id), `from` / `to` only for CUSTOM.
 *
 * @param settings window settings.
 * @param baseline {@link isBaselineExport}.
 */
export function buildExportRequest(settings: ExportSettings, baseline: boolean): AccountingExportRequest {
  const custom = settings.period === ExportPeriod.CUSTOM;
  return {
    format: apiFormatOfKey(settings.formatKey),
    type: settings.type,
    campaignId: settings.campaignId,
    period: settings.period,
    from: custom ? settings.from : null,
    to: custom ? settings.to : null,
    withProofs: settings.withProofs,
    baseline,
  };
}

/**
 * Request of the banner's one-click export (mock-up `quickExport`): since the last export, both directions, every
 * campaign, the default format, reference export.
 */
export function quickExportRequest(defaultFormatKey: string): AccountingExportRequest {
  return {
    format: apiFormatOfKey(defaultFormatKey),
    type: ExportOperationType.BOTH,
    campaignId: null,
    period: ExportPeriod.SINCE,
    from: null,
    to: null,
    withProofs: false,
    baseline: true,
  };
}

/**
 * Request of the guided first export (mock-up `firstExport`): every operation since the beginning, both directions,
 * every campaign, the picked format (the server makes it a reference export).
 */
export function firstExportRequest(formatKey: string): AccountingExportRequest {
  return {
    format: apiFormatOfKey(formatKey),
    type: ExportOperationType.BOTH,
    campaignId: null,
    period: ExportPeriod.ALL,
    from: null,
    to: null,
    withProofs: false,
    baseline: true,
  };
}

// ── Errors ───────────────────────────────────────────────────────────────────

/**
 * i18n key (namespace `common`) explaining a refused export, preview or re-download: one message per
 * `AccountingExportErrorCode`, 404 (format, campaign or export gone), network error, anything else generic.
 * The export calls are silent (no interceptor toast): the caller shows this message.
 */
export function exportErrorKey(error: unknown): string {
  const code = problemCodeOf(error);
  if (code && (Object.values(AccountingExportErrorCode) as string[]).includes(code)) {
    return `accountingExportErrors.${code}`;
  }
  const status = httpStatusOf(error);
  if (status === null) return 'errors.networkError';
  if (status === 404) return 'accountingExportErrors.notFound';
  return 'errors.serverError';
}

// ── Dates ────────────────────────────────────────────────────────────────────

/**
 * Formats an instant as a Europe/Paris numeric date (`04/11/2026`), whatever the browser's time zone.
 *
 * @param instant ISO date-time.
 * @param locale active locale.
 */
export function formatParisDate(instant: string, locale: string): string {
  return new Intl.DateTimeFormat(locale, {
    day: '2-digit', month: '2-digit', year: 'numeric', timeZone: PARIS,
  }).format(new Date(instant));
}

/**
 * Formats an instant as a Europe/Paris date and time (`04/11/2026 09:12`, history table).
 *
 * @param instant ISO date-time.
 * @param locale active locale.
 */
export function formatParisDateTime(instant: string, locale: string): string {
  const date = new Date(instant);
  const time = new Intl.DateTimeFormat(locale, { hour: '2-digit', minute: '2-digit', hour12: false, timeZone: PARIS })
    .format(date);
  return `${formatParisDate(instant, locale)} ${time}`;
}

/**
 * Values of the period option labels: the real previous month (« octobre 2026 ») and the current year.
 *
 * @param today Europe/Paris day.
 * @param locale active locale.
 */
export function periodLabelValues(today: string, locale: string): { month: string; monthYear: number; year: number } {
  const previous = chartWindow(ChartScale.MONTH, -1, today).from;
  const [y, m] = previous.split('-').map(Number);
  const month = new Intl.DateTimeFormat(locale, { month: 'long', timeZone: 'UTC' }).format(new Date(Date.UTC(y, m - 1, 1)));
  return { month, monthYear: y, year: Number(today.slice(0, 4)) };
}

// ── History ──────────────────────────────────────────────────────────────────

/** Sortable column of the export history (sprint Q1). */
export const ExportHistorySortKey = {
  DATE: 'date',
  FORMAT: 'format',
  OPERATIONS: 'operations',
} as const;
export type ExportHistorySortKey = (typeof ExportHistorySortKey)[keyof typeof ExportHistorySortKey];

/** First direction of a history column: newest / largest first, A→Z for the format. */
export function historyDefaultDirection(key: ExportHistorySortKey): SortDirection {
  return key === ExportHistorySortKey.FORMAT ? SortDirection.ASC : SortDirection.DESC;
}

/**
 * Sorts the whole export history (loaded unpaginated): date, format name (case-insensitive) or operation count, ties
 * broken by date, newest first. Returns a new array.
 */
export function sortExportHistory(
  rows: readonly AccountingExportHistoryDto[],
  key: ExportHistorySortKey,
  dir: SortDirection,
): AccountingExportHistoryDto[] {
  const sign = dir === SortDirection.ASC ? 1 : -1;
  const byDateDesc = (a: AccountingExportHistoryDto, b: AccountingExportHistoryDto) =>
    Date.parse(b.createdAt) - Date.parse(a.createdAt);
  const compare = (a: AccountingExportHistoryDto, b: AccountingExportHistoryDto): number => {
    switch (key) {
      case ExportHistorySortKey.FORMAT:
        return a.formatName.localeCompare(b.formatName, undefined, { sensitivity: 'base' });
      case ExportHistorySortKey.OPERATIONS:
        return a.operationCount - b.operationCount;
      default:
        return Date.parse(a.createdAt) - Date.parse(b.createdAt);
    }
  };
  return [...rows].sort((a, b) => sign * compare(a, b) || byDateDesc(a, b));
}

/**
 * Extension of a stored export file, read from its name (`fileType` stays XLSX for a BasiCompta export delivered as
 * a .zip): `.xlsx`, `.csv`, `.tsv`, `.zip`; empty when the name has none.
 */
export function fileExtensionOf(fileName: string): string {
  const dot = fileName.lastIndexOf('.');
  return dot > 0 ? fileName.slice(dot).toLowerCase() : '';
}
