'use client';

import { useMemo, useState } from 'react';
import { useLocale, useTranslations } from 'next-intl';
import {
  contestAdminInvoice,
  liftAdminSuspension,
  resumeAdminInvoice,
  suspendAdminAssociation,
} from '@/lib/api/adminBilling';
import { useAdminInvoices } from '@/hooks/admin/useAdminInvoices';
import { useAdminBillingSuspension } from '@/hooks/admin/useAdminBillingSuspension';
import { useToastStore } from '@/stores/toastStore';
import { ConfirmDialog } from '@/components/ui/ConfirmDialog';
import { formatDay, formatEur, monthYearLabel } from '@/components/billing/billingFormat';
import {
  AdminBillingInvoiceStatus,
  AdminInvoiceAction,
  AdminInvoiceSortKey,
  AdminSuspensionAction,
  BILLING_SUSPENSION_REASON_MAX_LENGTH,
  adminInvoiceActionOf,
  adminSuspensionActionOf,
  defaultAdminInvoiceSortDirection,
  type AdminBillingInvoiceDto,
} from '@/types/adminBilling';
import { SortDirection } from '@/types/donor-campaign';

interface Props {
  associationId: string;
}

/** HTTP status of a rejected call, if any. */
const httpStatusOf = (err: unknown): number | undefined =>
  (err as { response?: { status?: number } } | null)?.response?.status;

/** Error of the reason field of a suspension or its lifting (value = i18n key under `curator.dossier.billing.suspension`). */
const SuspensionReasonError = {
  REQUIRED: 'reasonRequired',
  TOO_LONG: 'reasonTooLong',
} as const;
type SuspensionReasonError = typeof SuspensionReasonError[keyof typeof SuspensionReasonError];

/** Validation mirrored from `BillingSuspensionService` (rule 8): required after trim, at most 500 characters. */
const suspensionReasonError = (reason: string): SuspensionReasonError | null => {
  const trimmed = reason.trim();
  if (trimmed.length === 0) return SuspensionReasonError.REQUIRED;
  if (trimmed.length > BILLING_SUSPENSION_REASON_MAX_LENGTH) return SuspensionReasonError.TOO_LONG;
  return null;
};

/**
 * Curator card « Factures CommonLink » of an association (billing sprint part 2, point 3): its invoices on the table
 * standard (`cm-table`; Mois and Montant TTC sorted client-side over the whole list the API returns), the internal status
 * with its reason in plain words, the date announced, the contestation, and per row « Contestation en cours » or
 * « Reprendre » behind a confirmation. After a contestation whose debit already left for the bank, a notice says so. A
 * 409 (the invoice changed meanwhile) → toast and the list read again. Loads independently by `associationId`.
 *
 * Point 4 (suspension for non-payment, F9): per invoice « à régler par virement », since when (B4a: the 15 days are
 * the curator's call); the suspension in force (since when, by whom, why); « Suspendre pour impayé » while an invoice
 * is « à régler par virement » and nothing is suspended, « Lever la suspension » while suspended, each behind a dialog
 * with a required reason (same limits as the API: 422 otherwise). A 409 (the situation changed meanwhile) → toast and
 * both reads again.
 */
export function AdminInvoicesCard({ associationId }: Props) {
  const t = useTranslations('curator.dossier.billing');
  const locale = useLocale();
  // The suspension is read after each load of the list (never in parallel): `reload` reads both again.
  const { invoices, isLoading, loadFailed, loadsFinished, reload } = useAdminInvoices(associationId);
  const { suspension, loadFailed: suspensionLoadFailed, setSuspension } = useAdminBillingSuspension(associationId, loadsFinished);
  const [suspensionPending, setSuspensionPending] = useState<AdminSuspensionAction | null>(null);
  const [suspensionReason, setSuspensionReason] = useState('');
  const [showReasonError, setShowReasonError] = useState(false);
  /** The API refused the reason (422) although it passed the checks here. */
  const [reasonRejected, setReasonRejected] = useState(false);
  const [suspensionBusy, setSuspensionBusy] = useState(false);
  const [sortKey, setSortKey] = useState<AdminInvoiceSortKey>(AdminInvoiceSortKey.PERIOD);
  const [sortDirection, setSortDirection] = useState<SortDirection>(
    defaultAdminInvoiceSortDirection[AdminInvoiceSortKey.PERIOD],
  );
  const [pending, setPending] = useState<{ invoice: AdminBillingInvoiceDto; action: AdminInvoiceAction } | null>(null);
  const [busyInvoiceId, setBusyInvoiceId] = useState<string | null>(null);
  /** Invoices contested while their debit had already left for the bank: kept across the reloads of the list. */
  const [debitsAlreadySent, setDebitsAlreadySent] = useState<AdminBillingInvoiceDto[]>([]);

  const sorted = useMemo(() => {
    if (!invoices) return [];
    const factor = sortDirection === SortDirection.ASC ? 1 : -1;
    return [...invoices].sort((a, b) => {
      const primary = sortKey === AdminInvoiceSortKey.AMOUNT
        ? a.totalAmount - b.totalAmount
        : a.periodMonth.localeCompare(b.periodMonth);
      if (primary !== 0) return primary * factor;
      return b.periodMonth.localeCompare(a.periodMonth) || a.id.localeCompare(b.id);
    });
  }, [invoices, sortKey, sortDirection]);

  const toggleSort = (key: AdminInvoiceSortKey) => {
    if (key === sortKey) {
      setSortDirection((d) => (d === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC));
    } else {
      setSortKey(key);
      setSortDirection(defaultAdminInvoiceSortDirection[key]);
    }
  };

  const numberOf = (invoice: AdminBillingInvoiceDto) => invoice.number ?? '—';
  const monthOf = (invoice: AdminBillingInvoiceDto) => monthYearLabel(invoice.periodMonth, locale);

  /** Day of an instant as the curator reads it in Paris. */
  const instantDay = (iso: string) =>
    new Date(iso).toLocaleDateString(locale, { day: '2-digit', month: '2-digit', year: 'numeric', timeZone: 'Europe/Paris' });

  const reasonOf = (invoice: AdminBillingInvoiceDto): string | null => {
    if (invoice.status === AdminBillingInvoiceStatus.TRANSFER_DUE && invoice.transferReason) {
      return t(`transferReason.${invoice.transferReason}`);
    }
    if (invoice.status === AdminBillingInvoiceStatus.SETTLEMENT_FAILED && invoice.settlementProblem) {
      return t(`settlementProblem.${invoice.settlementProblem}`);
    }
    return null;
  };

  const announcedOf = (invoice: AdminBillingInvoiceDto): string => {
    if (!invoice.announcedSettlementDate) return '—';
    const date = formatDay(invoice.announcedSettlementDate, locale);
    return invoice.announcedSettlement ? t(`announced.${invoice.announcedSettlement}`, { date }) : date;
  };

  const run = async (invoice: AdminBillingInvoiceDto, action: AdminInvoiceAction) => {
    setPending(null);
    setBusyInvoiceId(invoice.id);
    const { addToast } = useToastStore.getState();
    try {
      if (action === AdminInvoiceAction.CONTEST) {
        const result = await contestAdminInvoice(associationId, invoice.id);
        if (result.debitAlreadySent) {
          setDebitsAlreadySent((all) => [...all.filter((i) => i.id !== invoice.id), result.invoice]);
        }
      } else {
        await resumeAdminInvoice(associationId, invoice.id);
        setDebitsAlreadySent((all) => all.filter((i) => i.id !== invoice.id));
      }
      reload();
    } catch (err) {
      if (httpStatusOf(err) === 409) {
        addToast('warning', 'errors.billingInvoiceChanged');
        reload();
      } else {
        addToast('error', 'errors.serverError');
      }
    } finally {
      setBusyInvoiceId(null);
    }
  };

  const openSuspensionDialog = (action: AdminSuspensionAction) => {
    setSuspensionReason('');
    setShowReasonError(false);
    setReasonRejected(false);
    setSuspensionPending(action);
  };

  const reasonError = suspensionReasonError(suspensionReason);

  /** Suspends or lifts with the reason given, once it passes the same checks as the API. */
  const confirmSuspension = async () => {
    if (!suspensionPending) return;
    if (reasonError) {
      setShowReasonError(true);
      return;
    }
    const action = suspensionPending;
    setReasonRejected(false);
    setSuspensionBusy(true);
    const { addToast } = useToastStore.getState();
    try {
      const reason = suspensionReason.trim();
      const state = action === AdminSuspensionAction.SUSPEND
        ? await suspendAdminAssociation(associationId, reason)
        : await liftAdminSuspension(associationId, reason);
      setSuspension(state);
      setSuspensionPending(null);
    } catch (err) {
      const status = httpStatusOf(err);
      if (status === 422) {
        setReasonRejected(true);
      } else if (status === 409) {
        setSuspensionPending(null);
        addToast('warning', 'errors.billingSuspensionChanged');
        reload();
      } else {
        setSuspensionPending(null);
        addToast('error', 'errors.serverError');
      }
    } finally {
      setSuspensionBusy(false);
    }
  };

  /** Sortable header: `<th aria-sort>` around the `th-sort` button, whose label says what a click does. */
  function sortHeader(key: AdminInvoiceSortKey, label: string, className?: string) {
    const active = sortKey === key;
    const nextDirection = active
      ? (sortDirection === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC)
      : defaultAdminInvoiceSortDirection[key];
    const aria = nextDirection === SortDirection.ASC
      ? t('sortAscendingAria', { column: label })
      : t('sortDescendingAria', { column: label });
    return (
      <th
        scope="col"
        className={className}
        aria-sort={active ? (sortDirection === SortDirection.ASC ? 'ascending' : 'descending') : 'none'}
      >
        <button type="button" className={`th-sort${active ? ' active' : ''}`} onClick={() => toggleSort(key)} aria-label={aria}>
          {label}
          <span className={`th-sort-chev${active && sortDirection === SortDirection.DESC ? ' desc' : ''}`} aria-hidden="true">
            ▲
          </span>
        </button>
      </th>
    );
  }

  let content;
  if (invoices === null && isLoading) {
    content = <p className="form-hint">{t('loading')}</p>;
  } else if (loadFailed || invoices === null) {
    content = <p className="form-error" role="alert">{t('error')}</p>;
  } else if (invoices.length === 0) {
    content = <p className="cm-table-empty">{t('empty')}</p>;
  } else {
    content = (
      <div className="overflow-x-auto tw">
        <table className="cm-table" aria-busy={isLoading}>
          <caption className="sr-only">{t('caption')}</caption>
          <thead>
            <tr>
              {sortHeader(AdminInvoiceSortKey.PERIOD, t('month'))}
              <th scope="col">{t('number')}</th>
              {sortHeader(AdminInvoiceSortKey.AMOUNT, t('amount'), 'col-right')}
              <th scope="col">{t('statusColumn')}</th>
              <th scope="col">{t('announcedDate')}</th>
              <th scope="col">{t('contestation')}</th>
              <th scope="col"><span className="sr-only">{t('actions')}</span></th>
            </tr>
          </thead>
          <tbody>
            {sorted.map((invoice) => {
              const action = adminInvoiceActionOf(invoice);
              const reason = reasonOf(invoice);
              return (
                <tr key={invoice.id}>
                  <td>{monthOf(invoice)}</td>
                  <td>{numberOf(invoice)}</td>
                  <td className="col-right"><strong>{formatEur(invoice.totalAmount, locale)}</strong></td>
                  <td>
                    {t(`status.${invoice.status}`)}
                    {reason && <p className="form-hint">{reason}</p>}
                    {invoice.toPayByTransfer && invoice.toPayByTransferSince && (
                      <p className="form-hint">{t('toPayByTransferSince', { date: instantDay(invoice.toPayByTransferSince) })}</p>
                    )}
                  </td>
                  <td>{announcedOf(invoice)}</td>
                  <td>{invoice.contestedAt ? t('contestedOn', { date: instantDay(invoice.contestedAt) }) : '—'}</td>
                  <td>
                    {action && (
                      <button
                        type="button"
                        className="btn btn-secondary btn-sm"
                        disabled={busyInvoiceId !== null}
                        aria-label={t(`action.${action}Aria`, { month: monthOf(invoice) })}
                        onClick={() => setPending({ invoice, action })}
                      >
                        {t(`action.${action}`)}
                      </button>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    );
  }

  const dialogValues = pending
    ? { number: numberOf(pending.invoice), month: monthOf(pending.invoice), amount: formatEur(pending.invoice.totalAmount, locale) }
    : {};

  const suspensionAction = suspension ? adminSuspensionActionOf(suspension) : null;
  const suspensionBlock = (
    <>
      {suspensionLoadFailed && <p className="form-error" role="alert">{t('suspension.error')}</p>}
      {suspension?.suspended && suspension.suspendedAt && (
        <div className="alert alert-warning mb-3" role="status">
          <div>
            {t('suspension.suspendedSince', {
              date: instantDay(suspension.suspendedAt),
              curator: suspension.suspendedByEmail ?? '—',
            })}
            {suspension.reason && <p className="form-hint">{t('suspension.reasonLine', { reason: suspension.reason })}</p>}
          </div>
        </div>
      )}
      {suspensionAction && (
        <p>
          <button
            type="button"
            className="btn btn-secondary btn-sm"
            disabled={suspensionBusy}
            onClick={() => openSuspensionDialog(suspensionAction)}
          >
            {t(`suspension.${suspensionAction}`)}
          </button>
        </p>
      )}
    </>
  );

  return (
    <div className="cm-card">
      <div className="cm-card-title">{t('title')}</div>

      {suspensionBlock}

      {debitsAlreadySent.map((invoice) => (
        <div key={invoice.id} className="alert alert-warning mb-3" role="status">
          <div>{t('debitAlreadySent', { number: numberOf(invoice), month: monthOf(invoice) })}</div>
        </div>
      ))}

      {content}

      <ConfirmDialog
        isOpen={pending !== null}
        title={pending ? t(`confirm.${pending.action}Title`) : ''}
        message={pending ? t(`confirm.${pending.action}Message`, dialogValues) : ''}
        confirmLabel={pending ? t(`confirm.${pending.action}Confirm`) : undefined}
        variant="default"
        onConfirm={() => { if (pending) void run(pending.invoice, pending.action); }}
        onCancel={() => setPending(null)}
      />

      <ConfirmDialog
        isOpen={suspensionPending !== null}
        title={suspensionPending ? t(`suspension.${suspensionPending}Title`) : ''}
        message={suspensionPending ? t(`suspension.${suspensionPending}Message`) : ''}
        confirmLabel={suspensionPending ? t(`suspension.${suspensionPending}Confirm`) : undefined}
        confirmDisabled={suspensionBusy}
        variant="default"
        onConfirm={() => { void confirmSuspension(); }}
        onCancel={() => setSuspensionPending(null)}
      >
        <label className="cm-label" htmlFor="billing-suspension-reason">{t('suspension.reason')}</label>
        <textarea
          id="billing-suspension-reason"
          className="cm-fi"
          rows={3}
          value={suspensionReason}
          maxLength={BILLING_SUSPENSION_REASON_MAX_LENGTH}
          onChange={(e) => setSuspensionReason(e.target.value)}
          aria-invalid={showReasonError && reasonError !== null}
          aria-describedby="billing-suspension-reason-hint"
          disabled={suspensionBusy}
        />
        <p id="billing-suspension-reason-hint" className="form-hint">
          {t('suspension.reasonHint', { count: suspensionReason.trim().length, max: BILLING_SUSPENSION_REASON_MAX_LENGTH })}
        </p>
        {showReasonError && reasonError && (
          <p className="form-error" role="alert">{t(`suspension.${reasonError}`, { max: BILLING_SUSPENSION_REASON_MAX_LENGTH })}</p>
        )}
        {reasonRejected && !reasonError && (
          <p className="form-error" role="alert">{t('suspension.invalidReason', { max: BILLING_SUSPENSION_REASON_MAX_LENGTH })}</p>
        )}
      </ConfirmDialog>
    </div>
  );
}
