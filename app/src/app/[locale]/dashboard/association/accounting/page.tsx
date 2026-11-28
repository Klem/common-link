'use client';

import { useTranslations } from 'next-intl';
import { Topbar } from '@/components/dashboard';
import { AccountingCard } from '@/components/accounting/AccountingCard';
import { useAccountingSummary } from '@/hooks/accounting/useAccountingSummary';

/**
 * Accounting page (« Comptabilité ») of the association: receipts and expenses of every campaign, ready for the
 * treasurer (accounting-export sprint). This skeleton holds the page head and the slots of the action banner
 * (EXP-11) and the « Recettes et dépenses » card (EXP-8). The summary is loaded once here: the card reads
 * `firstOperationDate` / `totalCount` from it and the banner (EXP-11) will read the same instance.
 */
export default function AccountingPage() {
  const t = useTranslations('dashboard');
  const summary = useAccountingSummary();

  return (
    <div>
      <Topbar title={t('nav.accounting')} />
      <div className="page">
        <div className="page-head">
          <div>
            <h1>{t('nav.accounting')}</h1>
            <p>{t('association.accounting.page.subtitle')}</p>
          </div>
        </div>
        <section className="acx-hero" aria-live="polite" data-testid="accounting-hero" />
        <AccountingCard summary={summary} />
      </div>
    </div>
  );
}
