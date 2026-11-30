import { describe, expect, it } from 'vitest';
import { AxiosError, type AxiosResponse } from 'axios';
import {
  AccountingHeroState,
  ExportHistorySortKey,
  buildExportRequest,
  customPeriodErrorCode,
  defaultCustomRange,
  exportErrorKey,
  exportPartCount,
  fileExtensionOf,
  firstExportRequest,
  formatParisDate,
  formatParisDateTime,
  heroStateOf,
  historyDefaultDirection,
  initialExportSettings,
  isBaselineExport,
  periodLabelValues,
  quickExportRequest,
  sortExportHistory,
  type ExportSettings,
} from '../accountingExport';
import {
  AccountingExportErrorCode,
  ExportOperationType,
  ExportPeriod,
  SortDirection,
  type AccountingExportHistoryDto,
  type AccountingSummaryDto,
} from '@/types/accounting';

const SUMMARY: AccountingSummaryDto = {
  newCount: 3,
  newIn: 2,
  newOut: 1,
  lastBaselineExport: { id: 'x1', createdAt: '2026-11-04T08:12:00Z', operationCount: 38, formatName: 'BasiCompta', fileName: 'basicompta-2026-11-04.xlsx' },
  hasExports: true,
  totalCount: 40,
  firstOperationDate: '2026-01-05',
  firstOperationDateByCampaign: {},
  basicomptaRowsPerFile: 898,
};

const SINCE_BOTH_ALL: ExportSettings = {
  type: ExportOperationType.BOTH,
  campaignId: null,
  period: ExportPeriod.SINCE,
  formatKey: 'basicompta',
  from: '2026-09-01',
  to: '2026-11-29',
  withProofs: false,
};

function axiosError(status: number | null, data?: unknown): AxiosError {
  const response = status === null ? undefined : ({ status, data, headers: {}, statusText: '', config: {} } as AxiosResponse);
  return new AxiosError('failed', 'ERR', undefined, undefined, response);
}

describe('heroStateOf', () => {
  it.each([
    ['error first', { summary: SUMMARY, failed: true, formatsReady: true }, AccountingHeroState.ERROR],
    ['loading without summary', { summary: null, failed: false, formatsReady: true }, AccountingHeroState.LOADING],
    ['loading until the default format resolves', { summary: SUMMARY, failed: false, formatsReady: false }, AccountingHeroState.LOADING],
    ['empty', { summary: { ...SUMMARY, totalCount: 0 }, failed: false, formatsReady: true }, AccountingHeroState.EMPTY],
    ['first', { summary: { ...SUMMARY, hasExports: false }, failed: false, formatsReady: true }, AccountingHeroState.FIRST],
    ['new', { summary: SUMMARY, failed: false, formatsReady: true }, AccountingHeroState.NEW],
    ['up to date', { summary: { ...SUMMARY, newCount: 0 }, failed: false, formatsReady: true }, AccountingHeroState.UP_TO_DATE],
  ])('%s', (_, input, expected) => {
    expect(heroStateOf(input)).toBe(expected);
  });
});

describe('exportPartCount', () => {
  it('splits BasiCompta by the server rows per file, never a custom format', () => {
    expect(exportPartCount('basicompta', 0, 898)).toBe(0);
    expect(exportPartCount('basicompta', 898, 898)).toBe(1);
    expect(exportPartCount('basicompta', 899, 898)).toBe(2);
    expect(exportPartCount('basicompta', 1797, 898)).toBe(3);
    expect(exportPartCount('p:prof-1', 5000, 898)).toBe(1);
  });
});

describe('export window settings', () => {
  it('defaults the custom days to the 1st of M-2 → today', () => {
    expect(defaultCustomRange('2026-11-25')).toEqual({ from: '2026-09-01', to: '2026-11-25' });
    expect(defaultCustomRange('2026-01-10')).toEqual({ from: '2025-11-01', to: '2026-01-10' });
  });

  it('starts from the defaults: since the last export once one exists, since the beginning otherwise', () => {
    expect(initialExportSettings(null, true, 'p:prof-1', '2026-11-29')).toEqual({
      ...SINCE_BOTH_ALL,
      formatKey: 'p:prof-1',
    });
    expect(initialExportSettings(undefined, false, 'basicompta', '2026-11-29').period).toBe(ExportPeriod.ALL);
  });

  it('applies a preset, SINCE falling back to ALL before the first export', () => {
    const preset = { campaignId: 'c1', type: ExportOperationType.OUT, period: ExportPeriod.ALL, formatKey: 'p:x' };
    expect(initialExportSettings(preset, true, 'basicompta', '2026-11-29')).toMatchObject(preset);
    expect(initialExportSettings({ period: ExportPeriod.SINCE }, false, 'basicompta', '2026-11-29').period)
      .toBe(ExportPeriod.ALL);
    expect(initialExportSettings({ period: ExportPeriod.CUSTOM, from: '2026-01-01', to: '2026-01-31' }, true, 'basicompta', '2026-11-29'))
      .toMatchObject({ period: ExportPeriod.CUSTOM, from: '2026-01-01', to: '2026-01-31' });
  });
});

describe('isBaselineExport (sprint §0.4)', () => {
  it('is always a baseline before the first export', () => {
    expect(isBaselineExport({ ...SINCE_BOTH_ALL, period: ExportPeriod.CUSTOM, campaignId: 'c1' }, false, 'basicompta'))
      .toBe(true);
  });

  it('is a baseline for since + both + every campaign + default format', () => {
    expect(isBaselineExport(SINCE_BOTH_ALL, true, 'basicompta')).toBe(true);
  });

  it.each([
    ['another period', { period: ExportPeriod.ALL }],
    ['receipts only', { type: ExportOperationType.IN }],
    ['expenses only', { type: ExportOperationType.OUT }],
    ['one campaign', { campaignId: 'c1' }],
    ['another format than the default', { formatKey: 'p:prof-1' }],
  ])('is not a baseline with %s', (_, patch) => {
    expect(isBaselineExport({ ...SINCE_BOTH_ALL, ...patch }, true, 'basicompta')).toBe(false);
  });
});

describe('custom period and request', () => {
  it('mirrors the server checks of a custom period', () => {
    const custom = { ...SINCE_BOTH_ALL, period: ExportPeriod.CUSTOM };
    expect(customPeriodErrorCode(SINCE_BOTH_ALL)).toBeNull();
    expect(customPeriodErrorCode(custom)).toBeNull();
    expect(customPeriodErrorCode({ ...custom, from: '' })).toBe(AccountingExportErrorCode.PERIOD_DATES_REQUIRED);
    expect(customPeriodErrorCode({ ...custom, from: '2026-12-01' })).toBe(AccountingExportErrorCode.PERIOD_DATES_INVERTED);
  });

  it('sends from / to only for CUSTOM and the bare profile id', () => {
    expect(buildExportRequest({ ...SINCE_BOTH_ALL, formatKey: 'p:prof-1' }, false)).toEqual({
      format: 'prof-1', type: 'BOTH', campaignId: null, period: 'SINCE', from: null, to: null, withProofs: false, baseline: false,
    });
    expect(buildExportRequest({ ...SINCE_BOTH_ALL, period: ExportPeriod.CUSTOM, withProofs: true }, false)).toMatchObject({
      period: 'CUSTOM', from: '2026-09-01', to: '2026-11-29', withProofs: true,
    });
  });

  it('builds the one-click and the first export requests', () => {
    expect(quickExportRequest('p:prof-1')).toEqual({
      format: 'prof-1', type: 'BOTH', campaignId: null, period: 'SINCE', from: null, to: null, withProofs: false, baseline: true,
    });
    expect(firstExportRequest('basicompta')).toMatchObject({ format: 'basicompta', type: 'BOTH', period: 'ALL', baseline: true });
  });
});

describe('exportErrorKey', () => {
  it.each(Object.values(AccountingExportErrorCode))('maps %s', (code) => {
    expect(exportErrorKey(axiosError(422, { code }))).toBe(`accountingExportErrors.${code}`);
  });

  it('maps 404, network and server errors', () => {
    expect(exportErrorKey(axiosError(404))).toBe('accountingExportErrors.notFound');
    expect(exportErrorKey(axiosError(null))).toBe('errors.networkError');
    expect(exportErrorKey(axiosError(500))).toBe('errors.serverError');
    expect(exportErrorKey(axiosError(422, { code: 'UNKNOWN' }))).toBe('errors.serverError');
  });
});

describe('dates', () => {
  it('formats instants in Europe/Paris', () => {
    // 23:30 UTC on Nov 4 is already Nov 5 in Paris.
    expect(formatParisDate('2026-11-04T23:30:00Z', 'fr')).toBe('05/11/2026');
    expect(formatParisDateTime('2026-11-04T08:12:00Z', 'fr')).toBe('04/11/2026 09:12');
  });

  it('labels the real previous month and the current year', () => {
    expect(periodLabelValues('2026-11-29', 'fr')).toEqual({ month: 'octobre', monthYear: 2026, year: 2026 });
    expect(periodLabelValues('2026-01-15', 'en')).toEqual({ month: 'December', monthYear: 2025, year: 2026 });
  });
});

describe('history', () => {
  const row = (id: string, createdAt: string, formatName: string, operationCount: number): AccountingExportHistoryDto => ({
    id, createdAt, formatName, operationCount,
    fileType: 'XLSX', operationType: 'BOTH', campaignId: null, campaignName: null, period: 'SINCE', from: null, to: null,
    withProofs: false, baseline: true, fileName: 'basicompta-2026-11.xlsx', sizeBytes: 10,
  });
  const rows = [
    row('a', '2026-09-15T16:40:00Z', 'cabinet Morel', 21),
    row('b', '2026-11-04T08:12:00Z', 'BasiCompta', 38),
    row('c', '2026-10-01T08:05:00Z', 'BasiCompta', 52),
  ];
  const ids = (list: AccountingExportHistoryDto[]) => list.map((r) => r.id);

  it('sorts the whole list by date, format (case-insensitive, then newest) or operations', () => {
    expect(ids(sortExportHistory(rows, ExportHistorySortKey.DATE, SortDirection.DESC))).toEqual(['b', 'c', 'a']);
    expect(ids(sortExportHistory(rows, ExportHistorySortKey.DATE, SortDirection.ASC))).toEqual(['a', 'c', 'b']);
    expect(ids(sortExportHistory(rows, ExportHistorySortKey.FORMAT, SortDirection.ASC))).toEqual(['b', 'c', 'a']);
    expect(ids(sortExportHistory(rows, ExportHistorySortKey.OPERATIONS, SortDirection.DESC))).toEqual(['c', 'b', 'a']);
    expect(ids(rows)).toEqual(['a', 'b', 'c']);
  });

  it('opens date and operations newest / largest first, format A→Z', () => {
    expect(historyDefaultDirection(ExportHistorySortKey.DATE)).toBe(SortDirection.DESC);
    expect(historyDefaultDirection(ExportHistorySortKey.OPERATIONS)).toBe(SortDirection.DESC);
    expect(historyDefaultDirection(ExportHistorySortKey.FORMAT)).toBe(SortDirection.ASC);
  });

  it('reads the extension from the file name', () => {
    expect(fileExtensionOf('basicompta-2026-11.zip')).toBe('.zip');
    expect(fileExtensionOf('cabinet-morel-2026-11.CSV')).toBe('.csv');
    expect(fileExtensionOf('export')).toBe('');
  });
});
