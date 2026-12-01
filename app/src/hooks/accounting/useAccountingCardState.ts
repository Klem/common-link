'use client';

import { useCallback, useMemo, useState } from 'react';
import { chartWindow, parisToday, type ChartWindow } from '@/lib/accountingChart';
import {
  AccountingSortKey,
  ChartScale,
  DirectionFilter,
  defaultSortDirection,
  type SortDirection,
} from '@/types/accounting';

/** Tab of the « Recettes et dépenses » card. */
export const AccountingCardTab = {
  CHART: 'chart',
  DATA: 'data',
} as const;
export type AccountingCardTab = (typeof AccountingCardTab)[keyof typeof AccountingCardTab];

/**
 * Pills, search and sort of the Données tab. Held by the card, not by the tab (unmounted on Graphique), so that a
 * Graphique → Données round trip finds them as left, like the mock-up.
 */
export interface AccountingDataFilters {
  /** Direction pill (« Tout / Recettes / Dépenses »), the `type` query parameter. */
  type: DirectionFilter;
  /** Search text as typed (the tab debounces it before querying). */
  search: string;
  sort: AccountingSortKey;
  /** Sort direction, the `direction` query parameter. */
  direction: SortDirection;
}

/** Données tab on its first opening: every direction, no search, newest first. */
export const INITIAL_DATA_FILTERS: AccountingDataFilters = {
  type: DirectionFilter.ALL,
  search: '',
  sort: AccountingSortKey.DATE,
  direction: defaultSortDirection(AccountingSortKey.DATE),
};

/** State of the « Recettes et dépenses » card, shared by its Graphique (EXP-8) and Données (EXP-9) tabs. */
export interface AccountingCardState {
  tab: AccountingCardTab;
  setTab: (tab: AccountingCardTab) => void;
  /** Selected campaign, null for « Toutes les campagnes ». */
  campaignId: string | null;
  /** Changes the campaign; the window offset is kept (mock-up `f-camp`). */
  setCampaignId: (campaignId: string | null) => void;
  scale: ChartScale;
  /** Changes the scale and goes back to the current period (mock-up `f-scale`). */
  setScale: (scale: ChartScale) => void;
  /** Periods before the current one (0 = current week / month / year, -1 = previous one…). */
  offset: number;
  /** ‹ : one period back. */
  goBack: () => void;
  /** › : one period forward (callers disable it on the current period). */
  goForward: () => void;
  /** « Ce mois-ci / Cette semaine / Cette année » link. */
  goToCurrent: () => void;
  /** Europe/Paris day the card was opened on. */
  today: string;
  /** Inclusive window of the current scale and offset: the `from` / `to` sent by both tabs. */
  window: ChartWindow;
  /** Pills, search and sort of the Données tab (kept across tab switches). */
  dataFilters: AccountingDataFilters;
  /** Merges [patch] into {@link dataFilters}. */
  updateDataFilters: (patch: Partial<AccountingDataFilters>) => void;
}

/**
 * State of the « Recettes et dépenses » card: tab, campaign, scale (month by default) and offset of the window.
 * Lifted in the card so that the Données tab (EXP-9) filters on the same campaign and window as the chart, and keeps
 * its pills, search and sort ({@link AccountingDataFilters}) when the user goes to Graphique and back.
 *
 * @param initialToday Europe/Paris day to start from (defaults to {@link parisToday}; tests may inject it).
 * @returns the state, its setters and the derived window.
 */
export function useAccountingCardState(initialToday?: string): AccountingCardState {
  const [today] = useState(() => initialToday ?? parisToday());
  const [tab, setTab] = useState<AccountingCardTab>(AccountingCardTab.CHART);
  const [campaignId, setCampaignId] = useState<string | null>(null);
  const [scale, setScaleState] = useState<ChartScale>(ChartScale.MONTH);
  const [offset, setOffset] = useState(0);

  const setScale = useCallback((next: ChartScale) => {
    setScaleState(next);
    setOffset(0);
  }, []);
  const goBack = useCallback(() => setOffset((o) => o - 1), []);
  const goForward = useCallback(() => setOffset((o) => Math.min(0, o + 1)), []);
  const goToCurrent = useCallback(() => setOffset(0), []);

  const window = useMemo(() => chartWindow(scale, offset, today), [scale, offset, today]);

  const [dataFilters, setDataFilters] = useState<AccountingDataFilters>(INITIAL_DATA_FILTERS);
  const updateDataFilters = useCallback(
    (patch: Partial<AccountingDataFilters>) => setDataFilters((current) => ({ ...current, ...patch })),
    [],
  );

  return {
    tab, setTab, campaignId, setCampaignId, scale, setScale, offset, goBack, goForward, goToCurrent, today, window,
    dataFilters, updateDataFilters,
  };
}
