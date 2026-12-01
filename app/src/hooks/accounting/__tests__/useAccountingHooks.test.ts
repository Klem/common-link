import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { useAccountingSummary } from '../useAccountingSummary';
import { useAccountingChart } from '../useAccountingChart';
import { useExportProfiles } from '../useExportProfiles';
import { useExportHistory } from '../useExportHistory';
import { useAccountingCategories } from '../useAccountingCategories';
import { ChartScale } from '@/types/accounting';

vi.mock('@/lib/api/accounting', () => ({
  getAccountingSummary: vi.fn(),
  getAccountingChart: vi.fn(),
  getAccountingCategories: vi.fn(),
  listExportProfiles: vi.fn(),
  listExports: vi.fn(),
}));

import {
  getAccountingCategories,
  getAccountingChart,
  getAccountingSummary,
  listExportProfiles,
  listExports,
} from '@/lib/api/accounting';

const mockCategories = getAccountingCategories as ReturnType<typeof vi.fn>;

const mockSummary = getAccountingSummary as ReturnType<typeof vi.fn>;
const mockChart = getAccountingChart as ReturnType<typeof vi.fn>;
const mockProfiles = listExportProfiles as ReturnType<typeof vi.fn>;
const mockExports = listExports as ReturnType<typeof vi.fn>;

const summary = {
  newCount: 12,
  newIn: 9,
  newOut: 3,
  lastBaselineExport: null,
  hasExports: false,
  totalCount: 40,
  firstOperationDate: '2026-03-02',
  firstOperationDateByCampaign: {},
  basicomptaRowsPerFile: 898,
};

/** A promise resolved from the test. */
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => (resolve = r));
  return { promise, resolve };
}

describe('accounting read hooks', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('useAccountingSummary loads the summary and refetches on demand', async () => {
    mockSummary.mockResolvedValueOnce(summary).mockResolvedValueOnce({ ...summary, newCount: 0 });

    const { result } = renderHook(() => useAccountingSummary());
    expect(result.current.isLoading).toBe(true);
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.data).toEqual(summary);
    expect(result.current.error).toBeNull();

    await act(() => result.current.refetch());
    expect(result.current.data?.newCount).toBe(0);
    expect(mockSummary).toHaveBeenCalledTimes(2);
  });

  it('useAccountingCategories loads the reference table once', async () => {
    const categories = [{ code: '7541', officialLabel: 'Dons manuels', category: 'Dons' }];
    mockCategories.mockResolvedValueOnce(categories);

    const { result, rerender } = renderHook(() => useAccountingCategories());
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.data).toEqual(categories);

    rerender();
    expect(mockCategories).toHaveBeenCalledTimes(1);
  });

  it('useAccountingCategories exposes the error key when the load fails', async () => {
    mockCategories.mockRejectedValueOnce(new Error('boom'));

    const { result } = renderHook(() => useAccountingCategories());
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.data).toBeNull();
    expect(result.current.error).toBe('common.errors.serverError');
  });

  it('useAccountingSummary exposes an i18n error key on failure', async () => {
    mockSummary.mockRejectedValue(new Error('boom'));

    const { result } = renderHook(() => useAccountingSummary());

    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.error).toBe('common.errors.serverError');
    expect(result.current.data).toBeNull();
  });

  it('useExportProfiles loads the custom formats, and reports a failure', async () => {
    mockProfiles.mockResolvedValueOnce([{ id: 'p1', name: 'Expert' }]).mockRejectedValueOnce(new Error('boom'));

    const { result } = renderHook(() => useExportProfiles());
    await waitFor(() => expect(result.current.data).toEqual([{ id: 'p1', name: 'Expert' }]));

    await act(() => result.current.refetch());
    expect(result.current.error).toBe('common.errors.serverError');
    // The last loaded formats stay available.
    expect(result.current.data).toEqual([{ id: 'p1', name: 'Expert' }]);
  });

  it('useExportHistory waits until enabled', async () => {
    mockExports.mockResolvedValue([{ id: 'e1' }]);

    const { result, rerender } = renderHook(({ enabled }) => useExportHistory(enabled), {
      initialProps: { enabled: false },
    });
    expect(result.current.isLoading).toBe(false);
    expect(mockExports).not.toHaveBeenCalled();

    rerender({ enabled: true });
    await waitFor(() => expect(result.current.data).toEqual([{ id: 'e1' }]));
  });

  it('useExportHistory reports a failure', async () => {
    mockExports.mockRejectedValue(new Error('boom'));

    const { result } = renderHook(() => useExportHistory());

    await waitFor(() => expect(result.current.error).toBe('common.errors.serverError'));
  });

  it('useAccountingChart reloads on a new window and ignores the stale response', async () => {
    const first = deferred<{ bars: unknown[] }>();
    const second = deferred<{ bars: unknown[] }>();
    mockChart.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise);

    const { result, rerender } = renderHook(
      ({ from, to }) => useAccountingChart(null, ChartScale.MONTH, from, to),
      { initialProps: { from: '2026-11-01', to: '2026-11-30' } },
    );
    rerender({ from: '2026-10-01', to: '2026-10-31' });

    expect(mockChart).toHaveBeenLastCalledWith({
      campaignId: null,
      scale: 'month',
      from: '2026-10-01',
      to: '2026-10-31',
    });

    await act(async () => {
      second.resolve({ bars: [{ start: '2026-10-01', in: 5, out: 0 }] });
      first.resolve({ bars: [{ start: '2026-11-01', in: 1, out: 1 }] });
    });

    expect(result.current.data).toEqual({ bars: [{ start: '2026-10-01', in: 5, out: 0 }] });
    expect(result.current.isLoading).toBe(false);
  });

  it('useAccountingChart does not refetch on a re-render with the same parameters', async () => {
    mockChart.mockResolvedValue({ bars: [] });

    const { rerender } = renderHook(() => useAccountingChart('c1', ChartScale.YEAR, '2026-01-01', '2026-12-31'));
    await waitFor(() => expect(mockChart).toHaveBeenCalledTimes(1));
    rerender();
    rerender();

    expect(mockChart).toHaveBeenCalledTimes(1);
  });

  it('useAccountingChart reports a failure', async () => {
    mockChart.mockRejectedValue(new Error('boom'));

    const { result } = renderHook(() => useAccountingChart(null, ChartScale.WEEK, '2026-11-23', '2026-11-29'));

    await waitFor(() => expect(result.current.error).toBe('common.errors.serverError'));
  });

  it('useAccountingChart loads nothing while disabled, then loads once enabled', async () => {
    mockChart.mockResolvedValue({ bars: [] });

    const { result, rerender } = renderHook(
      ({ enabled }) => useAccountingChart(null, ChartScale.MONTH, '2026-11-01', '2026-11-30', enabled),
      { initialProps: { enabled: false } },
    );
    expect(result.current.isLoading).toBe(false);
    expect(mockChart).not.toHaveBeenCalled();

    rerender({ enabled: true });
    await waitFor(() => expect(result.current.data).toEqual({ bars: [] }));
    expect(mockChart).toHaveBeenCalledTimes(1);
  });
});
