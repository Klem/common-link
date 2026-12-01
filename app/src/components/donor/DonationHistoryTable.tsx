'use client';

import { useId } from 'react';
import Link from 'next/link';
import { useLocale, useTranslations } from 'next-intl';
import { EmptyStateCard } from '@/components/dashboard';
import { ROUTES } from '@/lib/routes';
import { DonorDonationSort, defaultDonorDonationSortDirection, type DonorDonationDto } from '@/types/donor';
import { SortDirection } from '@/types/donor-campaign';

interface Props {
  /** One server page, already in the requested order — rendered as received, never re-sorted here. */
  donations: DonorDonationDto[];
  /**
   * True while a page loads. The full loading text shows only while there is nothing to show yet (first load); on a
   * sort, page or filter change the current rows stay rendered with `aria-busy="true"` so the focus stays on the
   * activated control.
   */
  isLoading: boolean;
  error: string | null;
  /** Column the server sorted on, or null for its default order (newest first, no header highlighted). */
  sortKey: DonorDonationSort | null;
  sortDirection: SortDirection;
  /** Asks for a server-side sort on [key] (the owner flips the direction / resets the page). */
  onSort: (key: DonorDonationSort) => void;
  /** Asks for a server-side sort on [key] in [direction] (mobile sort select; the owner resets the page). */
  onSortChange: (key: DonorDonationSort, direction: SortDirection) => void;
  onDownloadReceipt: (donation: DonorDonationDto) => void;
  onOpenTraceability: (donation: DonorDonationDto) => void;
}

function fmtEur(amount: number): string {
  return new Intl.NumberFormat('fr-FR', { style: 'currency', currency: 'EUR' }).format(amount);
}

function fmtDate(iso: string): string {
  return new Intl.DateTimeFormat('fr-FR', { day: '2-digit', month: 'short', year: 'numeric' }).format(
    new Date(iso),
  );
}

/** Sortable columns, in the order of the desktop headers. */
const SORT_KEYS: DonorDonationSort[] = [
  DonorDonationSort.DATE,
  DonorDonationSort.PROJECT,
  DonorDonationSort.ASSOCIATION,
  DonorDonationSort.AMOUNT,
];

/** The other direction. */
const opposite = (direction: SortDirection) =>
  direction === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC;

/**
 * Options of the mobile sort select: every sortable column in both directions, its own first direction
 * ({@link defaultDonorDonationSortDirection}) first, as a header's first click would give. Value `key:direction`.
 */
const SORT_OPTIONS = SORT_KEYS.flatMap((key) => {
  const first = defaultDonorDonationSortDirection(key);
  return [first, opposite(first)].map((direction) => ({ key, direction, value: `${key}:${direction}` }));
});

function usedPercent(donation: DonorDonationDto): number {
  return donation.amount > 0 ? Math.min(100, (donation.usedAmount / donation.amount) * 100) : 0;
}

/**
 * Donation history — a semantic `<table>` at `md` and above, stacked cards below it.
 * Both layouts share the same data, the receipt-download action, the traceability action, and a
 * link from the campaign name to its "bilan de campagne" page.
 *
 * Controlled sort: the header buttons call [onSort]; the server sorts the whole filtered history before paging and
 * both layouts render [donations] in the order received. « % utilisé » is computed per page and is not sortable.
 * Sortable `<th>` carry `aria-sort` (`none` until a column is chosen: the server default order highlights no header);
 * a column's first click asks for its own default direction ({@link defaultDonorDonationSortDirection}).
 *
 * Loading: the full loading text only replaces the table while no row was ever received; a reload (sort, page,
 * filter) keeps the previous rows with `aria-busy="true"`, so the activated header or pager button keeps the focus.
 *
 * Below `md` the cards have no headers: a labelled sort select above them offers the same columns in both directions
 * ([onSortChange]); with no column chosen it shows « date, newest first », the server default order.
 */
export function DonationHistoryTable({
  donations,
  isLoading,
  error,
  sortKey,
  sortDirection,
  onSort,
  onSortChange,
  onDownloadReceipt,
  onOpenTraceability,
}: Props) {
  const t = useTranslations('dashboard.donor.donations');
  const locale = useLocale();
  const sortSelectId = useId();

  /**
   * Sortable column header: `<th aria-sort>` wrapping the `th-sort` button. The button's label announces what a click
   * does: flip the active column, or sort an inactive one in its own default direction.
   */
  function sortHeader(key: DonorDonationSort, label: string) {
    const active = sortKey === key;
    const nextDirection = active
      ? (sortDirection === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC)
      : defaultDonorDonationSortDirection(key);
    const aria = nextDirection === SortDirection.ASC
      ? t('table.sortAscendingAria', { column: label })
      : t('table.sortDescendingAria', { column: label });
    return (
      <th scope="col" aria-sort={active ? (sortDirection === SortDirection.ASC ? 'ascending' : 'descending') : 'none'}>
        <button
          type="button"
          className={`th-sort${active ? ' active' : ''}`}
          onClick={() => onSort(key)}
          aria-label={aria}
        >
          {label}
          <span className={`th-sort-chev${active && sortDirection === SortDirection.DESC ? ' desc' : ''}`} aria-hidden="true">
            ▲
          </span>
        </button>
      </th>
    );
  }

  // Nothing received yet: full loading state. Later reloads keep the rows (aria-busy below).
  if (isLoading && donations.length === 0) {
    return (
      <p className="text-sm text-text-2 py-8 text-center" aria-live="polite">
        {t('loading')}
      </p>
    );
  }

  if (error) {
    return (
      <p className="text-sm text-coral py-8 text-center" role="alert">
        {t('error')}
      </p>
    );
  }

  if (donations.length === 0) {
    return (
      <EmptyStateCard icon="🎁" title={t('empty.title')} subtitle={t('empty.subtitle')} />
    );
  }

  return (
    <>
      {/* ── Desktop / tablet: semantic table ──────────────────────────────── */}
      <div className="hidden md:block tw">
        <table className="cm-table" aria-label={t('tableLabel')} aria-busy={isLoading}>
          <caption className="sr-only">{t('tableLabel')}</caption>
          <thead>
            <tr>
              {sortHeader(DonorDonationSort.DATE, t('table.date'))}
              {sortHeader(DonorDonationSort.PROJECT, t('table.project'))}
              {sortHeader(DonorDonationSort.ASSOCIATION, t('table.association'))}
              {sortHeader(DonorDonationSort.AMOUNT, t('table.amount'))}
              <th scope="col">{t('table.usedAmount')}</th>
              <th scope="col">{t('table.traceability')}</th>
              <th scope="col">{t('table.receipt')}</th>
            </tr>
          </thead>
          <tbody>
            {donations.map((donation) => {
              const pct = usedPercent(donation);
              return (
                <tr key={donation.id}>
                  <td>{fmtDate(donation.donatedAt)}</td>
                  <td>
                    <Link href={`/${locale}${ROUTES.DONOR_CAMPAIGN_REPORT(donation.campaignId)}`}>
                      {donation.campaignEmoji} {donation.campaignName}
                    </Link>
                  </td>
                  <td>{donation.associationName}</td>
                  <td className="amount-teal">{fmtEur(donation.amount)}</td>
                  <td>
                    <span
                      className="badge badge-active"
                      style={{ background: `linear-gradient(to right, rgba(78,205,196,.12) ${pct}%, var(--white) ${pct}%)` }}
                    >
                      {t('table.usedAmountBadge', {
                        used: fmtEur(donation.usedAmount),
                        total: fmtEur(donation.amount),
                      })}
                    </span>
                  </td>
                  <td>
                    <button
                      type="button"
                      className="btn-icon"
                      onClick={() => onOpenTraceability(donation)}
                      aria-label={t('table.viewTraceabilityAria', {
                        date: fmtDate(donation.donatedAt),
                        association: donation.associationName,
                      })}
                    >
                      <span aria-hidden="true">🔍</span>
                    </button>
                  </td>
                  <td>
                    {donation.receiptAvailable ? (
                      <button
                        type="button"
                        className="btn-icon"
                        onClick={() => onDownloadReceipt(donation)}
                        aria-label={t('table.downloadReceiptAria', {
                          receiptNumber: donation.receiptNumber ?? donation.id,
                        })}
                      >
                        <span aria-hidden="true">📥</span>
                      </button>
                    ) : (
                      <span className="text-text-2 text-sm">{t('table.noReceipt')}</span>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      {/* ── Mobile: sort select + stacked cards ─────────────────────────────── */}
      <div className="form-group md:hidden">
        <label htmlFor={sortSelectId} className="form-label">{t('table.sortLabel')}</label>
        <select
          id={sortSelectId}
          className="form-input"
          value={`${sortKey ?? DonorDonationSort.DATE}:${sortKey ? sortDirection : SortDirection.DESC}`}
          onChange={(e) => {
            const option = SORT_OPTIONS.find((o) => o.value === e.target.value);
            if (option) onSortChange(option.key, option.direction);
          }}
        >
          {SORT_OPTIONS.map((option) => (
            <option key={option.value} value={option.value}>
              {t(`table.sortOptions.${option.key}.${option.direction === SortDirection.ASC ? 'asc' : 'desc'}`)}
            </option>
          ))}
        </select>
      </div>
      <div className="flex flex-col gap-3 md:hidden donations-cards" aria-label={t('tableLabel')} aria-busy={isLoading}>
        {donations.map((donation) => (
          <article key={donation.id} className="donation-card">
            <Link
              href={`/${locale}${ROUTES.DONOR_CAMPAIGN_REPORT(donation.campaignId)}`}
              className="donation-card-title"
            >
              {donation.campaignEmoji} {donation.campaignName}
            </Link>
            <div className="donation-card-asso">{donation.associationName}</div>
            <div className="donation-card-row">
              <span className="donation-card-label">{t('table.date')}</span>
              <span className="donation-card-value">{fmtDate(donation.donatedAt)}</span>
            </div>
            <div className="donation-card-row">
              <span className="donation-card-label">{t('table.amount')}</span>
              <span className="donation-card-amt">{fmtEur(donation.amount)}</span>
            </div>
            <div className="donation-card-row">
              <span className="donation-card-label">{t('table.usedAmount')}</span>
              <span className="donation-card-value">
                <span
                  className="badge badge-active"
                  style={{ background: `linear-gradient(to right, rgba(78,205,196,.12) ${usedPercent(donation)}%, var(--white) ${usedPercent(donation)}%)` }}
                >
                  {t('table.usedAmountBadge', {
                    used: fmtEur(donation.usedAmount),
                    total: fmtEur(donation.amount),
                  })}
                </span>
              </span>
            </div>
            <div className="donation-card-actions">
              <button
                type="button"
                className="btn btn-sm btn-ghost flex-1"
                onClick={() => onOpenTraceability(donation)}
                aria-label={t('table.viewTraceabilityAria', {
                  date: fmtDate(donation.donatedAt),
                  association: donation.associationName,
                })}
              >
                <span aria-hidden="true">🔍</span> {t('table.traceability')}
              </button>
              {donation.receiptAvailable ? (
                <button
                  type="button"
                  className="btn btn-sm btn-ghost flex-1"
                  onClick={() => onDownloadReceipt(donation)}
                  aria-label={t('table.downloadReceiptAria', {
                    receiptNumber: donation.receiptNumber ?? donation.id,
                  })}
                >
                  <span aria-hidden="true">📥</span> {t('table.receipt')}
                </button>
              ) : (
                <span className="text-text-2 text-sm flex-1 text-center">{t('table.noReceipt')}</span>
              )}
            </div>
          </article>
        ))}
      </div>
    </>
  );
}
