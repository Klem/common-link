'use client';

import { useCallback } from 'react';
import { getAccountingChart } from '@/lib/api/accounting';
import type { AccountingChartDto, ChartScale } from '@/types/accounting';
import { useAccountingResource, type AccountingResource } from './useAccountingResource';

/**
 * Loads the bars of the accounting chart (`GET …/accounting/chart`) and reloads whenever the campaign, scale or
 * window changes. The previous bars stay in `data` while the next window loads.
 *
 * @param campaignId one campaign, or null for every campaign.
 * @param scale bar width (week / month: one bar per day; year: one per month).
 * @param from first day of the window (ISO `yyyy-MM-dd`), inclusive.
 * @param to last day of the window (ISO `yyyy-MM-dd`), inclusive; at most 366 days after `from`.
 * @param enabled false skips loading (e.g. the association has no operation at all); defaults to true.
 * @returns bars (`data`), loading flag, i18n error key and `refetch`.
 */
export function useAccountingChart(
  campaignId: string | null,
  scale: ChartScale,
  from: string,
  to: string,
  enabled = true,
): AccountingResource<AccountingChartDto> {
  const load = useCallback(
    () => getAccountingChart({ campaignId, scale, from, to }),
    [campaignId, scale, from, to],
  );
  return useAccountingResource(load, `${campaignId ?? ''}|${scale}|${from}|${to}`, enabled);
}
