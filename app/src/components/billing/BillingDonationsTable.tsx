'use client';

import { useLocale, useTranslations } from 'next-intl';
import type { AssociationBilledDonationDto } from '@/types/billing';
import { formatDayMonth, formatEur } from './billingFormat';

interface Props {
  donations: AssociationBilledDonationDto[];
  /** Screen-reader caption of the table. */
  caption: string;
  /** « Total des dons (base) » footer amount; no footer when undefined (the estimate's list). */
  baseAmount?: number;
}

/**
 * The donations of an invoice line or of the current month's estimate (maquette 6 `donsTable`): date, campaign,
 * amount, in the order received. No per-donation fee: rounded per donation it would not add up to the line.
 */
export function BillingDonationsTable({ donations, caption, baseAmount }: Props) {
  const t = useTranslations('dashboard.association.billing.detail');
  const locale = useLocale();
  return (
    <div className="overflow-x-auto tw">
      <table className="cm-table dt">
        <caption className="sr-only">{caption}</caption>
        <thead>
          <tr>
            <th scope="col">{t('date')}</th>
            <th scope="col">{t('campaign')}</th>
            <th scope="col" className="num">{t('donation')}</th>
          </tr>
        </thead>
        <tbody>
          {donations.map((donation, index) => (
            <tr key={`${donation.date}-${index}`}>
              <td>{formatDayMonth(donation.date, locale)}</td>
              <td>{donation.campaignTitle}</td>
              <td className="num">{formatEur(donation.amount, locale)}</td>
            </tr>
          ))}
        </tbody>
        {baseAmount !== undefined && (
          <tfoot>
            <tr>
              <td colSpan={2}>{t('donationsTotal')}</td>
              <td className="num">{formatEur(baseAmount, locale)}</td>
            </tr>
          </tfoot>
        )}
      </table>
    </div>
  );
}
