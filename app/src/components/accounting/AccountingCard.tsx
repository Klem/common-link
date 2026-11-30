'use client';

import { useMemo, useRef, type KeyboardEvent } from 'react';
import { useLocale, useTranslations } from 'next-intl';
import { useCampaigns } from '@/hooks/campaign/useCampaigns';
import {
  AccountingCardTab,
  useAccountingCardState,
} from '@/hooks/accounting/useAccountingCardState';
import type { AccountingResource } from '@/hooks/accounting/useAccountingResource';
import { useAccountingChart } from '@/hooks/accounting/useAccountingChart';
import { canGoBack, canGoForward, firstOperationDateOf, windowLabel } from '@/lib/accountingChart';
import { ChartScale, type AccountingSummaryDto } from '@/types/accounting';
import { AccountingChart, type ShownBars } from './AccountingChart';
import { AccountingDataTab } from './AccountingDataTab';

/** Props of {@link AccountingCard}. */
export interface AccountingCardProps {
  /** Summary of the page (`GET /summary`), loaded once by the page and shared with the action banner. */
  summary: AccountingResource<AccountingSummaryDto>;
  /** Europe/Paris day to start from (tests); defaults to the current day. */
  today?: string;
  /**
   * Bumped by the page after each export: the Données tab reloads its rows (the « Nouveau » chips change). The chart
   * is not reloaded: an export never changes the operations.
   */
  refreshKey?: number;
}

/** Tab order (arrow-key navigation). */
const TAB_ORDER: readonly AccountingCardTab[] = [AccountingCardTab.CHART, AccountingCardTab.DATA];

/** Id of the tab button and of the shared panel (one card per page). */
const tabId = (tab: AccountingCardTab) => `acx-tab-${tab}`;
const PANEL_ID = 'acx-card-panel';

/**
 * « Recettes et dépenses » card of the accounting page (mock-up l.526-548, `renderNav`, `renderCard`): Graphique /
 * Données tabs, campaign and scale selects, ‹ label › navigation with a « back to the current period » link, and the
 * card-level states (loading, error, no operation at all) derived from the page summary.
 *
 * The campaign / scale / offset state lives in {@link useAccountingCardState} so that the Données tab
 * ({@link AccountingDataTab}) reads the same campaign and window as the chart. ‹ is disabled once the window starts on or before the oldest operation
 * of the selected scope (`firstOperationDate` for every campaign, `firstOperationDateByCampaign[id]` for one campaign —
 * always disabled for a campaign without operation), › on the current period.
 *
 * The chart bars are loaded here rather than in the Graphique tab, which is unmounted on the Données tab: coming back
 * redraws the last bars at once (rising from 0) instead of refetching behind a skeleton. Likewise the Données tab's
 * pills, search and sort live in the card state: Graphique → Données finds them as left (mock-up).
 */
export function AccountingCard({ summary, today, refreshKey = 0 }: AccountingCardProps) {
  const t = useTranslations('dashboard.association.accounting.card');
  const locale = useLocale();
  const state = useAccountingCardState(today);
  const { campaigns } = useCampaigns();
  const tabRefs = useRef<Partial<Record<AccountingCardTab, HTMLButtonElement | null>>>({});

  const firstOperationDate = firstOperationDateOf(summary.data, state.campaignId);
  const hasOperations = (summary.data?.totalCount ?? 0) > 0;
  const chart = useAccountingChart(state.campaignId, state.scale, state.window.from, state.window.to, hasOperations);
  // Bars and the scale they were requested with. The hook drops any response of a previous query, so the render in
  // which `data` changes always carries the scale of that response: capture it there, not on every scale change
  // (the previous bars, still shown while the next window loads, keep their own labels).
  const shownBars = useMemo<ShownBars | null>(
    () => (chart.data ? { bars: chart.data.bars, scale: state.scale } : null),
    [chart.data], // eslint-disable-line react-hooks/exhaustive-deps
  );
  const label = windowLabel(state.window, state.scale, locale);

  /** Arrow keys / Home / End move the selection between tabs (WAI-ARIA tabs, automatic activation). */
  const onTabKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const index = TAB_ORDER.indexOf(state.tab);
    const next = {
      ArrowRight: TAB_ORDER[(index + 1) % TAB_ORDER.length],
      ArrowLeft: TAB_ORDER[(index - 1 + TAB_ORDER.length) % TAB_ORDER.length],
      Home: TAB_ORDER[0],
      End: TAB_ORDER[TAB_ORDER.length - 1],
    }[e.key];
    if (!next) return;
    e.preventDefault();
    state.setTab(next);
    tabRefs.current[next]?.focus();
  };

  const renderBody = () => {
    if (summary.error && !summary.data) {
      return (
        <div className="cm-table-error">
          {t('states.loadError')}{' '}
          <button type="button" className="cm-btn cm-btn-ghost cm-btn-sm" onClick={() => void summary.refetch()}>
            {t('states.retry')}
          </button>
        </div>
      );
    }
    if (!summary.data) {
      return (
        <div aria-busy="true" data-testid="accounting-card-loading">
          <div className="acx-skel acx-skel-totals" />
          <div className="acx-skel acx-skel-chart" />
        </div>
      );
    }
    if (summary.data.totalCount === 0) {
      return (
        <div className="acx-empty">
          <div className="e-ic" aria-hidden="true">🌱</div>
          <b>{t('states.noOperationTitle')}</b>
          {t('states.noOperationText')}
        </div>
      );
    }
    if (state.tab === AccountingCardTab.CHART) {
      return (
        <AccountingChart
          shown={shownBars}
          isLoading={chart.isLoading}
          error={chart.error}
          onRetry={() => void chart.refetch()}
          scale={state.scale}
          offset={state.offset}
          today={state.today}
          onShowData={() => state.setTab(AccountingCardTab.DATA)}
        />
      );
    }
    return (
      <AccountingDataTab
        campaignId={state.campaignId}
        from={state.window.from}
        to={state.window.to}
        hasExports={summary.data.hasExports}
        refreshKey={refreshKey}
        filters={state.dataFilters}
        onFiltersChange={state.updateDataFilters}
      />
    );
  };

  return (
    <div className="card">
      <div className="card-h">
        <div className="acx-card-h-left">
          <h3>{t('title')}</h3>
          <div className="acx-tabs" role="tablist" aria-label={t('title')} onKeyDown={onTabKeyDown}>
            {TAB_ORDER.map((tab) => {
              const selected = state.tab === tab;
              return (
                <button
                  key={tab}
                  ref={(el) => {
                    tabRefs.current[tab] = el;
                  }}
                  type="button"
                  role="tab"
                  id={tabId(tab)}
                  aria-selected={selected}
                  aria-controls={PANEL_ID}
                  tabIndex={selected ? 0 : -1}
                  className={selected ? 'on' : undefined}
                  onClick={() => state.setTab(tab)}
                >
                  {t(`tabs.${tab}`)}
                </button>
              );
            })}
          </div>
        </div>
        <div className="acx-card-h-right">
          <select
            className="fsel"
            aria-label={t('campaign.label')}
            value={state.campaignId ?? ''}
            onChange={(e) => state.setCampaignId(e.target.value || null)}
          >
            <option value="">{t('campaign.all')}</option>
            {campaigns.map((c) => (
              <option key={c.id} value={c.id}>{c.name}</option>
            ))}
          </select>
          <select
            className="fsel"
            aria-label={t('scale.label')}
            value={state.scale}
            onChange={(e) => state.setScale(e.target.value as ChartScale)}
          >
            {Object.values(ChartScale).map((s) => (
              <option key={s} value={s}>{t(`scale.${s}`)}</option>
            ))}
          </select>
          <div className="acx-nav">
            <button
              type="button"
              className="acx-ib acx-nav-btn"
              aria-label={t('nav.previous')}
              disabled={!canGoBack(state.window, firstOperationDate)}
              onClick={state.goBack}
            >
              ‹
            </button>
            <span className="acx-nav-l" aria-live="polite">{t(`nav.label.${label.key}`, label.values)}</span>
            <button
              type="button"
              className="acx-ib acx-nav-btn"
              aria-label={t('nav.next')}
              disabled={!canGoForward(state.offset)}
              onClick={state.goForward}
            >
              ›
            </button>
            {state.offset < 0 && (
              <button type="button" className="acx-link acx-nav-now" onClick={state.goToCurrent}>
                {t(`nav.current.${state.scale}`)}
              </button>
            )}
          </div>
        </div>
      </div>
      <div className="card-b" role="tabpanel" id={PANEL_ID} aria-labelledby={tabId(state.tab)}>
        {renderBody()}
      </div>
    </div>
  );
}
