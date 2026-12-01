'use client';

import { useEffect, useRef, useState } from 'react';
import { useLocale, useTranslations } from 'next-intl';
import { PaymentProofButton } from '@/components/campaign/PaymentProofButton';
import { PaymentProofModal, type PaymentProofTarget } from '@/components/campaign/PaymentProofModal';
import type { AccountingDataFilters } from '@/hooks/accounting/useAccountingCardState';
import { useAccountingEntries } from '@/hooks/accounting/useAccountingEntries';
import { fmtEur } from '@/components/campaign/payoutDisplay';
import { formatOperationDay } from '@/lib/accountingFormat';
import {
  AccountingSortKey,
  DirectionFilter,
  ENTRIES_SEARCH_MAX_LENGTH,
  OperationDirection,
  OperationKind,
  SortDirection,
  defaultSortDirection,
  type AccountingEntryDto,
} from '@/types/accounting';

/** Props of {@link AccountingDataTab}. */
export interface AccountingDataTabProps {
  /** Campaign of the card, null for every campaign. */
  campaignId: string | null;
  /** First day of the card's window (ISO), inclusive. */
  from: string;
  /** Last day of the card's window (ISO), inclusive. */
  to: string;
  /**
   * Whether the association ever exported (`summary.hasExports`). Before the first export every operation is new:
   * the « Nouveau » chip is hidden (page state `first`).
   */
  hasExports: boolean;
  /** Changing it reloads the first rows with the current filters (bumped by the page after an export). */
  refreshKey?: number;
  /** Pills, search and sort, owned by the card (`useAccountingCardState`) so they outlive this tab. */
  filters: AccountingDataFilters;
  /** Merges a change of pill, search or sort into {@link filters}. */
  onFiltersChange: (patch: Partial<AccountingDataFilters>) => void;
}

/** Delay between the last keystroke and the search request. */
export const SEARCH_DEBOUNCE_MS = 300;

/** Pill order. */
const PILLS: readonly DirectionFilter[] = [DirectionFilter.ALL, DirectionFilter.IN, DirectionFilter.OUT];

/** Sortable columns, in display order. */
const COLUMNS: readonly AccountingSortKey[] = [
  AccountingSortKey.DATE, AccountingSortKey.OP, AccountingSortKey.TYPE, AccountingSortKey.AMOUNT,
];

/**
 * Données tab of the « Recettes et dépenses » card (mock-up `renderData` / `rowHtml`, l.1010-1054): direction pills
 * with server counters, a debounced search, and the operations of the card's campaign and window in the table
 * standard of `DonationHistoryTable` (th-sort, caption, cm-table in `.tw`). Sort, filters and search are applied
 * server-side on the whole dataset; the first 15 rows load, « Afficher plus » appends 20 at a time.
 *
 * Pills, search and sort are controlled by the card ([filters] / [onFiltersChange]): they survive pill, campaign and
 * window changes, and a Graphique → Données round trip (which unmounts this tab) finds them as left, like the mock-up.
 * The debounced search starts from the kept text, so the remount loads once with every filter.
 *
 * Expenses carry the proof button (📎 / « +📎 ») opening {@link PaymentProofModal}; a save patches the row in place.
 * Amounts are always French (`fmtEur`, as everywhere in the app); days follow the active locale, like the chart.
 */
export function AccountingDataTab({
  campaignId, from, to, hasExports, refreshKey = 0, filters, onFiltersChange,
}: AccountingDataTabProps) {
  const t = useTranslations('dashboard.association.accounting');
  const locale = useLocale();
  const { type, search, sort, direction } = filters;
  // Debounced copy of the search; starts from the kept text so a remount does not query twice.
  const [q, setQ] = useState(search);
  const [proofTarget, setProofTarget] = useState<PaymentProofTarget | null>(null);

  useEffect(() => {
    const timer = setTimeout(() => setQ(search), SEARCH_DEBOUNCE_MS);
    return () => clearTimeout(timer);
  }, [search]);

  const entries = useAccountingEntries({ campaignId, from, to, type, q, sort, direction });
  const mountedRefreshKey = useRef(refreshKey);

  // After an export: reload (skipped on mount, the hook loads by itself).
  useEffect(() => {
    if (refreshKey === mountedRefreshKey.current) return;
    mountedRefreshKey.current = refreshKey;
    void entries.refetch();
  }, [refreshKey]); // eslint-disable-line react-hooks/exhaustive-deps

  /** Same column → flips the direction; another column → its own first direction (newest / largest / A→Z first). */
  const handleSort = (key: AccountingSortKey) => {
    if (key === sort) {
      onFiltersChange({ direction: direction === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC });
      return;
    }
    onFiltersChange({ sort: key, direction: defaultSortDirection(key) });
  };

  const sortHeader = (key: AccountingSortKey) => {
    const active = sort === key;
    const label = t(`data.col.${key}`);
    const next = active ? (direction === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC) : defaultSortDirection(key);
    return (
      <th
        key={key}
        scope="col"
        className={key === AccountingSortKey.AMOUNT ? 'col-right' : undefined}
        aria-sort={active ? (direction === SortDirection.ASC ? 'ascending' : 'descending') : 'none'}
      >
        <button
          type="button"
          className={`th-sort${active ? ' active' : ''}`}
          onClick={() => handleSort(key)}
          aria-label={t(next === SortDirection.ASC ? 'data.sortAscending' : 'data.sortDescending', { column: label })}
        >
          {label}
          <span className={`th-sort-chev${active && direction === SortDirection.DESC ? ' desc' : ''}`} aria-hidden="true">
            ▲
          </span>
        </button>
      </th>
    );
  };

  const openProof = (entry: AccountingEntryDto) =>
    setProofTarget({
      campaignId: entry.campaignId,
      payoutId: entry.id,
      label: entry.label,
      payee: entry.who,
      amount: fmtEur(entry.amount),
      date: formatOperationDay(entry.date, locale),
      proof: entry.proof,
    });

  const renderRow = (entry: AccountingEntryDto) => {
    const out = entry.direction === OperationDirection.OUT;
    const label = entry.kind === OperationKind.DONATION ? t('data.donation') : entry.label;
    const operation = t('data.operation', { label, who: entry.who });
    return (
      <tr key={entry.id}>
        <td>
          <div className="pj-date">{formatOperationDay(entry.date, locale)}</div>
          {entry.isNew && hasExports && <span className="chip yellow acx-chip-new">{t('data.new')}</span>}
        </td>
        <td>
          <div className="pj-payee acx-payee" title={operation}>{operation}</div>
          <div className="acx-camp">{entry.campaignName}</div>
        </td>
        <td className="acx-cell-sm">{entry.category}</td>
        <td className="col-right">
          <span className={`pj-amount ${out ? 'amount-coral' : 'amount-teal'}`}>
            {out ? '−' : '+'} {fmtEur(entry.amount)}
          </span>
        </td>
        <td>{out && <PaymentProofButton proof={entry.proof} onClick={() => openProof(entry)} />}</td>
      </tr>
    );
  };

  const renderBody = () => {
    if (entries.error) {
      return (
        <tr>
          <td colSpan={5}>
            <div className="cm-table-error">
              {t('card.states.loadError')}{' '}
              <button type="button" className="cm-btn cm-btn-ghost cm-btn-sm" onClick={() => void entries.refetch()}>
                {t('card.states.retry')}
              </button>
            </div>
          </td>
        </tr>
      );
    }
    if (entries.isLoading && entries.total === null) {
      return <tr><td colSpan={5} className="cm-table-empty-lg">{t('data.loading')}</td></tr>;
    }
    if (entries.items.length === 0) {
      return <tr><td colSpan={5} className="cm-table-empty-lg">{t('data.empty')}</td></tr>;
    }
    return entries.items.map(renderRow);
  };

  const remaining = (entries.total ?? 0) - entries.items.length;

  return (
    <div className="acx-fade">
      <div className="filter-bar">
        <div className="pj-pills acx-pills-inline" role="group" aria-label={t('data.pillsLabel')}>
          {PILLS.map((pill) => (
            <button
              key={pill}
              type="button"
              className={`pj-pill${type === pill ? ' active' : ''}`}
              aria-pressed={type === pill}
              onClick={() => onFiltersChange({ type: pill })}
            >
              {t(`data.pills.${pill}`)} <span className="pj-pill-count">{entries.counts?.[pill] ?? '–'}</span>
            </button>
          ))}
        </div>
        <input
          className="cm-fi acx-search"
          type="search"
          placeholder={t('data.searchPlaceholder')}
          aria-label={t('data.searchLabel')}
          maxLength={ENTRIES_SEARCH_MAX_LENGTH}
          value={search}
          onChange={(e) => onFiltersChange({ search: e.target.value.slice(0, ENTRIES_SEARCH_MAX_LENGTH) })}
        />
      </div>
      <div className="overflow-x-auto tw">
        <table className="cm-table" aria-busy={entries.isLoading}>
          <caption className="sr-only">{t('data.caption')}</caption>
          <thead>
            <tr>
              {COLUMNS.map(sortHeader)}
              <th scope="col" className="acx-col-clip"><span className="sr-only">{t('data.col.proof')}</span></th>
            </tr>
          </thead>
          <tbody>{renderBody()}</tbody>
        </table>
      </div>
      {/* « Afficher plus » below stays offered: it is the retry. */}
      {entries.loadMoreError && <div className="cm-table-error" role="alert">{t('data.loadMoreError')}</div>}
      {entries.hasMore && !entries.error && (
        <div className="acx-more">
          <button
            type="button"
            className="cm-btn cm-btn-ghost cm-btn-sm"
            disabled={entries.isLoadingMore}
            onClick={() => void entries.loadMore()}
          >
            {t('data.more', { count: remaining })}
          </button>
        </div>
      )}
      {proofTarget && (
        <PaymentProofModal
          key={proofTarget.payoutId}
          target={proofTarget}
          onClose={() => setProofTarget(null)}
          onSaved={(payout) => entries.updateItem(proofTarget.payoutId, { proof: payout.proof })}
        />
      )}
    </div>
  );
}
