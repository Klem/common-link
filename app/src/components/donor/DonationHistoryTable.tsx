'use client';

import Link from 'next/link';
import { useLocale, useTranslations } from 'next-intl';
import { EmptyStateCard } from '@/components/dashboard';
import { ROUTES } from '@/lib/routes';
import { DonorDonationSort, type DonorDonationDto } from '@/types/donor';
import { SortDirection } from '@/types/donor-campaign';

interface Props {
  /** One server page, already in the requested order — rendered as received, never re-sorted here. */
  donations: DonorDonationDto[];
  isLoading: boolean;
  error: string | null;
  /** Column the server sorted on, or null for its default order (newest first, no header highlighted). */
  sortKey: DonorDonationSort | null;
  sortDirection: SortDirection;
  /** Asks for a server-side sort on [key] (the owner flips the direction / resets the page). */
  onSort: (key: DonorDonationSort) => void;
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
 */
export function DonationHistoryTable({
  donations,
  isLoading,
  error,
  sortKey,
  sortDirection,
  onSort,
  onDownloadReceipt,
  onOpenTraceability,
}: Props) {
  const t = useTranslations('dashboard.donor.donations');
  const locale = useLocale();

  function sortButton(key: DonorDonationSort, label: string) {
    const active = sortKey === key;
    const nextDirection = active && sortDirection === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC;
    const aria = nextDirection === SortDirection.ASC
      ? t('table.sortAscendingAria', { column: label })
      : t('table.sortDescendingAria', { column: label });
    return (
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
    );
  }

  if (isLoading) {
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
        <table className="cm-table" aria-label={t('tableLabel')}>
          <caption className="sr-only">{t('tableLabel')}</caption>
          <thead>
            <tr>
              <th scope="col">{sortButton(DonorDonationSort.DATE, t('table.date'))}</th>
              <th scope="col">{sortButton(DonorDonationSort.PROJECT, t('table.project'))}</th>
              <th scope="col">{sortButton(DonorDonationSort.ASSOCIATION, t('table.association'))}</th>
              <th scope="col">{sortButton(DonorDonationSort.AMOUNT, t('table.amount'))}</th>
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

      {/* ── Mobile: stacked cards ──────────────────────────────────────────── */}
      <div className="flex flex-col gap-3 md:hidden donations-cards" aria-label={t('tableLabel')}>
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
