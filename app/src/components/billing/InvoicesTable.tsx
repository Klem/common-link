'use client';

import { Fragment, useState } from 'react';
import { useLocale, useTranslations } from 'next-intl';
import { downloadAssociationInvoicePdf, getAssociationInvoice } from '@/lib/api/billing';
import { useToastStore } from '@/stores/toastStore';
import {
  AssociationInvoiceSortKey,
  defaultAssociationInvoiceSortDirection,
  type AssociationInvoiceDetailDto,
  type AssociationInvoiceSummaryDto,
} from '@/types/billing';
import { SortDirection } from '@/types/donor-campaign';
import { InvoiceDetail } from './InvoiceDetail';
import { InvoiceStatusBadge } from './InvoiceStatusBadge';
import { formatEur, monthYearLabel } from './billingFormat';

interface Props {
  /** One server page, already in the requested order: rendered as received, never re-sorted here. */
  invoices: AssociationInvoiceSummaryDto[];
  /**
   * True while a page loads. The loading text shows only while nothing was received yet; a reload (sort, page) keeps
   * the rows with `aria-busy="true"` so the activated control keeps the focus.
   */
  isLoading: boolean;
  /** Whether anything was received yet (an empty first page included). */
  loaded: boolean;
  loadFailed: boolean;
  sortKey: AssociationInvoiceSortKey;
  sortDirection: SortDirection;
  /** Asks for a server-side sort on [key] (the hook flips the direction and goes back to page 0). */
  onSort: (key: AssociationInvoiceSortKey) => void;
  page: number;
  totalPages: number;
  onPageChange: (page: number) => void;
}

/** Detail of an invoice as loaded on its first opening. */
type DetailEntry = { status: 'loading' } | { status: 'failed' } | { status: 'loaded'; invoice: AssociationInvoiceDetailDto };

/** The mockup's chevron of the row toggle. */
function Chevron() {
  return (
    <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M9 6l6 6-6 6" />
    </svg>
  );
}

/** The mockup's download icon of the PDF button. */
function DownloadIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M12 3v12M7 10l5 5 5-5M5 21h14" />
    </svg>
  );
}

/**
 * Card « Vos factures » of the Billing screen (maquette 6, `renderInvoices`), on the app's table standard (`cm-table`,
 * `DonationHistoryTable`): Mois and Montant TTC sorted by the server, status badge, PDF download when the API stored
 * one, server pagination below. A row opens its detail below it, one row at a time (`FundUsageTable`); the detail is
 * loaded on the first opening and kept per invoice (a failed load is retried on the next opening).
 */
export function InvoicesTable({
  invoices,
  isLoading,
  loaded,
  loadFailed,
  sortKey,
  sortDirection,
  onSort,
  page,
  totalPages,
  onPageChange,
}: Props) {
  const t = useTranslations('dashboard.association.billing.invoices');
  const tDetail = useTranslations('dashboard.association.billing.detail');
  const locale = useLocale();
  const [openInvoiceId, setOpenInvoiceId] = useState<string | null>(null);
  const [details, setDetails] = useState<Record<string, DetailEntry>>({});

  const toggle = (invoiceId: string) => {
    if (openInvoiceId === invoiceId) {
      setOpenInvoiceId(null);
      return;
    }
    setOpenInvoiceId(invoiceId);
    const entry = details[invoiceId];
    if (entry && entry.status !== 'failed') return;
    setDetails((all) => ({ ...all, [invoiceId]: { status: 'loading' } }));
    getAssociationInvoice(invoiceId)
      .then((invoice) => setDetails((all) => ({ ...all, [invoiceId]: { status: 'loaded', invoice } })))
      .catch(() => setDetails((all) => ({ ...all, [invoiceId]: { status: 'failed' } })));
  };

  const downloadPdf = (invoice: AssociationInvoiceSummaryDto) => {
    downloadAssociationInvoicePdf(invoice.id, invoice.number).catch(() => {
      useToastStore.getState().addToast('error', 'errors.serverError');
    });
  };

  /** Sortable header: `<th aria-sort>` around the `th-sort` button, whose label says what a click does. */
  function sortHeader(key: AssociationInvoiceSortKey, label: string, className?: string) {
    const active = sortKey === key;
    const nextDirection = active
      ? (sortDirection === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC)
      : defaultAssociationInvoiceSortDirection[key];
    const aria = nextDirection === SortDirection.ASC
      ? t('sortAscendingAria', { column: label })
      : t('sortDescendingAria', { column: label });
    return (
      <th
        scope="col"
        className={className}
        aria-sort={active ? (sortDirection === SortDirection.ASC ? 'ascending' : 'descending') : 'none'}
      >
        <button type="button" className={`th-sort${active ? ' active' : ''}`} onClick={() => onSort(key)} aria-label={aria}>
          {label}
          <span className={`th-sort-chev${active && sortDirection === SortDirection.DESC ? ' desc' : ''}`} aria-hidden="true">
            ▲
          </span>
        </button>
      </th>
    );
  }

  const detailContent = (invoiceId: string) => {
    const entry = details[invoiceId];
    if (!entry || entry.status === 'loading') {
      return <p className="cm-table-empty" aria-live="polite">{tDetail('loading')}</p>;
    }
    if (entry.status === 'failed') return <p className="cm-table-error" role="alert">{tDetail('loadError')}</p>;
    return <InvoiceDetail invoice={entry.invoice} />;
  };

  let content;
  if (!loaded && isLoading) {
    content = <p className="cm-table-empty" aria-live="polite">{t('loading')}</p>;
  } else if (loadFailed) {
    content = <p className="cm-table-error" role="alert">{t('loadError')}</p>;
  } else if (invoices.length === 0) {
    content = <p className="cm-table-empty">{t('empty')}</p>;
  } else {
    content = (
      <>
        <div className="overflow-x-auto tw">
          <table className="cm-table" aria-busy={isLoading}>
            <caption className="sr-only">{t('caption')}</caption>
            <thead>
              <tr>
                {sortHeader(AssociationInvoiceSortKey.PERIOD, t('month'))}
                {sortHeader(AssociationInvoiceSortKey.AMOUNT, t('amount'), 'num')}
                <th scope="col">{t('status')}</th>
                <th scope="col"><span className="sr-only">{t('download')}</span></th>
              </tr>
            </thead>
            <tbody>
              {invoices.map((invoice) => {
                const open = openInvoiceId === invoice.id;
                const detailId = `billing-inv-${invoice.id}`;
                const month = monthYearLabel(invoice.periodMonth, locale);
                return (
                  <Fragment key={invoice.id}>
                    <tr className="inv-row">
                      <td>
                        <button
                          type="button"
                          className="inv-toggle"
                          aria-expanded={open}
                          aria-controls={detailId}
                          onClick={() => toggle(invoice.id)}
                        >
                          <Chevron />
                          {month}
                        </button>
                      </td>
                      <td className="num"><strong>{formatEur(invoice.totalAmount, locale)}</strong></td>
                      <td><InvoiceStatusBadge status={invoice.displayStatus} date={invoice.displayDate} /></td>
                      <td>
                        {invoice.pdfAvailable && (
                          <button
                            type="button"
                            className="pdf-btn"
                            aria-label={t('pdfAria', { month })}
                            onClick={() => downloadPdf(invoice)}
                          >
                            <DownloadIcon />
                            {t('pdf')}
                          </button>
                        )}
                      </td>
                    </tr>
                    <tr className="inv-detail" id={detailId} hidden={!open}>
                      <td colSpan={4}>{open && detailContent(invoice.id)}</td>
                    </tr>
                  </Fragment>
                );
              })}
            </tbody>
          </table>
        </div>
        {totalPages > 1 && (
          <nav className="flex items-center justify-center gap-2 py-4" aria-label={t('pagination')}>
            <button type="button" className="btn btn-ghost btn-sm" disabled={page === 0} onClick={() => onPageChange(page - 1)}>
              {t('previous')}
            </button>
            <span className="text-sm text-text-2">{t('pageOf', { page: page + 1, totalPages })}</span>
            <button
              type="button"
              className="btn btn-ghost btn-sm"
              disabled={page >= totalPages - 1}
              onClick={() => onPageChange(page + 1)}
            >
              {t('next')}
            </button>
          </nav>
        )}
      </>
    );
  }

  return (
    <section className="card card-no-hover" aria-labelledby="billing-inv-title">
      <div className="card-h">
        <h2 id="billing-inv-title">{t('title')}</h2>
      </div>
      {content}
    </section>
  );
}
