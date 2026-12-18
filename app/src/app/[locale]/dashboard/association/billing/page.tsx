'use client';

import { useTranslations } from 'next-intl';
import { Topbar } from '@/components/dashboard';
import { BillingEstimatePanel } from '@/components/billing/BillingEstimatePanel';
import { BillingPaymentPanel } from '@/components/billing/BillingPaymentPanel';
import { InvoicesTable } from '@/components/billing/InvoicesTable';
import { useAssociationBillingSummary } from '@/hooks/dashboard/useAssociationBillingSummary';
import { useAssociationInvoices } from '@/hooks/dashboard/useAssociationInvoices';
import { useDirectDebitMandate } from '@/hooks/dashboard/useDirectDebitMandate';

/**
 * Billing page (« Facturation ») of the association (billing sprint F8, maquette 6 of 16/12), read-only:
 * - « Ce mois-ci »: estimate of the current month ({@link useAssociationBillingSummary}).
 * - « Comment vous payez »: from the direct debit mandate state ({@link useDirectDebitMandate}), with links to the
 *   Settings tab « Mandat de prélèvement ».
 * - « Vos factures »: the monthly invoices, sorted and paged by the server ({@link useAssociationInvoices}).
 *
 * Every rule of the screen's CSS is scoped under the `.billing` root (maquette 6 classes, some names exist globally).
 */
export default function AssociationBillingPage() {
  const t = useTranslations('dashboard');
  const { summary, isLoading: summaryLoading, loadFailed: summaryFailed } = useAssociationBillingSummary();
  const { state: mandate, isLoading: mandateLoading, loadFailed: mandateFailed } = useDirectDebitMandate();
  const { invoicesPage, page, sort, direction, isLoading, loadFailed, setPage, toggleSort } = useAssociationInvoices();

  return (
    <div>
      <Topbar title={t('nav.billing')} />
      <div className="page billing">
        <div className="page-head">
          <h1>{t('association.billing.title')}</h1>
        </div>
        <div className="top-grid">
          <BillingEstimatePanel summary={summary} isLoading={summaryLoading} loadFailed={summaryFailed} />
          <BillingPaymentPanel
            mandate={mandate}
            isLoading={mandateLoading}
            loadFailed={mandateFailed}
            hasInvoiceToPayByTransfer={summary?.hasInvoiceToPayByTransfer ?? mandate?.invoicesToPayByTransfer ?? false}
            nonPaymentSuspendedOn={summary?.nonPaymentSuspendedOn ?? mandate?.nonPaymentSuspendedOn ?? null}
            dueInvoicesDebitOn={summary?.dueInvoicesDebitOn ?? mandate?.dueInvoicesDebitOn ?? null}
          />
        </div>
        <InvoicesTable
          invoices={invoicesPage?.content ?? []}
          isLoading={isLoading}
          loaded={invoicesPage !== null}
          loadFailed={loadFailed}
          sortKey={sort}
          sortDirection={direction}
          onSort={toggleSort}
          page={page}
          totalPages={invoicesPage?.totalPages ?? 0}
          onPageChange={setPage}
        />
      </div>
    </div>
  );
}
