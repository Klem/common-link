'use client';

import type { ReactNode } from 'react';
import Link from 'next/link';
import { useLocale, useTranslations } from 'next-intl';
import { ROUTES } from '@/lib/routes';
import { DirectDebitMandateTabState, type DirectDebitMandateStateDto } from '@/types/directDebitMandate';
import { formatDay } from './billingFormat';

interface Props {
  /** The direct debit mandate state (`useDirectDebitMandate`), null until the first read succeeds. */
  mandate: DirectDebitMandateStateDto | null;
  isLoading: boolean;
  loadFailed: boolean;
  /**
   * An invoice is « À régler par virement » (`summary.hasInvoiceToPayByTransfer`): the J3 sentence on invoices due is
   * shown only then, and it selects the bank details line of banner B4c (over the announced debit day).
   */
  hasInvoiceToPayByTransfer: boolean;
  /**
   * Day since which a curator suspended the collection for non-payment (billing sprint part 2, point 4): banner B4c at
   * the top of the panel, whatever the mandate state; null when not suspended (nothing shown at the lifting).
   */
  nonPaymentSuspendedOn: string | null;
  /**
   * Debit day announced for the invoices taken up on a new mandate (`dueInvoicesDebitOn`): second line of banner B4c
   * when no invoice is to pay by transfer; null when none is announced or the dates differ.
   */
  dueInvoicesDebitOn: string | null;
}

/** Settings, tab « Mandat de prélèvement ». */
const DEBIT_MANDATE_TAB = `${ROUTES.ASSOCIATION_PROFILE}?tab=debitMandate`;
/** Same tab with the signer form of a revoked mandate opened (`sign=1`, read by the Settings page). */
const DEBIT_MANDATE_SIGN = `${DEBIT_MANDATE_TAB}&sign=1`;

/** A day of the mandate as dd/MM/yyyy, « — » when the API sent none. */
function day(value: string | null, locale: string): string {
  return value ? formatDay(value, locale) : '—';
}

/**
 * Panel « Comment vous payez » of the Billing screen (maquette 6, `renderPay`), from the direct debit mandate state:
 * - ACTIVE (a replacement in progress included): debit on the 15th, debited account with « Changer de compte », and
 *   « Comment ça marche ? » (4 steps, refusal note, mandate signature date and RUM).
 * - REVOKED by the association's button (Q4): neutral information; otherwise (bank, writing, J3) the alert, the sentence
 *   on invoices due by transfer while one is, then « Signer un nouveau mandat de prélèvement » (signer form opened).
 * - NONE, SIGNATURE_IN_PROGRESS, LAPSED (absent from the mockup, approved texts): a sentence and a link to the tab.
 *
 * While the collection is suspended for non-payment, banner B4c (`pay-alert`, the alert of the revocation J3) comes
 * first, above any of these, in Julian's words of 17/12 (never « impayé »): since when and « reprend dès que vos factures
 * dues sont réglées », then the bank details line when an invoice is to pay by transfer, else the announced debit day of
 * the invoices taken up on a new mandate when there is one, else no second line.
 */
export function BillingPaymentPanel({
  mandate,
  isLoading,
  loadFailed,
  hasInvoiceToPayByTransfer,
  nonPaymentSuspendedOn,
  dueInvoicesDebitOn,
}: Props) {
  const t = useTranslations('dashboard.association.billing.pay');
  const locale = useLocale();
  const href = (path: string) => `/${locale}${path}`;
  const cta = (path: string, label: string) => (
    <Link href={href(path)} className="cta-btn">{label}</Link>
  );

  let body: ReactNode = null;
  if (!mandate) {
    if (loadFailed) body = <p className="cm-table-error" role="alert">{t('loadError')}</p>;
    else if (isLoading) body = <p className="cm-table-empty" aria-live="polite">{t('loading')}</p>;
  } else if (mandate.state === DirectDebitMandateTabState.ACTIVE) {
    body = (
      <>
        <p className="pay-lead">{t('activeLead')}</p>
        <dl className="kv">
          <dt>{t('account')}</dt>
          <dd>
            {mandate.maskedIban ?? '—'}
            <Link href={href(DEBIT_MANDATE_TAB)} className="mini-btn">{t('changeAccount')}</Link>
          </dd>
        </dl>
        <details className="how">
          <summary>{t('how')}</summary>
          <ol className="steps">
            {(['step1', 'step2', 'step3', 'step4'] as const).map((step) => (
              <li key={step}><span>{t.rich(step, { strong: (chunks) => <strong>{chunks}</strong> })}</span></li>
            ))}
          </ol>
          <p className="how-note">{t.rich('refusedNote', { strong: (chunks) => <strong>{chunks}</strong> })}</p>
          <dl className="kv">
            <dt>{t('mandate')}</dt>
            <dd>{t('signedOn', { date: day(mandate.signedOn, locale) })}</dd>
            <dt>{t('rum')}</dt>
            <dd>{mandate.uniqueMandateReference ?? '—'}</dd>
          </dl>
        </details>
      </>
    );
  } else if (mandate.state === DirectDebitMandateTabState.REVOKED) {
    const date = day(mandate.revokedOn, locale);
    body = mandate.revokedByAssociation ? (
      <>
        <p className="pay-info">{t('revokedByAssociation', { date })}</p>
        {cta(DEBIT_MANDATE_SIGN, t('signNew'))}
      </>
    ) : (
      <>
        <p className="pay-alert">{t('revoked', { date })}</p>
        {hasInvoiceToPayByTransfer && <p className="pay-lead">{t('revokedTransfer')}</p>}
        {cta(DEBIT_MANDATE_SIGN, t('signNew'))}
      </>
    );
  } else if (mandate.state === DirectDebitMandateTabState.LAPSED) {
    body = (
      <>
        <p className="pay-alert">{t('lapsed', { date: day(mandate.lapsesOn, locale) })}</p>
        {cta(DEBIT_MANDATE_TAB, t('signNew'))}
      </>
    );
  } else if (mandate.state === DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS) {
    body = (
      <>
        <p className="pay-lead">{t('inProgressLead')}</p>
        {cta(DEBIT_MANDATE_TAB, t('view'))}
      </>
    );
  } else {
    body = (
      <>
        <p className="pay-lead">{t('noneLead')}</p>
        {cta(DEBIT_MANDATE_TAB, t('sign'))}
      </>
    );
  }

  return (
    <section className="panel" aria-labelledby="billing-pay-title">
      <h2 id="billing-pay-title">{t('title')}</h2>
      {nonPaymentSuspendedOn && (
        <div className="pay-alert" role="alert">
          <p>{t('nonPaymentSuspended', { date: formatDay(nonPaymentSuspendedOn, locale) })}</p>
          {hasInvoiceToPayByTransfer ? (
            <p>{t('nonPaymentSuspendedTransfer')}</p>
          ) : dueInvoicesDebitOn && (
            <p>{t('nonPaymentSuspendedDebit', { date: formatDay(dueInvoicesDebitOn, locale) })}</p>
          )}
        </div>
      )}
      {body}
    </section>
  );
}
