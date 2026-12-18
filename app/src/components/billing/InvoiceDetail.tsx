'use client';

import { useLocale, useTranslations } from 'next-intl';
import { useToastStore } from '@/stores/toastStore';
import {
  AssociationInvoiceLineKind,
  BillingInvoiceDisplayStatus,
  type AssociationInvoiceDetailDto,
  type AssociationInvoiceLineDto,
} from '@/types/billing';
import { BillingDonationsTable } from './BillingDonationsTable';
import { firstDayOfMonth, formatDay, formatEur, formatRate, lastDayOfMonth, monthYear } from './billingFormat';

interface Props {
  invoice: AssociationInvoiceDetailDto;
}

/**
 * Copies [text] to the clipboard, then toasts [successKey] (a `common.*` key); a refused clipboard is toasted too.
 */
async function copy(text: string, successKey: string): Promise<void> {
  const { addToast } = useToastStore.getState();
  try {
    await navigator.clipboard.writeText(text);
    addToast('success', successKey);
  } catch {
    addToast('error', 'billingCopyFailed');
  }
}

/**
 * Detail of an open invoice row (maquette 6, `invoiceTable` + `donsTable` + `transferBlock`): the invoice as on the
 * Qonto PDF (one row per line, then VAT and total), then each line's donations. Lines in the API's order.
 *
 * Right column only when it has content (decision A1, no « Suivi du règlement »): the contested note, and the folded
 * bank details when the API sends them — « Régler par virement », or « Régler plus tôt par virement » with its deadline
 * for an invoice postponed by e-mail 5 (Klem, 16/12/2026; maquette 6, J4). Otherwise the single-column layout
 * (`.detail.single`).
 */
export function InvoiceDetail({ invoice }: Props) {
  const t = useTranslations('dashboard.association.billing.detail');
  const locale = useLocale();
  const eur = (amount: number) => formatEur(amount, locale);
  const number = invoice.number ?? '—';

  const lineLabel = (line: AssociationInvoiceLineDto) =>
    line.kind === AssociationInvoiceLineKind.LATE
      ? t('lateLine', { month: monthYear(line.sourceMonth, locale), base: eur(line.baseAmount) })
      : t('monthLine', {
        rate: formatRate(invoice.feeRate, locale),
        from: firstDayOfMonth(line.sourceMonth, locale),
        to: lastDayOfMonth(line.sourceMonth, locale),
        base: eur(line.baseAmount),
      });

  const lineTitle = (line: AssociationInvoiceLineDto) =>
    line.kind === AssociationInvoiceLineKind.LATE
      ? t('lateDonations', { month: monthYear(line.sourceMonth, locale) })
      : t('monthDonations');

  const contested = invoice.displayStatus === BillingInvoiceDisplayStatus.CONTESTED;
  const { transfer } = invoice;
  const hasAside = contested || transfer !== null;

  return (
    <div className={`detail${hasAside ? '' : ' single'}`}>
      <div>
        <h3>{t('title', { number })}</h3>
        <div className="overflow-x-auto tw">
          <table className="cm-table dt">
            <caption className="sr-only">{t('title', { number })}</caption>
            <thead>
              <tr>
                <th scope="col">{t('designation')}</th>
                <th scope="col" className="num">{t('amount')}</th>
              </tr>
            </thead>
            <tbody>
              {invoice.lines.map((line, index) => (
                <tr key={`${line.kind}-${line.sourceMonth}-${index}`}>
                  <td>{lineLabel(line)}</td>
                  <td className="num">{eur(line.netAmount)}</td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr>
                <td>{t('vat', { rate: formatRate(invoice.vatRate, locale) })}</td>
                <td className="num">{eur(invoice.vatAmount)}</td>
              </tr>
              <tr className="ttc">
                <td>{t('total')}</td>
                <td className="num">{eur(invoice.totalAmount)}</td>
              </tr>
            </tfoot>
          </table>
        </div>
        {invoice.lines.map((line, index) => (
          <div key={`${line.kind}-${line.sourceMonth}-${index}`}>
            <h3 className="h-sub">{lineTitle(line)}</h3>
            <BillingDonationsTable donations={line.donations} caption={lineTitle(line)} baseAmount={line.baseAmount} />
          </div>
        ))}
      </div>
      {hasAside && (
        <div>
          {contested && <p className="detail-note">{t('contested')}</p>}
          {transfer && (
            <details className="how">
              <summary>{transfer.deadline ? t('transferEarly') : t('transfer')}</summary>
              <dl className="kv">
                <dt>{t('beneficiary')}</dt>
                <dd>{transfer.beneficiary}</dd>
                <dt>{t('iban')}</dt>
                <dd>
                  {transfer.iban}
                  <button
                    type="button"
                    className="mini-btn"
                    aria-label={t('copyIbanAria')}
                    onClick={() => { void copy(transfer.iban, 'billingIbanCopied'); }}
                  >
                    {t('copy')}
                  </button>
                </dd>
                <dt>{t('bic')}</dt>
                <dd>{transfer.bic}</dd>
                <dt>{t('transferAmount')}</dt>
                <dd>{eur(invoice.totalAmount)}</dd>
                <dt>{t('reference')}</dt>
                <dd>
                  {transfer.reference ?? '—'}
                  {transfer.reference && (
                    <button
                      type="button"
                      className="mini-btn"
                      aria-label={t('copyReferenceAria')}
                      onClick={() => { void copy(transfer.reference as string, 'billingReferenceCopied'); }}
                    >
                      {t('copy')}
                    </button>
                  )}
                </dd>
              </dl>
              <p className="how-note">{t('transferNote')}</p>
              {transfer.deadline && (
                <p className="how-note">{t('transferEarlyNote', { date: formatDay(transfer.deadline, locale) })}</p>
              )}
            </details>
          )}
        </div>
      )}
    </div>
  );
}
