'use client';

import { useLocale, useTranslations } from 'next-intl';
import { BillingInvoiceDisplayStatus } from '@/types/billing';
import { formatDayMonth } from './billingFormat';

/** Colour of each status (maquette 6 `.b-*`): scheduled, sent, paid, an incident, or to pay by transfer. */
const BADGE_CLASS: Record<BillingInvoiceDisplayStatus, string> = {
  [BillingInvoiceDisplayStatus.DEBIT_SCHEDULED]: 'b-sched',
  [BillingInvoiceDisplayStatus.DEBIT_SENT]: 'b-sent',
  [BillingInvoiceDisplayStatus.SETTLED]: 'b-paid',
  [BillingInvoiceDisplayStatus.REFUSED_RETRY]: 'b-retry',
  [BillingInvoiceDisplayStatus.REFUNDED_RETRY]: 'b-retry',
  [BillingInvoiceDisplayStatus.POSTPONED]: 'b-retry',
  [BillingInvoiceDisplayStatus.REFUSED]: 'b-retry',
  [BillingInvoiceDisplayStatus.REFUNDED]: 'b-retry',
  [BillingInvoiceDisplayStatus.CONTESTED]: 'b-retry',
  [BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER]: 'b-transfer',
};

/**
 * Label of a status sent without its date (the API documents one for these statuses; never « le — »): the dated
 * retries fall back to « Refusé » / « Remboursé par votre banque », the others to `statusUndated.*`.
 */
const UNDATED_KEY: Partial<Record<BillingInvoiceDisplayStatus, string>> = {
  [BillingInvoiceDisplayStatus.DEBIT_SCHEDULED]: 'statusUndated.DEBIT_SCHEDULED',
  [BillingInvoiceDisplayStatus.DEBIT_SENT]: 'statusUndated.DEBIT_SENT',
  [BillingInvoiceDisplayStatus.SETTLED]: 'statusUndated.SETTLED',
  [BillingInvoiceDisplayStatus.POSTPONED]: 'statusUndated.POSTPONED',
  [BillingInvoiceDisplayStatus.REFUSED_RETRY]: 'status.REFUSED',
  [BillingInvoiceDisplayStatus.REFUNDED_RETRY]: 'status.REFUNDED',
};

interface Props {
  status: BillingInvoiceDisplayStatus;
  /** `yyyy-MM-dd` date of the status, shown dd/MM; null for the statuses without one. */
  date: string | null;
}

/** Status badge of an invoice row (maquette 6 `.badge .b-*`), e.g. « Prélèvement prévu le 15/03 ». */
export function InvoiceStatusBadge({ status, date }: Props) {
  const t = useTranslations('dashboard.association.billing');
  const locale = useLocale();
  const undated = UNDATED_KEY[status];
  const label = date
    ? t(`status.${status}` as Parameters<typeof t>[0], { date: formatDayMonth(date, locale) })
    : t((undated ?? `status.${status}`) as Parameters<typeof t>[0]);
  return <span className={`badge ${BADGE_CLASS[status]}`}>{label}</span>;
}
