import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { AdminInvoicesCard } from '../AdminInvoicesCard';
import {
  contestAdminInvoice,
  getAdminInvoices,
  getAdminSuspension,
  liftAdminSuspension,
  resumeAdminInvoice,
  suspendAdminAssociation,
} from '@/lib/api/adminBilling';
import { useToastStore } from '@/stores/toastStore';
import {
  AdminBillingDayError,
  AdminBillingInvoiceStatus,
  AdminBillingSettlement,
  AdminBillingSettlementProblem,
  AdminBillingTransferReason,
  AdminInvoiceAction,
  AdminSuspensionAction,
  BILLING_CONTEST_ANSWER_MAX_LENGTH,
  BILLING_SUSPENSION_REASON_MAX_LENGTH,
  addDaysToDay,
  adminInvoiceActionOf,
  adminSuspensionActionOf,
  contestMessageSentOnErrorOf,
  formalNoticeErrorOf,
  type AdminBillingContestDto,
  type AdminBillingInvoiceDto,
  type AdminBillingSuspensionDto,
} from '@/types/adminBilling';
import { parisToday } from '@/lib/accountingChart';

vi.mock('next-intl', () => {
  // Keys are returned as-is; parameters are appended so the tests can read the values passed.
  const t = (key: string, values?: Record<string, string | number>) =>
    values ? `${key} ${Object.values(values).join(' | ')}` : key;
  return { useTranslations: () => t, useLocale: () => 'fr' };
});
vi.mock('@/lib/api/adminBilling', () => ({
  getAdminInvoices: vi.fn(),
  contestAdminInvoice: vi.fn(),
  resumeAdminInvoice: vi.fn(),
  getAdminSuspension: vi.fn(),
  suspendAdminAssociation: vi.fn(),
  liftAdminSuspension: vi.fn(),
}));

const mockedGet = vi.mocked(getAdminInvoices);
const mockedContest = vi.mocked(contestAdminInvoice);
const mockedResume = vi.mocked(resumeAdminInvoice);
const mockedGetSuspension = vi.mocked(getAdminSuspension);
const mockedSuspend = vi.mocked(suspendAdminAssociation);
const mockedLift = vi.mocked(liftAdminSuspension);

/** Not suspended, nothing « à régler par virement » unless overridden. */
const suspension = (overrides: Partial<AdminBillingSuspensionDto> = {}): AdminBillingSuspensionDto => ({
  suspended: false,
  suspendedAt: null,
  suspendedByEmail: null,
  reason: null,
  formalNoticeSentOn: null,
  hasInvoiceToPayByTransfer: false,
  ...overrides,
});

/** Europe/Paris day [n] days before today (the card checks the days against today in Paris). */
const daysAgo = (n: number) => addDaysToDay(parisToday(), -n);
/** dd/MM/yyyy of a `yyyy-MM-dd` day, as the card shows it in French. */
const frDay = (day: string) => day.split('-').reverse().join('/');

const invoice = (overrides: Partial<AdminBillingInvoiceDto> = {}): AdminBillingInvoiceDto => ({
  id: 'inv-1',
  number: 'F-2027-001',
  periodMonth: '2026-12',
  totalAmount: 48,
  status: AdminBillingInvoiceStatus.SENT,
  settlementProblem: null,
  transferReason: null,
  presentation: 1,
  announcedSettlement: AdminBillingSettlement.DIRECT_DEBIT,
  announcedSettlementDate: '2027-01-15',
  paidAt: null,
  contestedAt: null,
  lastDebitStatus: null,
  lastDebitCollectionDate: null,
  toPayByTransfer: false,
  toPayByTransferSince: null,
  contests: [],
  ...overrides,
});

const contest = (overrides: Partial<AdminBillingContestDto> = {}): AdminBillingContestDto => ({
  messageSentOn: '2027-01-10',
  contestedAt: '2027-01-11T09:00:00Z',
  contestedByEmail: 'curator@x.org',
  liftedAt: null,
  liftedByEmail: null,
  answer: null,
  acknowledgeBy: '2027-01-22',
  answerBy: '2027-03-10',
  ...overrides,
});

async function renderLoaded() {
  render(<AdminInvoicesCard associationId="assoc-1" />);
  await waitFor(() => expect(screen.getByRole('table')).toBeInTheDocument());
}

const rowOf = (text: string) => screen.getByText(text).closest('tr') as HTMLElement;
const messageSentOnField = () => screen.getByLabelText('contest.messageSentOn');
const answerField = () => screen.getByLabelText('contest.answer');

describe('adminInvoiceActionOf — mirror of BillingContestStore', () => {
  it.each([
    [AdminBillingInvoiceStatus.SENT, AdminInvoiceAction.CONTEST],
    [AdminBillingInvoiceStatus.DEBITING, AdminInvoiceAction.CONTEST],
    [AdminBillingInvoiceStatus.NOTICE_DUE, AdminInvoiceAction.CONTEST],
    [AdminBillingInvoiceStatus.TRANSFER_DUE, AdminInvoiceAction.CONTEST],
    [AdminBillingInvoiceStatus.SETTLEMENT_FAILED, AdminInvoiceAction.CONTEST],
    [AdminBillingInvoiceStatus.CALCULATED, null],
    [AdminBillingInvoiceStatus.ISSUING, null],
    [AdminBillingInvoiceStatus.ISSUED, null],
    [AdminBillingInvoiceStatus.PAID, null],
    [AdminBillingInvoiceStatus.BLOCKED, null],
  ])('not contested, %s → %s', (status, action) => {
    expect(adminInvoiceActionOf(invoice({ status }))).toBe(action);
  });

  it('contested → resume, whatever the status (a contested invoice paid meanwhile included)', () => {
    const contestedAt = '2026-12-16T12:00:00Z';
    expect(adminInvoiceActionOf(invoice({ contestedAt }))).toBe(AdminInvoiceAction.RESUME);
    expect(adminInvoiceActionOf(invoice({ contestedAt, status: AdminBillingInvoiceStatus.PAID }))).toBe(AdminInvoiceAction.RESUME);
  });
});

describe('AdminInvoicesCard', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    useToastStore.setState({ toasts: [] });
    mockedGetSuspension.mockResolvedValue(suspension());
  });

  it('shows one row per invoice: month, number, amount, status label, announced date, contestation', async () => {
    mockedGet.mockResolvedValue([
      invoice(),
      invoice({ id: 'inv-2', number: null, periodMonth: '2026-11', status: AdminBillingInvoiceStatus.CALCULATED, announcedSettlement: null, announcedSettlementDate: null }),
      invoice({ id: 'inv-3', number: 'F-2026-010', periodMonth: '2026-10', contestedAt: '2026-12-16T12:00:00Z' }),
    ]);
    await renderLoaded();

    const first = rowOf('F-2027-001');
    expect(within(first).getByText('Décembre 2026')).toBeInTheDocument();
    expect(within(first).getByText(/48,00/)).toBeInTheDocument();
    expect(within(first).getByText('status.SENT')).toBeInTheDocument();
    expect(within(first).getByText('announced.DIRECT_DEBIT 15/01/2027')).toBeInTheDocument();

    const notIssued = rowOf('status.CALCULATED');
    expect(within(notIssued).getAllByText('—')).toHaveLength(3); // number, announced date, contestation

    expect(within(rowOf('F-2026-010')).getByText('contestedOn 16/12/2026')).toBeInTheDocument();
  });

  it('gives the reason in plain words for « à régler par virement » and « règlement en échec »', async () => {
    mockedGet.mockResolvedValue([
      invoice({ status: AdminBillingInvoiceStatus.TRANSFER_DUE, transferReason: AdminBillingTransferReason.POSTPONEMENT_FAILED }),
      invoice({
        id: 'inv-2', number: 'F-2026-010', status: AdminBillingInvoiceStatus.SETTLEMENT_FAILED,
        settlementProblem: AdminBillingSettlementProblem.MANDATE_REPLACED,
      }),
    ]);
    await renderLoaded();

    expect(within(rowOf('F-2027-001')).getByText('transferReason.POSTPONEMENT_FAILED')).toBeInTheDocument();
    expect(within(rowOf('F-2026-010')).getByText('settlementProblem.MANDATE_REPLACED')).toBeInTheDocument();
  });

  it('offers « Contestation en cours », « Reprendre » or nothing per row', async () => {
    mockedGet.mockResolvedValue([
      invoice(),
      invoice({ id: 'inv-2', number: 'F-2026-011', status: AdminBillingInvoiceStatus.PAID, contestedAt: '2026-12-10T12:00:00Z' }),
      invoice({ id: 'inv-3', number: 'F-2026-010', status: AdminBillingInvoiceStatus.ISSUED }),
      invoice({ id: 'inv-4', number: 'F-2026-009', status: AdminBillingInvoiceStatus.PAID }),
    ]);
    await renderLoaded();

    expect(within(rowOf('F-2027-001')).getByRole('button', { name: /^action\.contestAria/ })).toHaveTextContent('action.contest');
    expect(within(rowOf('F-2026-011')).getByRole('button', { name: /^action\.resumeAria/ })).toHaveTextContent('action.resume');
    expect(within(rowOf('F-2026-010')).queryByRole('button')).not.toBeInTheDocument();
    expect(within(rowOf('F-2026-009')).queryByRole('button')).not.toBeInTheDocument();
  });

  it('cancelling the confirmation calls nothing', async () => {
    mockedGet.mockResolvedValue([invoice()]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.contestAria/ }));
    expect(screen.getByText('confirm.contestTitle')).toBeInTheDocument();
    fireEvent.click(screen.getByText('cancel')); // the dialog's « Annuler » button (its × only carries the label)

    expect(screen.queryByText('confirm.contestTitle')).not.toBeInTheDocument();
    expect(mockedContest).not.toHaveBeenCalled();
  });

  it('contests after confirmation with the day the message was sent, then reads the list again', async () => {
    mockedGet.mockResolvedValueOnce([invoice()]);
    mockedContest.mockResolvedValue({ invoice: invoice({ contestedAt: '2026-12-16T12:00:00Z' }), debitAlreadySent: false });
    mockedGet.mockResolvedValueOnce([invoice({ contestedAt: '2026-12-16T12:00:00Z' })]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.contestAria/ }));
    expect(screen.getByText(/^confirm\.contestMessage F-2027-001 \| Décembre 2026 \| 48,00/)).toBeInTheDocument();
    expect(messageSentOnField()).toHaveAttribute('max', parisToday());
    fireEvent.change(messageSentOnField(), { target: { value: daysAgo(3) } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));

    await waitFor(() => expect(screen.getByRole('button', { name: /^action\.resumeAria/ })).toBeInTheDocument());
    expect(mockedContest).toHaveBeenCalledWith('assoc-1', 'inv-1', daysAgo(3));
    expect(screen.queryByText('confirm.contestTitle')).not.toBeInTheDocument();
    expect(mockedGet).toHaveBeenCalledTimes(2);
    expect(screen.queryByText(/^debitAlreadySent/)).not.toBeInTheDocument();
    expect(useToastStore.getState().toasts).toHaveLength(0);
  });

  it('accepts a message sent today', async () => {
    mockedGet.mockResolvedValue([invoice()]);
    mockedContest.mockResolvedValue({ invoice: invoice({ contestedAt: '2026-12-16T12:00:00Z' }), debitAlreadySent: false });
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.contestAria/ }));
    fireEvent.change(messageSentOnField(), { target: { value: parisToday() } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));

    await waitFor(() => expect(mockedContest).toHaveBeenCalledWith('assoc-1', 'inv-1', parisToday()));
  });

  it('refuses a contestation without the day its message was sent, or sent after today, on the spot', async () => {
    mockedGet.mockResolvedValue([invoice()]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.contestAria/ }));
    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));
    expect(screen.getByRole('alert')).toHaveTextContent('contest.messageSentOnRequired');

    fireEvent.change(messageSentOnField(), { target: { value: daysAgo(-1) } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));
    expect(screen.getByRole('alert')).toHaveTextContent('contest.messageSentOnInFuture');
    expect(mockedContest).not.toHaveBeenCalled();
    expect(screen.getByText('confirm.contestTitle')).toBeInTheDocument();
  });

  it('a 422 BILLING_CONTEST_MESSAGE_IN_FUTURE keeps the dialog open with the same message; another 422 with a generic one', async () => {
    mockedGet.mockResolvedValue([invoice()]);
    mockedContest.mockRejectedValueOnce({ response: { status: 422, data: { code: 'BILLING_CONTEST_MESSAGE_IN_FUTURE' } } });
    mockedContest.mockRejectedValueOnce({ response: { status: 422 } });
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.contestAria/ }));
    fireEvent.change(messageSentOnField(), { target: { value: daysAgo(1) } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('contest.messageSentOnInFuture'));

    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('contest.invalidMessageSentOn'));
    expect(screen.getByText('confirm.contestTitle')).toBeInTheDocument();
    expect(mockedGet).toHaveBeenCalledTimes(1);
    expect(useToastStore.getState().toasts).toHaveLength(0);
  });

  it('lifts the contestation after confirmation with the trimmed answer, then reads the list again', async () => {
    mockedGet.mockResolvedValueOnce([invoice({ contestedAt: '2026-12-16T12:00:00Z' })]);
    mockedResume.mockResolvedValue(invoice());
    mockedGet.mockResolvedValueOnce([invoice()]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.resumeAria/ }));
    expect(screen.getByText('confirm.resumeTitle')).toBeInTheDocument();
    fireEvent.change(answerField(), { target: { value: '  Erreur reconnue, avoir émis  ' } });
    expect(screen.getByText(`contest.answerHint 27 | ${BILLING_CONTEST_ANSWER_MAX_LENGTH}`)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'confirm.resumeConfirm' }));

    await waitFor(() => expect(screen.getByRole('button', { name: /^action\.contestAria/ })).toBeInTheDocument());
    expect(mockedResume).toHaveBeenCalledWith('assoc-1', 'inv-1', 'Erreur reconnue, avoir émis');
    expect(mockedGet).toHaveBeenCalledTimes(2);
  });

  it('refuses a blank answer or one longer than 500 characters on the spot', async () => {
    mockedGet.mockResolvedValue([invoice({ contestedAt: '2026-12-16T12:00:00Z' })]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.resumeAria/ }));
    fireEvent.change(answerField(), { target: { value: '   ' } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.resumeConfirm' }));
    expect(screen.getByRole('alert')).toHaveTextContent('contest.answerRequired');

    fireEvent.change(answerField(), { target: { value: 'x'.repeat(BILLING_CONTEST_ANSWER_MAX_LENGTH + 1) } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.resumeConfirm' }));
    expect(screen.getByRole('alert')).toHaveTextContent('contest.answerTooLong');
    expect(mockedResume).not.toHaveBeenCalled();
  });

  it('a 422 on the lifting keeps the dialog open with the answer refused', async () => {
    mockedGet.mockResolvedValue([invoice({ contestedAt: '2026-12-16T12:00:00Z' })]);
    mockedResume.mockRejectedValue({ response: { status: 422 } });
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.resumeAria/ }));
    fireEvent.change(answerField(), { target: { value: 'Réponse' } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.resumeConfirm' }));

    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('contest.invalidAnswer'));
    expect(screen.getByText('confirm.resumeTitle')).toBeInTheDocument();
    expect(useToastStore.getState().toasts).toHaveLength(0);
  });

  it('shows the contestations under their invoice, oldest first, with the article 36 deadlines of the one in force', async () => {
    mockedGet.mockResolvedValue([
      invoice({
        contestedAt: '2027-02-02T09:00:00Z',
        contests: [
          contest({
            liftedAt: '2027-01-20T15:00:00Z', liftedByEmail: 'other@x.org', answer: 'Montant confirmé',
          }),
          contest({
            messageSentOn: '2027-02-01', contestedAt: '2027-02-02T09:00:00Z', contestedByEmail: null,
            acknowledgeBy: '2027-02-12', answerBy: '2027-04-01',
          }),
        ],
      }),
      invoice({ id: 'inv-2', number: 'F-2026-010', periodMonth: '2026-11' }),
    ]);
    await renderLoaded();

    const history = screen.getByRole('list', { name: 'contestHistory.label Décembre 2026' });
    const items = within(history).getAllByRole('listitem');
    expect(items).toHaveLength(2);
    expect(items[0]).toHaveTextContent('contestHistory.messageSent 10/01/2027 | 11/01/2027 | curator@x.org');
    expect(items[0]).toHaveTextContent('contestHistory.lifted 20/01/2027 | other@x.org');
    expect(items[0]).toHaveTextContent('contestHistory.answer Montant confirmé');
    expect(items[0]).not.toHaveTextContent('contestHistory.acknowledgeBy');
    expect(items[1]).toHaveTextContent('contestHistory.messageSent 01/02/2027 | 02/02/2027 | —');
    expect(within(items[1]).getByText('contestHistory.acknowledgeBy 12/02/2027')).toBeInTheDocument();
    expect(within(items[1]).getByText('contestHistory.answerBy 01/04/2027')).toBeInTheDocument();
    expect(items[1]).not.toHaveTextContent('contestHistory.lifted');
    // The history row sits right under its invoice; an invoice never contested has none.
    expect(rowOf('F-2027-001').nextElementSibling).toContainElement(history);
    expect(screen.getAllByRole('list')).toHaveLength(1);
  });

  it('says so when the debit had already left for the bank, and keeps the notice after the reload', async () => {
    const debiting = invoice({ status: AdminBillingInvoiceStatus.DEBITING });
    mockedGet.mockResolvedValueOnce([debiting]);
    mockedContest.mockResolvedValue({ invoice: { ...debiting, contestedAt: '2026-12-16T12:00:00Z' }, debitAlreadySent: true });
    mockedGet.mockResolvedValueOnce([{ ...debiting, contestedAt: '2026-12-16T12:00:00Z' }]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.contestAria/ }));
    fireEvent.change(messageSentOnField(), { target: { value: daysAgo(1) } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));

    await waitFor(() => expect(mockedGet).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.getByRole('button', { name: /^action\.resumeAria/ })).toBeInTheDocument());
    expect(screen.getByRole('status')).toHaveTextContent('debitAlreadySent F-2027-001 | Décembre 2026');
  });

  it('a 409 → toast, and the list read again', async () => {
    mockedGet.mockResolvedValueOnce([invoice()]);
    mockedContest.mockRejectedValue({ response: { status: 409, data: { code: 'BILLING_INVOICE_ALREADY_CONTESTED' } } });
    mockedGet.mockResolvedValueOnce([invoice({ contestedAt: '2026-12-16T12:00:00Z' })]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.contestAria/ }));
    fireEvent.change(messageSentOnField(), { target: { value: daysAgo(1) } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));

    await waitFor(() => expect(mockedGet).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.getByRole('button', { name: /^action\.resumeAria/ })).toBeInTheDocument());
    expect(screen.queryByText('confirm.contestTitle')).not.toBeInTheDocument();
    expect(useToastStore.getState().toasts.map((t) => [t.type, t.messageKey])).toEqual([['warning', 'errors.billingInvoiceChanged']]);
  });

  it('another failure → error toast, the dialog closed, no reload', async () => {
    mockedGet.mockResolvedValue([invoice({ contestedAt: '2026-12-16T12:00:00Z' })]);
    mockedResume.mockRejectedValue({ response: { status: 500 } });
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.resumeAria/ }));
    fireEvent.change(answerField(), { target: { value: 'Réponse' } });
    fireEvent.click(screen.getByRole('button', { name: 'confirm.resumeConfirm' }));

    await waitFor(() => expect(useToastStore.getState().toasts).toHaveLength(1));
    expect(useToastStore.getState().toasts[0]).toMatchObject({ type: 'error', messageKey: 'errors.serverError' });
    expect(screen.queryByText('confirm.resumeTitle')).not.toBeInTheDocument();
    expect(mockedGet).toHaveBeenCalledTimes(1);
  });

  it('sorts the whole list by amount on its header (largest first), month first by default', async () => {
    mockedGet.mockResolvedValue([
      invoice({ id: 'a', number: 'N-DEC', periodMonth: '2026-12', totalAmount: 10 }),
      invoice({ id: 'b', number: 'N-NOV', periodMonth: '2026-11', totalAmount: 90 }),
    ]);
    await renderLoaded();

    const numbers = () => screen.getAllByText(/^N-/).map((cell) => cell.textContent);
    expect(numbers()).toEqual(['N-DEC', 'N-NOV']);

    fireEvent.click(screen.getByRole('button', { name: /^sortDescendingAria amount/ }));
    expect(numbers()).toEqual(['N-NOV', 'N-DEC']);
    expect(screen.getByRole('button', { name: /^sortAscendingAria amount/ }).closest('th')).toHaveAttribute('aria-sort', 'descending');
  });

  it('shows a short empty state', async () => {
    mockedGet.mockResolvedValue([]);
    render(<AdminInvoicesCard associationId="assoc-1" />);

    await waitFor(() => expect(screen.getByText('empty')).toBeInTheDocument());
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
  });

  it('shows the loading state, then an error when the list cannot be read', async () => {
    mockedGet.mockRejectedValue(new Error('down'));
    render(<AdminInvoicesCard associationId="assoc-1" />);

    expect(screen.getByText('loading')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('error'));
  });
});

describe('adminSuspensionActionOf — mirror of BillingSuspensionStore', () => {
  it('suspended → lift; not suspended with an invoice « à régler par virement » → suspend; otherwise none', () => {
    expect(adminSuspensionActionOf(suspension({ suspended: true, hasInvoiceToPayByTransfer: false }))).toBe(AdminSuspensionAction.LIFT);
    expect(adminSuspensionActionOf(suspension({ hasInvoiceToPayByTransfer: true }))).toBe(AdminSuspensionAction.SUSPEND);
    expect(adminSuspensionActionOf(suspension())).toBeNull();
  });
});

describe('formalNoticeErrorOf — mirror of BillingSuspensionService (notice + 15 days <= today, Paris)', () => {
  it('a notice of 01/03 allows a suspension from 16/03, not on 15/03', () => {
    expect(formalNoticeErrorOf('2027-03-01', '2027-03-15')).toBe(AdminBillingDayError.TOO_RECENT);
    expect(formalNoticeErrorOf('2027-03-01', '2027-03-16')).toBeNull();
  });

  it('required, never after today', () => {
    expect(formalNoticeErrorOf('', '2027-03-16')).toBe(AdminBillingDayError.REQUIRED);
    expect(formalNoticeErrorOf('2027-03-17', '2027-03-16')).toBe(AdminBillingDayError.IN_FUTURE);
  });

  it('counts calendar days across a month end and the daylight-saving change', () => {
    expect(addDaysToDay('2027-03-20', 15)).toBe('2027-04-04');
    expect(addDaysToDay('2027-10-25', 15)).toBe('2027-11-09');
    expect(addDaysToDay('2027-01-01', -1)).toBe('2026-12-31');
  });
});

describe('contestMessageSentOnErrorOf — mirror of BillingContestService', () => {
  it('required, today allowed, never after today', () => {
    expect(contestMessageSentOnErrorOf('', '2027-03-16')).toBe(AdminBillingDayError.REQUIRED);
    expect(contestMessageSentOnErrorOf('2027-03-16', '2027-03-16')).toBeNull();
    expect(contestMessageSentOnErrorOf('2027-03-17', '2027-03-16')).toBe(AdminBillingDayError.IN_FUTURE);
  });
});

describe('AdminInvoicesCard — suspension for non-payment', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    useToastStore.setState({ toasts: [] });
  });

  const toPay = invoice({
    status: AdminBillingInvoiceStatus.TRANSFER_DUE,
    transferReason: AdminBillingTransferReason.POSTPONEMENT_FAILED,
    toPayByTransfer: true,
    toPayByTransferSince: '2027-01-20T09:00:00Z',
  });

  const reasonField = () => screen.getByLabelText('suspension.reason');
  const noticeField = () => screen.getByLabelText('suspension.formalNotice');
  const suspended = (overrides: Partial<AdminBillingSuspensionDto> = {}) => suspension({
    suspended: true, suspendedAt: '2027-02-05T10:00:00Z', suspendedByEmail: 'curator@x.org', reason: 'Relance sans réponse',
    formalNoticeSentOn: '2027-01-20', hasInvoiceToPayByTransfer: true, ...overrides,
  });

  /** Opens the suspension dialog of a card whose invoice is « à régler par virement ». */
  async function openSuspend() {
    mockedGet.mockResolvedValue([toPay]);
    mockedGetSuspension.mockResolvedValue(suspension({ hasInvoiceToPayByTransfer: true }));
    await renderLoaded();
    fireEvent.click(await screen.findByRole('button', { name: 'suspension.suspend' }));
  }

  it('reads the suspension only once the list is received, never in parallel', async () => {
    let releaseList: (value: AdminBillingInvoiceDto[]) => void = () => undefined;
    mockedGet.mockReturnValue(new Promise((resolve) => { releaseList = resolve; }));
    mockedGetSuspension.mockResolvedValue(suspension());
    render(<AdminInvoicesCard associationId="assoc-1" />);

    expect(mockedGetSuspension).not.toHaveBeenCalled();
    releaseList([invoice()]);
    await waitFor(() => expect(mockedGetSuspension).toHaveBeenCalledWith('assoc-1'));
  });

  it('says since when an invoice is « à régler par virement »', async () => {
    mockedGet.mockResolvedValue([toPay, invoice({ id: 'inv-2', number: 'F-2026-010' })]);
    await renderLoaded();

    expect(within(rowOf('F-2027-001')).getByText('toPayByTransferSince 20/01/2027')).toBeInTheDocument();
    expect(within(rowOf('F-2026-010')).queryByText(/^toPayByTransferSince/)).not.toBeInTheDocument();
  });

  it('offers no suspension while nothing is « à régler par virement »', async () => {
    mockedGet.mockResolvedValue([invoice()]);
    await renderLoaded();

    await waitFor(() => expect(mockedGetSuspension).toHaveBeenCalled());
    expect(screen.queryByRole('button', { name: 'suspension.suspend' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'suspension.lift' })).not.toBeInTheDocument();
  });

  it('refuses a blank reason on the spot, then suspends with the trimmed reason and the formal notice day', async () => {
    mockedSuspend.mockResolvedValue(suspended());
    await openSuspend();

    expect(screen.getByText('suspension.suspendTitle')).toBeInTheDocument();
    expect(noticeField()).toHaveAttribute('max', parisToday());
    fireEvent.change(noticeField(), { target: { value: daysAgo(20) } });
    fireEvent.change(reasonField(), { target: { value: '   ' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));
    expect(screen.getByRole('alert')).toHaveTextContent('suspension.reasonRequired');
    expect(mockedSuspend).not.toHaveBeenCalled();

    fireEvent.change(reasonField(), { target: { value: '  Relance sans réponse  ' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));

    await waitFor(() => expect(screen.queryByText('suspension.suspendTitle')).not.toBeInTheDocument());
    expect(mockedSuspend).toHaveBeenCalledWith('assoc-1', 'Relance sans réponse', daysAgo(20));
    expect(screen.getByText('suspension.suspendedSince 05/02/2027 | curator@x.org')).toBeInTheDocument();
    expect(screen.getByText('suspension.formalNoticeLine 20/01/2027')).toBeInTheDocument();
    expect(screen.getByText('suspension.reasonLine Relance sans réponse')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'suspension.lift' })).toBeInTheDocument();
  });

  it('refuses a reason longer than 500 characters on the spot', async () => {
    await openSuspend();

    fireEvent.change(noticeField(), { target: { value: daysAgo(20) } });
    fireEvent.change(reasonField(), { target: { value: 'x'.repeat(BILLING_SUSPENSION_REASON_MAX_LENGTH + 1) } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));

    expect(screen.getByRole('alert')).toHaveTextContent('suspension.reasonTooLong');
    expect(mockedSuspend).not.toHaveBeenCalled();
  });

  it('refuses a suspension without its formal notice day, or with one after today, on the spot', async () => {
    await openSuspend();

    fireEvent.change(reasonField(), { target: { value: 'Relance' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));
    expect(screen.getByRole('alert')).toHaveTextContent('suspension.formalNoticeRequired');

    fireEvent.change(noticeField(), { target: { value: daysAgo(-1) } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));
    expect(screen.getByRole('alert')).toHaveTextContent('suspension.formalNoticeInFuture');
    expect(mockedSuspend).not.toHaveBeenCalled();
  });

  it('refuses a formal notice sent 14 days ago, giving the first day allowed; accepts one sent 15 days ago', async () => {
    mockedSuspend.mockResolvedValue(suspended());
    await openSuspend();

    fireEvent.change(reasonField(), { target: { value: 'Relance' } });
    fireEvent.change(noticeField(), { target: { value: daysAgo(14) } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));
    expect(screen.getByRole('alert')).toHaveTextContent(
      `suspension.formalNoticeTooRecent ${frDay(addDaysToDay(daysAgo(14), 15))} | 15`,
    );
    expect(frDay(addDaysToDay(daysAgo(14), 15))).toBe(frDay(addDaysToDay(parisToday(), 1)));
    expect(mockedSuspend).not.toHaveBeenCalled();

    fireEvent.change(noticeField(), { target: { value: daysAgo(15) } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));
    await waitFor(() => expect(mockedSuspend).toHaveBeenCalledWith('assoc-1', 'Relance', daysAgo(15)));
  });

  it.each([
    ['BILLING_FORMAL_NOTICE_TOO_RECENT', 'suspension.formalNoticeTooRecent'],
    ['BILLING_FORMAL_NOTICE_IN_FUTURE', 'suspension.formalNoticeInFuture'],
  ])('a 422 %s keeps the dialog open with the same message as the check here', async (code, message) => {
    mockedSuspend.mockRejectedValue({ response: { status: 422, data: { code } } });
    await openSuspend();

    fireEvent.change(noticeField(), { target: { value: daysAgo(30) } });
    fireEvent.change(reasonField(), { target: { value: 'Relance' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));

    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent(message));
    expect(screen.getByRole('alert')).not.toHaveTextContent('invalidReason');
    expect(screen.getByText('suspension.suspendTitle')).toBeInTheDocument();
    expect(useToastStore.getState().toasts).toHaveLength(0);
  });

  it('lifts the suspension with its reason, and shows nothing more once lifted', async () => {
    mockedGet.mockResolvedValue([toPay]);
    mockedGetSuspension.mockResolvedValue(suspended({ reason: 'Relance' }));
    mockedLift.mockResolvedValue(suspension({ hasInvoiceToPayByTransfer: true }));
    await renderLoaded();

    fireEvent.click(await screen.findByRole('button', { name: 'suspension.lift' }));
    expect(screen.getByText('suspension.liftTitle')).toBeInTheDocument();
    expect(screen.queryByLabelText('suspension.formalNotice')).not.toBeInTheDocument();
    fireEvent.change(reasonField(), { target: { value: 'Échéancier accordé' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.liftConfirm' }));

    await waitFor(() => expect(mockedLift).toHaveBeenCalledWith('assoc-1', 'Échéancier accordé'));
    await waitFor(() => expect(screen.queryByText(/^suspension\.suspendedSince/)).not.toBeInTheDocument());
    expect(screen.getByRole('button', { name: 'suspension.suspend' })).toBeInTheDocument();
  });

  it('a 409 → toast, the dialog closed, and the list then the suspension read again', async () => {
    mockedGet.mockResolvedValue([toPay]);
    mockedGetSuspension.mockResolvedValueOnce(suspension({ hasInvoiceToPayByTransfer: true }));
    mockedSuspend.mockRejectedValue({ response: { status: 409, data: { code: 'BILLING_ALREADY_SUSPENDED' } } });
    mockedGetSuspension.mockResolvedValueOnce(suspension({
      suspended: true, suspendedAt: '2027-02-05T10:00:00Z', suspendedByEmail: 'other@x.org', reason: 'Déjà', hasInvoiceToPayByTransfer: true,
    }));
    await renderLoaded();

    fireEvent.click(await screen.findByRole('button', { name: 'suspension.suspend' }));
    fireEvent.change(noticeField(), { target: { value: daysAgo(20) } });
    fireEvent.change(reasonField(), { target: { value: 'Relance' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));

    await waitFor(() => expect(screen.getByRole('button', { name: 'suspension.lift' })).toBeInTheDocument());
    expect(screen.queryByText('suspension.suspendTitle')).not.toBeInTheDocument();
    expect(mockedGet).toHaveBeenCalledTimes(2);
    expect(mockedGetSuspension).toHaveBeenCalledTimes(2);
    expect(useToastStore.getState().toasts.map((t) => [t.type, t.messageKey])).toEqual([['warning', 'errors.billingSuspensionChanged']]);
  });

  it('a 422 without a known code keeps the dialog open with the reason refused', async () => {
    mockedSuspend.mockRejectedValue({ response: { status: 422 } });
    await openSuspend();

    fireEvent.change(noticeField(), { target: { value: daysAgo(20) } });
    fireEvent.change(reasonField(), { target: { value: 'Relance' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));

    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('suspension.invalidReason'));
    expect(screen.getByText('suspension.suspendTitle')).toBeInTheDocument();
    expect(useToastStore.getState().toasts).toHaveLength(0);
  });

  it('says so when the suspension cannot be read', async () => {
    mockedGet.mockResolvedValue([invoice()]);
    mockedGetSuspension.mockRejectedValue(new Error('down'));
    await renderLoaded();

    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('suspension.error'));
  });
});
