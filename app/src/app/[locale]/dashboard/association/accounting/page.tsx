'use client';

import { useTranslations } from 'next-intl';
import { Topbar } from '@/components/dashboard';

/**
 * Accounting page (« Comptabilité ») of the association: receipts and expenses of every campaign, ready for the
 * treasurer (accounting-export sprint). This skeleton holds the page head and the slots of the action banner
 * (EXP-11) and of the « Recettes et dépenses » card (EXP-8).
 */
export default function AccountingPage() {
  const t = useTranslations('dashboard');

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
        <div data-testid="accounting-card" />
      </div>
    </div>
  );
}
