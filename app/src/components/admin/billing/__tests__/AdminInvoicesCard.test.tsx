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
  AdminBillingInvoiceStatus,
  AdminBillingSettlement,
  AdminBillingSettlementProblem,
  AdminBillingTransferReason,
  AdminInvoiceAction,
  AdminSuspensionAction,
  BILLING_SUSPENSION_REASON_MAX_LENGTH,
  adminInvoiceActionOf,
  adminSuspensionActionOf,
  type AdminBillingInvoiceDto,
  type AdminBillingSuspensionDto,
} from '@/types/adminBilling';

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
  hasInvoiceToPayByTransfer: false,
  ...overrides,
});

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
  ...overrides,
});

async function renderLoaded() {
  render(<AdminInvoicesCard associationId="assoc-1" />);
  await waitFor(() => expect(screen.getByRole('table')).toBeInTheDocument());
}

const rowOf = (text: string) => screen.getByText(text).closest('tr') as HTMLElement;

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

  it('contests after confirmation, then reads the list again', async () => {
    mockedGet.mockResolvedValueOnce([invoice()]);
    mockedContest.mockResolvedValue({ invoice: invoice({ contestedAt: '2026-12-16T12:00:00Z' }), debitAlreadySent: false });
    mockedGet.mockResolvedValueOnce([invoice({ contestedAt: '2026-12-16T12:00:00Z' })]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.contestAria/ }));
    expect(screen.getByText(/^confirm\.contestMessage F-2027-001 \| Décembre 2026 \| 48,00/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));

    await waitFor(() => expect(screen.getByRole('button', { name: /^action\.resumeAria/ })).toBeInTheDocument());
    expect(mockedContest).toHaveBeenCalledWith('assoc-1', 'inv-1');
    expect(mockedGet).toHaveBeenCalledTimes(2);
    expect(screen.queryByText(/^debitAlreadySent/)).not.toBeInTheDocument();
    expect(useToastStore.getState().toasts).toHaveLength(0);
  });

  it('lifts the contestation after confirmation, then reads the list again', async () => {
    mockedGet.mockResolvedValueOnce([invoice({ contestedAt: '2026-12-16T12:00:00Z' })]);
    mockedResume.mockResolvedValue(invoice());
    mockedGet.mockResolvedValueOnce([invoice()]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.resumeAria/ }));
    expect(screen.getByText('confirm.resumeTitle')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'confirm.resumeConfirm' }));

    await waitFor(() => expect(screen.getByRole('button', { name: /^action\.contestAria/ })).toBeInTheDocument());
    expect(mockedResume).toHaveBeenCalledWith('assoc-1', 'inv-1');
    expect(mockedGet).toHaveBeenCalledTimes(2);
  });

  it('says so when the debit had already left for the bank, and keeps the notice after the reload', async () => {
    const debiting = invoice({ status: AdminBillingInvoiceStatus.DEBITING });
    mockedGet.mockResolvedValueOnce([debiting]);
    mockedContest.mockResolvedValue({ invoice: { ...debiting, contestedAt: '2026-12-16T12:00:00Z' }, debitAlreadySent: true });
    mockedGet.mockResolvedValueOnce([{ ...debiting, contestedAt: '2026-12-16T12:00:00Z' }]);
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.contestAria/ }));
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
    fireEvent.click(screen.getByRole('button', { name: 'confirm.contestConfirm' }));

    await waitFor(() => expect(mockedGet).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.getByRole('button', { name: /^action\.resumeAria/ })).toBeInTheDocument());
    expect(useToastStore.getState().toasts.map((t) => [t.type, t.messageKey])).toEqual([['warning', 'errors.billingInvoiceChanged']]);
  });

  it('another failure → error toast, no reload', async () => {
    mockedGet.mockResolvedValue([invoice({ contestedAt: '2026-12-16T12:00:00Z' })]);
    mockedResume.mockRejectedValue({ response: { status: 500 } });
    await renderLoaded();

    fireEvent.click(screen.getByRole('button', { name: /^action\.resumeAria/ }));
    fireEvent.click(screen.getByRole('button', { name: 'confirm.resumeConfirm' }));

    await waitFor(() => expect(useToastStore.getState().toasts).toHaveLength(1));
    expect(useToastStore.getState().toasts[0]).toMatchObject({ type: 'error', messageKey: 'errors.serverError' });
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

  it('refuses a blank reason on the spot, then suspends with the trimmed reason', async () => {
    mockedGet.mockResolvedValue([toPay]);
    mockedGetSuspension.mockResolvedValue(suspension({ hasInvoiceToPayByTransfer: true }));
    mockedSuspend.mockResolvedValue(suspension({
      suspended: true, suspendedAt: '2027-02-05T10:00:00Z', suspendedByEmail: 'curator@x.org', reason: 'Relance sans réponse',
      hasInvoiceToPayByTransfer: true,
    }));
    await renderLoaded();

    fireEvent.click(await screen.findByRole('button', { name: 'suspension.suspend' }));
    expect(screen.getByText('suspension.suspendTitle')).toBeInTheDocument();
    fireEvent.change(reasonField(), { target: { value: '   ' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));
    expect(screen.getByRole('alert')).toHaveTextContent('suspension.reasonRequired');
    expect(mockedSuspend).not.toHaveBeenCalled();

    fireEvent.change(reasonField(), { target: { value: '  Relance sans réponse  ' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));

    await waitFor(() => expect(screen.queryByText('suspension.suspendTitle')).not.toBeInTheDocument());
    expect(mockedSuspend).toHaveBeenCalledWith('assoc-1', 'Relance sans réponse');
    expect(screen.getByText('suspension.suspendedSince 05/02/2027 | curator@x.org')).toBeInTheDocument();
    expect(screen.getByText('suspension.reasonLine Relance sans réponse')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'suspension.lift' })).toBeInTheDocument();
  });

  it('refuses a reason longer than 500 characters on the spot', async () => {
    mockedGet.mockResolvedValue([toPay]);
    mockedGetSuspension.mockResolvedValue(suspension({ hasInvoiceToPayByTransfer: true }));
    await renderLoaded();

    fireEvent.click(await screen.findByRole('button', { name: 'suspension.suspend' }));
    fireEvent.change(reasonField(), { target: { value: 'x'.repeat(BILLING_SUSPENSION_REASON_MAX_LENGTH + 1) } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));

    expect(screen.getByRole('alert')).toHaveTextContent('suspension.reasonTooLong');
    expect(mockedSuspend).not.toHaveBeenCalled();
  });

  it('lifts the suspension with its reason, and shows nothing more once lifted', async () => {
    mockedGet.mockResolvedValue([toPay]);
    mockedGetSuspension.mockResolvedValue(suspension({
      suspended: true, suspendedAt: '2027-02-05T10:00:00Z', suspendedByEmail: 'curator@x.org', reason: 'Relance', hasInvoiceToPayByTransfer: true,
    }));
    mockedLift.mockResolvedValue(suspension({ hasInvoiceToPayByTransfer: true }));
    await renderLoaded();

    fireEvent.click(await screen.findByRole('button', { name: 'suspension.lift' }));
    expect(screen.getByText('suspension.liftTitle')).toBeInTheDocument();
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
    fireEvent.change(reasonField(), { target: { value: 'Relance' } });
    fireEvent.click(screen.getByRole('button', { name: 'suspension.suspendConfirm' }));

    await waitFor(() => expect(screen.getByRole('button', { name: 'suspension.lift' })).toBeInTheDocument());
    expect(screen.queryByText('suspension.suspendTitle')).not.toBeInTheDocument();
    expect(mockedGet).toHaveBeenCalledTimes(2);
    expect(mockedGetSuspension).toHaveBeenCalledTimes(2);
    expect(useToastStore.getState().toasts.map((t) => [t.type, t.messageKey])).toEqual([['warning', 'errors.billingSuspensionChanged']]);
  });

  it('a 422 keeps the dialog open with the reason refused', async () => {
    mockedGet.mockResolvedValue([toPay]);
    mockedGetSuspension.mockResolvedValue(suspension({ hasInvoiceToPayByTransfer: true }));
    mockedSuspend.mockRejectedValue({ response: { status: 422 } });
    await renderLoaded();

    fireEvent.click(await screen.findByRole('button', { name: 'suspension.suspend' }));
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
