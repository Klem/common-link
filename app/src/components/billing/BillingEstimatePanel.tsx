'use client';

import { useState } from 'react';
import { useLocale, useTranslations } from 'next-intl';
import type { AssociationBillingSummaryDto } from '@/types/billing';
import { BillingDonationsTable } from './BillingDonationsTable';
import { formatEur, monthNameOfDay, monthYearLabel } from './billingFormat';

interface Props {
  /** The summary, null until received. */
  summary: AssociationBillingSummaryDto | null;
  isLoading: boolean;
  loadFailed: boolean;
}

/** The mockup's calendar icon of the next-invoice box. */
function CalendarIcon() {
  return (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="#32327D" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <rect x="3" y="5" width="18" height="16" rx="2" />
      <path d="M16 3v4M8 3v4M3 10h18" />
    </svg>
  );
}

/**
 * Panel « Ce mois-ci » of the Billing screen (maquette 6, `renderEstimate`): the estimate of the current month excluding
 * VAT, its total and base, when it will be invoiced and how it will be paid (debit date, or transfer), and the list of
 * the month's donations behind a toggle. No estimate (no donation): 0,00 €, « Aucun don encaissé ce mois-ci. » and no
 * invoice next month.
 */
export function BillingEstimatePanel({ summary, isLoading, loadFailed }: Props) {
  const t = useTranslations('dashboard.association.billing.estimate');
  const locale = useLocale();
  const [listOpen, setListOpen] = useState(false);
  const listId = 'billing-est-list';

  let body;
  if (!summary) {
    body = loadFailed
      ? <p className="cm-table-error" role="alert">{t('loadError')}</p>
      : isLoading ? <p className="cm-table-empty" aria-live="polite">{t('loading')}</p> : null;
  } else {
    const { estimate } = summary;
    const invoiceMonth = monthNameOfDay(summary.nextInvoiceDate, locale);
    const next = !estimate
      ? t('nextNone', { month: invoiceMonth })
      : summary.nextDebitDate
        ? t('nextDebit', { invoiceMonth, debitMonth: monthNameOfDay(summary.nextDebitDate, locale) })
        : t('nextTransfer', { month: invoiceMonth });
    const donations = estimate?.donations ?? [];
    body = (
      <>
        <div className="est-period">{t('period', { month: monthYearLabel(summary.period, locale) })}</div>
        <div className="est-amount">
          <span className="est-big">{formatEur(estimate?.net ?? 0, locale)}</span>
          <span className="est-unit">{t('unit')}</span>
        </div>
        <div className="est-sub">
          {estimate
            ? t('sub', { total: formatEur(estimate.total, locale), base: formatEur(estimate.base, locale) })
            : t('none')}
        </div>
        <div className="est-next">
          <CalendarIcon />
          <span>{next}</span>
        </div>
        {donations.length > 0 && (
          <>
            <button
              type="button"
              className="link-btn"
              aria-expanded={listOpen}
              aria-controls={listId}
              onClick={() => setListOpen((open) => !open)}
            >
              {listOpen ? t('hide') : t('show', { count: estimate?.donationCount ?? donations.length })}
            </button>
            <div className="est-list" id={listId} hidden={!listOpen}>
              {listOpen && <BillingDonationsTable donations={donations} caption={t('donationsCaption')} />}
            </div>
          </>
        )}
      </>
    );
  }

  return (
    <section className="panel" aria-labelledby="billing-est-title">
      <h2 id="billing-est-title">{t('title')}</h2>
      {body}
    </section>
  );
}
