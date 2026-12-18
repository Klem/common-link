'use client';

import { Fragment, useMemo, useState } from 'react';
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
import { parisToday } from '@/lib/accountingChart';
import {
  AdminBillingDayError,
  AdminBillingErrorCode,
  AdminBillingInvoiceStatus,
  AdminInvoiceAction,
  AdminInvoiceSortKey,
  AdminSuspensionAction,
  BILLING_CONTEST_ANSWER_MAX_LENGTH,
  BILLING_FORMAL_NOTICE_MIN_DAYS,
  BILLING_SUSPENSION_REASON_MAX_LENGTH,
  adminInvoiceActionOf,
  adminSuspensionActionOf,
  contestMessageSentOnErrorOf,
  defaultAdminInvoiceSortDirection,
  firstSuspensionDay,
  formalNoticeErrorOf,
  type AdminBillingContestDto,
  type AdminBillingInvoiceDto,
} from '@/types/adminBilling';
import { SortDirection } from '@/types/donor-campaign';

interface Props {
  associationId: string;
}

/** Number of columns of the invoice table (the contest history row spans them all). */
const COLUMN_COUNT = 7;

/** HTTP status of a rejected call, if any. */
const httpStatusOf = (err: unknown): number | undefined =>
  (err as { response?: { status?: number } } | null)?.response?.status;

/** `code` of a rejected call's Problem Detail, if any (a 422 of bean validation carries none). */
const errorCodeOf = (err: unknown): string | undefined => {
  const code = (err as { response?: { data?: { code?: unknown } } } | null)?.response?.data?.code;
  return typeof code === 'string' ? code : undefined;
};

/**
 * Error of a required free-text field: the suspension reason, the answer given at the lifting of a contestation (value
 * = i18n key suffix: `suspension.reason…`, `contest.answer…`).
 */
const TextFieldError = {
  REQUIRED: 'Required',
  TOO_LONG: 'TooLong',
} as const;
type TextFieldError = typeof TextFieldError[keyof typeof TextFieldError];

/**
 * Validation mirrored from the API (rule 8): required after trim, at most [max] characters (the suspension reason of
 * `BillingSuspensionService`, the answer of `BillingContestService`; 422 otherwise).
 */
const textFieldError = (value: string, max: number): TextFieldError | null => {
  const trimmed = value.trim();
  if (trimmed.length === 0) return TextFieldError.REQUIRED;
  if (trimmed.length > max) return TextFieldError.TOO_LONG;
  return null;
};

/** Why the API refused the field of the contestation / « Reprendre » dialog (422). */
const InvoiceFieldRejection = {
  /** `BILLING_CONTEST_MESSAGE_IN_FUTURE`: the day the message was sent is after today in Paris. */
  MESSAGE_IN_FUTURE: 'MESSAGE_IN_FUTURE',
  /** Any other 422 (bean validation, carries no code). */
  INVALID: 'INVALID',
} as const;
type InvoiceFieldRejection = typeof InvoiceFieldRejection[keyof typeof InvoiceFieldRejection];

/**
 * Curator card « Factures CommonLink » of an association (billing sprint part 2, point 3): its invoices on the table
 * standard (`cm-table`; Mois and Montant TTC sorted client-side over the whole list the API returns), the internal status
 * with its reason in plain words, the date announced, the contestation, and per row « Contestation en cours » or
 * « Reprendre » behind a dialog. After a contestation whose debit already left for the bank, a notice says so. A 409
 * (the invoice changed meanwhile) → toast and the list read again.
 *
 * Contestations (article 36 of the terms, Julian 17/12): « Contestation en cours » asks the day the association's
 * message was sent (required, not after today in Paris), « Reprendre » the answer given to it (required, at most
 * 500 characters); a 422 keeps the dialog open with the error. Under each invoice that has some, its contestations,
 * oldest first: message sent on, recorded on / by, lifted on / by and the answer; for the one in force, the article 36
 * deadlines computed by the server (acknowledgement, answer), shown only, never enforced.
 *
 * Point 4 (suspension for non-payment, F9): per invoice « à régler par virement », since when; the suspension in force
 * (since when, by whom, why, formal notice sent on); « Suspendre pour impayé » while an invoice is « à régler par
 * virement » and nothing is suspended, « Lever la suspension » while suspended, each behind a dialog with a required
 * reason (same limits as the API: 422 otherwise). The suspension also needs the day the formal notice was sent: not
 * after today, at least {@link BILLING_FORMAL_NOTICE_MIN_DAYS} days before (Paris), the API's 422 codes shown in the same
 * words. A 409 (the situation changed meanwhile) → toast and both reads again. Loads independently by `associationId`.
 */
export function AdminInvoicesCard({ associationId }: Props) {
  const t = useTranslations('curator.dossier.billing');
  const locale = useLocale();
  // The suspension is read after each load of the list (never in parallel): `reload` reads both again.
  const { invoices, isLoading, loadFailed, loadsFinished, reload } = useAdminInvoices(associationId);
  const { suspension, loadFailed: suspensionLoadFailed, setSuspension } = useAdminBillingSuspension(associationId, loadsFinished);
  const [suspensionPending, setSuspensionPending] = useState<AdminSuspensionAction | null>(null);
  const [suspensionReason, setSuspensionReason] = useState('');
  const [formalNoticeSentOn, setFormalNoticeSentOn] = useState('');
  const [showSuspensionErrors, setShowSuspensionErrors] = useState(false);
  /** The API refused the reason (422 without a known code) although it passed the checks here. */
  const [reasonRejected, setReasonRejected] = useState(false);
  /** The API refused the formal notice day (422 with its code). */
  const [formalNoticeRejected, setFormalNoticeRejected] = useState<AdminBillingDayError | null>(null);
  const [suspensionBusy, setSuspensionBusy] = useState(false);
  const [sortKey, setSortKey] = useState<AdminInvoiceSortKey>(AdminInvoiceSortKey.PERIOD);
  const [sortDirection, setSortDirection] = useState<SortDirection>(
    defaultAdminInvoiceSortDirection[AdminInvoiceSortKey.PERIOD],
  );
  const [pending, setPending] = useState<{ invoice: AdminBillingInvoiceDto; action: AdminInvoiceAction } | null>(null);
  /** « Message de l'association envoyé le » of the contestation dialog, `yyyy-MM-dd` or empty. */
  const [messageSentOn, setMessageSentOn] = useState('');
  /** « Réponse donnée à l'association » of the « Reprendre » dialog. */
  const [answer, setAnswer] = useState('');
  const [showInvoiceFieldError, setShowInvoiceFieldError] = useState(false);
  /** The API refused the dialog's field (422): its day in the future (known code), or anything else. */
  const [invoiceFieldRejected, setInvoiceFieldRejected] = useState<InvoiceFieldRejection | null>(null);
  const [busyInvoiceId, setBusyInvoiceId] = useState<string | null>(null);
  /** Invoices contested while their debit had already left for the bank: kept across the reloads of the list. */
  const [debitsAlreadySent, setDebitsAlreadySent] = useState<AdminBillingInvoiceDto[]>([]);

  const today = parisToday();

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

  /** Opens the contestation or « Reprendre » dialog of [invoice] with an empty field and no error. */
  const openInvoiceDialog = (invoice: AdminBillingInvoiceDto, action: AdminInvoiceAction) => {
    setMessageSentOn('');
    setAnswer('');
    setShowInvoiceFieldError(false);
    setInvoiceFieldRejected(null);
    setPending({ invoice, action });
  };

  const messageSentOnError = contestMessageSentOnErrorOf(messageSentOn, today);
  const answerError = textFieldError(answer, BILLING_CONTEST_ANSWER_MAX_LENGTH);

  /**
   * Contests the invoice with the day the message was sent, or lifts its contestation with the answer given, once the field passes
   * the same checks as the API. The dialog stays open on a 422 (the field refused); it closes on success, on a 409
   * (toast, list read again) and on any other failure (toast).
   */
  const confirmInvoiceAction = async () => {
    if (!pending) return;
    const { invoice, action } = pending;
    if (action === AdminInvoiceAction.CONTEST ? messageSentOnError : answerError) {
      setShowInvoiceFieldError(true);
      return;
    }
    setInvoiceFieldRejected(null);
    setBusyInvoiceId(invoice.id);
    const { addToast } = useToastStore.getState();
    try {
      if (action === AdminInvoiceAction.CONTEST) {
        const result = await contestAdminInvoice(associationId, invoice.id, messageSentOn);
        if (result.debitAlreadySent) {
          setDebitsAlreadySent((all) => [...all.filter((i) => i.id !== invoice.id), result.invoice]);
        }
      } else {
        await resumeAdminInvoice(associationId, invoice.id, answer.trim());
        setDebitsAlreadySent((all) => all.filter((i) => i.id !== invoice.id));
      }
      setPending(null);
      reload();
    } catch (err) {
      const status = httpStatusOf(err);
      if (status === 422) {
        setInvoiceFieldRejected(
          errorCodeOf(err) === AdminBillingErrorCode.CONTEST_MESSAGE_IN_FUTURE
            ? InvoiceFieldRejection.MESSAGE_IN_FUTURE
            : InvoiceFieldRejection.INVALID,
        );
      } else if (status === 409) {
        setPending(null);
        addToast('warning', 'errors.billingInvoiceChanged');
        reload();
      } else {
        setPending(null);
        addToast('error', 'errors.serverError');
      }
    } finally {
      setBusyInvoiceId(null);
    }
  };

  /** Opens the suspension or lifting dialog with empty fields and no error. */
  const openSuspensionDialog = (action: AdminSuspensionAction) => {
    setSuspensionReason('');
    setFormalNoticeSentOn('');
    setShowSuspensionErrors(false);
    setReasonRejected(false);
    setFormalNoticeRejected(null);
    setSuspensionPending(action);
  };

  const reasonError = textFieldError(suspensionReason, BILLING_SUSPENSION_REASON_MAX_LENGTH);
  const formalNoticeError = formalNoticeErrorOf(formalNoticeSentOn, today);
  /** The suspension (not its lifting) also needs the formal notice day. */
  const needsFormalNotice = suspensionPending === AdminSuspensionAction.SUSPEND;

  /** Suspends (with the formal notice day) or lifts with the reason given, once they pass the same checks as the API. */
  const confirmSuspension = async () => {
    if (!suspensionPending) return;
    if (reasonError || (needsFormalNotice && formalNoticeError)) {
      setShowSuspensionErrors(true);
      return;
    }
    const action = suspensionPending;
    setReasonRejected(false);
    setFormalNoticeRejected(null);
    setSuspensionBusy(true);
    const { addToast } = useToastStore.getState();
    try {
      const reason = suspensionReason.trim();
      const state = action === AdminSuspensionAction.SUSPEND
        ? await suspendAdminAssociation(associationId, reason, formalNoticeSentOn)
        : await liftAdminSuspension(associationId, reason);
      setSuspension(state);
      setSuspensionPending(null);
    } catch (err) {
      const status = httpStatusOf(err);
      const code = errorCodeOf(err);
      if (status === 422 && code === AdminBillingErrorCode.FORMAL_NOTICE_IN_FUTURE) {
        setFormalNoticeRejected(AdminBillingDayError.IN_FUTURE);
      } else if (status === 422 && code === AdminBillingErrorCode.FORMAL_NOTICE_TOO_RECENT) {
        setFormalNoticeRejected(AdminBillingDayError.TOO_RECENT);
      } else if (status === 422) {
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

  /** Message of an error of the formal notice day (the first day a suspension is allowed when too recent). */
  const formalNoticeMessage = (error: AdminBillingDayError) =>
    t(`suspension.formalNotice${error}`, {
      date: formalNoticeSentOn ? formatDay(firstSuspensionDay(formalNoticeSentOn), locale) : '—',
      days: BILLING_FORMAL_NOTICE_MIN_DAYS,
    });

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

  /** One contestation of the history: message sent / recorded, then the deadlines while in force, or its lifting and answer. */
  function contestItem(contest: AdminBillingContestDto, index: number) {
    return (
      <li key={`${contest.contestedAt}-${index}`}>
        <p>
          {t('contestHistory.messageSent', {
            date: formatDay(contest.messageSentOn, locale),
            recordedOn: instantDay(contest.contestedAt),
            curator: contest.contestedByEmail ?? '—',
          })}
        </p>
        {contest.liftedAt === null ? (
          <>
            <p className="form-hint">{t('contestHistory.acknowledgeBy', { date: formatDay(contest.acknowledgeBy, locale) })}</p>
            <p className="form-hint">{t('contestHistory.answerBy', { date: formatDay(contest.answerBy, locale) })}</p>
          </>
        ) : (
          <>
            <p className="form-hint">
              {t('contestHistory.lifted', { date: instantDay(contest.liftedAt), curator: contest.liftedByEmail ?? '—' })}
            </p>
            {contest.answer && <p className="form-hint">{t('contestHistory.answer', { answer: contest.answer })}</p>}
          </>
        )}
      </li>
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
              const { contests } = invoice;
              return (
                <Fragment key={invoice.id}>
                  <tr>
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
                          onClick={() => openInvoiceDialog(invoice, action)}
                        >
                          {t(`action.${action}`)}
                        </button>
                      )}
                    </td>
                  </tr>
                  {contests.length > 0 && (
                    <tr>
                      <td colSpan={COLUMN_COUNT}>
                        <ul aria-label={t('contestHistory.label', { month: monthOf(invoice) })}>
                          {contests.map(contestItem)}
                        </ul>
                      </td>
                    </tr>
                  )}
                </Fragment>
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

  /** Error shown under the dialog's field: the local check once confirmed, else the API's refusal. */
  let invoiceFieldMessage: string | null = null;
  if (pending?.action === AdminInvoiceAction.CONTEST) {
    if (showInvoiceFieldError && messageSentOnError) invoiceFieldMessage = t(`contest.messageSentOn${messageSentOnError}`);
    else if (invoiceFieldRejected === InvoiceFieldRejection.MESSAGE_IN_FUTURE) invoiceFieldMessage = t('contest.messageSentOnInFuture');
    else if (invoiceFieldRejected) invoiceFieldMessage = t('contest.invalidMessageSentOn');
  } else if (pending?.action === AdminInvoiceAction.RESUME) {
    if (showInvoiceFieldError && answerError) {
      invoiceFieldMessage = t(`contest.answer${answerError}`, { max: BILLING_CONTEST_ANSWER_MAX_LENGTH });
    } else if (invoiceFieldRejected) {
      invoiceFieldMessage = t('contest.invalidAnswer', { max: BILLING_CONTEST_ANSWER_MAX_LENGTH });
    }
  }

  const shownFormalNoticeError = showSuspensionErrors && formalNoticeError ? formalNoticeError : formalNoticeRejected;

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
            {suspension.formalNoticeSentOn && (
              <p className="form-hint">{t('suspension.formalNoticeLine', { date: formatDay(suspension.formalNoticeSentOn, locale) })}</p>
            )}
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
        confirmDisabled={busyInvoiceId !== null}
        variant="default"
        onConfirm={() => { void confirmInvoiceAction(); }}
        onCancel={() => setPending(null)}
      >
        {pending?.action === AdminInvoiceAction.CONTEST && (
          <>
            <label className="cm-label" htmlFor="billing-contest-message-sent-on">{t('contest.messageSentOn')}</label>
            <input
              id="billing-contest-message-sent-on"
              type="date"
              className="cm-fi"
              value={messageSentOn}
              max={today}
              onChange={(e) => { setMessageSentOn(e.target.value); setInvoiceFieldRejected(null); }}
              aria-invalid={invoiceFieldMessage !== null}
              aria-describedby="billing-contest-message-sent-on-hint"
              disabled={busyInvoiceId !== null}
            />
            <p id="billing-contest-message-sent-on-hint" className="form-hint">{t('contest.messageSentOnHint')}</p>
          </>
        )}
        {pending?.action === AdminInvoiceAction.RESUME && (
          <>
            <label className="cm-label" htmlFor="billing-contest-answer">{t('contest.answer')}</label>
            <textarea
              id="billing-contest-answer"
              className="cm-fi"
              rows={3}
              value={answer}
              maxLength={BILLING_CONTEST_ANSWER_MAX_LENGTH}
              onChange={(e) => { setAnswer(e.target.value); setInvoiceFieldRejected(null); }}
              aria-invalid={invoiceFieldMessage !== null}
              aria-describedby="billing-contest-answer-hint"
              disabled={busyInvoiceId !== null}
            />
            <p id="billing-contest-answer-hint" className="form-hint">
              {t('contest.answerHint', { count: answer.trim().length, max: BILLING_CONTEST_ANSWER_MAX_LENGTH })}
            </p>
          </>
        )}
        {invoiceFieldMessage && <p className="form-error" role="alert">{invoiceFieldMessage}</p>}
      </ConfirmDialog>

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
        {needsFormalNotice && (
          <>
            <label className="cm-label" htmlFor="billing-suspension-formal-notice">{t('suspension.formalNotice')}</label>
            <input
              id="billing-suspension-formal-notice"
              type="date"
              className="cm-fi"
              value={formalNoticeSentOn}
              max={today}
              onChange={(e) => { setFormalNoticeSentOn(e.target.value); setFormalNoticeRejected(null); }}
              aria-invalid={shownFormalNoticeError !== null}
              aria-describedby="billing-suspension-formal-notice-hint"
              disabled={suspensionBusy}
            />
            <p id="billing-suspension-formal-notice-hint" className="form-hint">
              {t('suspension.formalNoticeHint', { days: BILLING_FORMAL_NOTICE_MIN_DAYS })}
            </p>
            {shownFormalNoticeError && (
              <p className="form-error" role="alert">{formalNoticeMessage(shownFormalNoticeError)}</p>
            )}
          </>
        )}
        <label className="cm-label" htmlFor="billing-suspension-reason">{t('suspension.reason')}</label>
        <textarea
          id="billing-suspension-reason"
          className="cm-fi"
          rows={3}
          value={suspensionReason}
          maxLength={BILLING_SUSPENSION_REASON_MAX_LENGTH}
          onChange={(e) => setSuspensionReason(e.target.value)}
          aria-invalid={showSuspensionErrors && reasonError !== null}
          aria-describedby="billing-suspension-reason-hint"
          disabled={suspensionBusy}
        />
        <p id="billing-suspension-reason-hint" className="form-hint">
          {t('suspension.reasonHint', { count: suspensionReason.trim().length, max: BILLING_SUSPENSION_REASON_MAX_LENGTH })}
        </p>
        {showSuspensionErrors && reasonError && (
          <p className="form-error" role="alert">{t(`suspension.reason${reasonError}`, { max: BILLING_SUSPENSION_REASON_MAX_LENGTH })}</p>
        )}
        {reasonRejected && !reasonError && (
          <p className="form-error" role="alert">{t('suspension.invalidReason', { max: BILLING_SUSPENSION_REASON_MAX_LENGTH })}</p>
        )}
      </ConfirmDialog>
    </div>
  );
}
