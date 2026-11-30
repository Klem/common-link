import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { IssuePaymentForm } from '../IssuePaymentForm';
import type { PayeeDto } from '@/types/payee';
import type { PayoutDto } from '@/types/payment';

// Post-sprint Lot 5: a proof chosen in the issuance form, sent once the payout is issued.

vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn() }) }));
vi.mock('next-intl', () => ({
  useTranslations: () => (key: string, params?: Record<string, unknown>) => (params ? `${key}:${JSON.stringify(params)}` : key),
}));
const addToast = vi.fn();
vi.mock('@/stores/toastStore', () => ({
  useToastStore: (selector: (s: { addToast: typeof addToast }) => unknown) => selector({ addToast }),
}));
const { mockSaveProof } = vi.hoisted(() => ({ mockSaveProof: vi.fn() }));
vi.mock('@/lib/api/payment', () => ({
  getBlockingReasons: vi.fn().mockResolvedValue([]),
  savePaymentProof: mockSaveProof,
  downloadPaymentProof: vi.fn(),
}));
vi.mock('@/hooks/payee/usePayees');

import { usePayees } from '@/hooks/payee/usePayees';

const payee: PayeeDto = {
  id: 'payee-1', payeeType: 'COMPANY', name: 'ACME Corp', identifier1: '123456789', identifier2: null, activityCode: null,
  category: null, city: 'Paris', postalCode: '75001', active: true, hasPayouts: false,
  ibans: [{ id: 'iban-1', iban: 'FR76 0000 0000', status: 'VERIFIED', vopResult: null, vopSuggestedName: null, verifiedAt: null, active: true }],
  createdAt: '2026-01-01T00:00:00Z',
};

/** The payout `submit` resolves with: issued, awaiting the bank authorisation (Bridge checkout). */
const issued: PayoutDto = {
  id: 'payout-9', campaignId: 'c1', payeeId: 'payee-1', payeeName: 'ACME Corp', payeeIbanId: 'iban-1',
  ibanValue: 'FR76 0000 0000', amount: 20, kind: 'EXPENSE', typeCode: '606-mat', publicRef: null,
  label: 'Achat de fournitures diverses', status: 'PENDING', createdAt: '2026-11-30T10:00:00Z', confirmedAt: null,
  onchainJobId: null, bridgeStatus: 'CREA', bridgeLastErrorCode: null, bridgeCheckoutUrl: 'https://bank.example/auth',
  bridgePaymentTransactionId: null, proof: null,
};
/** Same payout when no bank step is left (the page stays). */
const settled: PayoutDto = { ...issued, status: 'CONFIRMED', bridgeStatus: 'ACSC', bridgeCheckoutUrl: null };

const pdf = new File(['%PDF'], 'facture.pdf', { type: 'application/pdf' });

let href = '';
const originalLocation = window.location;
beforeEach(() => {
  vi.clearAllMocks();
  (usePayees as ReturnType<typeof vi.fn>).mockReturnValue({ payees: [payee] });
  href = '';
  Object.defineProperty(window, 'location', {
    configurable: true,
    value: { get href() { return href; }, set href(value: string) { href = value; } },
  });
});
afterEach(() => {
  Object.defineProperty(window, 'location', { configurable: true, value: originalLocation });
});

function renderForm(submitted: PayoutDto = issued) {
  const props = {
    campaignId: 'c1', submit: vi.fn().mockResolvedValue(submitted), isSaving: false, paymentsDisabled: false,
    onFundsChanged: vi.fn(),
  };
  render(<IssuePaymentForm {...props} />);
  return props;
}

function fill() {
  const selects = screen.getAllByRole('combobox');
  fireEvent.change(selects[0], { target: { value: '606-mat' } });
  fireEvent.change(selects[1], { target: { value: 'payee-1' } });
  fireEvent.change(screen.getByPlaceholderText('0,00'), { target: { value: '20' } });
  fireEvent.change(screen.getByPlaceholderText('form.labelPlaceholder'), { target: { value: 'Achat de fournitures diverses' } });
}

/** Opens the proof dialog from the form, fills it and validates it (local mode). */
function chooseProof({ date = '2026-11-28', reference = 'FAC-77', file = pdf as File | null } = {}) {
  fireEvent.click(screen.getByRole('button', { name: 'form.proofAdd' }));
  fireEvent.change(document.querySelector('input[type="date"]')!, { target: { value: date } });
  fireEvent.change(screen.getByPlaceholderText('referencePlaceholder'), { target: { value: reference } });
  if (file) fireEvent.change(screen.getByTestId('proof-file-input'), { target: { files: [file] } });
  fireEvent.click(screen.getByRole('button', { name: 'apply' }));
}

async function issue() {
  await waitFor(() => expect(screen.getByRole('button', { name: 'form.submit' })).not.toBeDisabled());
  fireEvent.click(screen.getByRole('button', { name: 'form.submit' }));
  await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'confirm.submit' })); });
}

describe('IssuePaymentForm — proof chosen before issuing', () => {
  it('opens the proof dialog in local mode and shows a summary of the chosen proof', () => {
    renderForm();

    chooseProof();

    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByTestId('issue-proof-summary')).toHaveTextContent('facture.pdf · 28/11/2026 · FAC-77');
    expect(screen.queryByRole('button', { name: 'form.proofAdd' })).toBeNull();
    expect(mockSaveProof).not.toHaveBeenCalled();
  });

  it('« Modifier » reopens the dialog on the chosen proof and keeps the change', () => {
    renderForm();
    chooseProof();

    fireEvent.click(screen.getByRole('button', { name: 'form.proofEdit' }));
    expect(screen.getByDisplayValue('2026-11-28')).toBeDefined();
    expect(screen.getByDisplayValue('FAC-77')).toBeDefined();
    expect(screen.getByTestId('proof-file-line')).toHaveTextContent('facture.pdf');
    fireEvent.change(screen.getByPlaceholderText('referencePlaceholder'), { target: { value: 'FAC-78' } });
    fireEvent.click(screen.getByRole('button', { name: 'apply' }));

    expect(screen.getByTestId('issue-proof-summary')).toHaveTextContent('facture.pdf · 28/11/2026 · FAC-78');
  });

  it('« Retirer » drops the chosen proof: nothing is sent with the payment', async () => {
    const props = renderForm();
    chooseProof();

    fireEvent.click(screen.getByRole('button', { name: 'form.proofRemove' }));
    expect(screen.queryByTestId('issue-proof-summary')).toBeNull();
    fill();
    await issue();

    await waitFor(() => expect(href).toBe('https://bank.example/auth'));
    expect(props.submit).toHaveBeenCalled();
    expect(mockSaveProof).not.toHaveBeenCalled();
  });

  it('sends the proof once the payout is issued, then redirects to the bank', async () => {
    const order: string[] = [];
    const props = renderForm();
    props.submit.mockImplementation(async () => { order.push('submit'); return issued; });
    mockSaveProof.mockImplementation(async () => {
      order.push(`proof (href: "${href}")`);
      return { ...issued, proof: { date: '2026-11-28', reference: 'FAC-77', fileName: 'facture.pdf', hasFile: true } };
    });
    fill();
    chooseProof();

    await issue();

    await waitFor(() => expect(href).toBe('https://bank.example/auth'));
    expect(order).toEqual(['submit', 'proof (href: "")']);
    expect(mockSaveProof).toHaveBeenCalledWith('c1', 'payout-9', { date: '2026-11-28', reference: 'FAC-77', file: pdf });
    expect(addToast).toHaveBeenCalledWith('success', 'paymentAwaitingBank');
    // The form is emptied, its proof included.
    expect(screen.queryByTestId('issue-proof-summary')).toBeNull();
  });

  it('a refused proof never stops the payment: a one-action notice, then the bank', async () => {
    renderForm();
    mockSaveProof.mockRejectedValue(new Error('network'));
    fill();
    chooseProof();

    await issue();

    expect(await screen.findByText('proofNotSaved.title')).toBeDefined();
    expect(screen.getByText('proofNotSaved.message')).toBeDefined();
    expect(href).toBe('');
    // No cancel button (the close cross keeps its own label and also goes on to the bank).
    expect(screen.queryByText('cancel')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'proofNotSaved.continue' }));

    expect(href).toBe('https://bank.example/auth');
    expect(addToast).toHaveBeenCalledWith('success', 'paymentAwaitingBank');
  });

  it('when the page stays, a refused proof is reported in a toast', async () => {
    const props = renderForm(settled);
    mockSaveProof.mockRejectedValue(new Error('500'));
    fill();
    chooseProof({ file: null });

    await issue();

    await waitFor(() => expect(addToast).toHaveBeenCalledWith('warning', 'paymentProofNotSaved'));
    expect(addToast).toHaveBeenCalledWith('success', 'paymentSuccess');
    expect(props.onFundsChanged).toHaveBeenCalled();
    expect(href).toBe('');
  });

  it('when the page stays, a stored proof is followed by the journal refresh', async () => {
    const props = renderForm(settled);
    const order: string[] = [];
    mockSaveProof.mockImplementation(async () => { order.push('proof'); return settled; });
    props.onFundsChanged.mockImplementation(() => { order.push('refresh'); });
    fill();
    chooseProof({ file: null });

    await issue();

    await waitFor(() => expect(order).toEqual(['proof', 'refresh']));
    expect(addToast).not.toHaveBeenCalledWith('warning', 'paymentProofNotSaved');
  });
});
