import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, act, within } from '@testing-library/react';
import { CampaignPaymentsTab } from '../CampaignPaymentsTab';
import type { CampaignDto } from '@/types/campaign';
import type { UsePaymentsReturn } from '@/hooks/campaign/usePayments';
import type { PayoutDto } from '@/types/payment';
import { PayoutErrorCode } from '@/types/payment';
import type { PayeeDto } from '@/types/payee';

// ── Mocks ─────────────────────────────────────────────────────────────────────

vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn() }),
}));

vi.mock('next-intl', () => ({
  useTranslations: () => (key: string, params?: Record<string, unknown>) => {
    if (params) return `${key}:${JSON.stringify(params)}`;
    return key;
  },
  useFormatter: () => ({ relativeTime: () => 'now', dateTime: () => '09:15' }),
  useLocale: () => 'fr',
}));

// « Exporter cette campagne » (EXP-12): the export window loads these only once opened.
const accountingApi = vi.hoisted(() => ({
  getAccountingSummary: vi.fn(),
  listExportProfiles: vi.fn(),
  previewExport: vi.fn(),
  getAssociationProfile: vi.fn(),
  getCampaigns: vi.fn(),
}));
vi.mock('@/lib/api/accounting', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/accounting')>()),
  getAccountingSummary: accountingApi.getAccountingSummary,
  listExportProfiles: accountingApi.listExportProfiles,
  previewExport: accountingApi.previewExport,
}));
vi.mock('@/lib/api/association', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/association')>()),
  getAssociationProfile: accountingApi.getAssociationProfile,
}));
vi.mock('@/lib/api/campaign', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/campaign')>()),
  getCampaigns: accountingApi.getCampaigns,
}));

// The funds block has its own tests (CampaignFundsCard, useCampaignFunds); here only its wiring into the tab.
const fundsState = vi.hoisted(() => ({ value: null as unknown }));
vi.mock('@/hooks/campaign/useCampaignFunds', () => ({
  useCampaignFunds: () => ({
    funds: fundsState.value, isLoading: false, error: false, refreshing: false, nextRefreshAvailableAt: null,
    refresh: vi.fn(), reload: vi.fn(), confirmReceipt: vi.fn(),
  }),
}));

vi.mock('@/hooks/payee/usePayees');
vi.mock('@/stores/toastStore', () => ({
  useToastStore: () => vi.fn(),
}));
vi.mock('@/lib/api/payment', () => ({
  getBlockingReasons: vi.fn().mockResolvedValue([]),
  savePaymentProof: vi.fn(),
  downloadPaymentProof: vi.fn(),
}));

import { usePayees } from '@/hooks/payee/usePayees';
import { getBlockingReasons, savePaymentProof } from '@/lib/api/payment';

const mockUsePayees = usePayees as ReturnType<typeof vi.fn>;
const mockGetBlockingReasons = getBlockingReasons as ReturnType<typeof vi.fn>;

// ── Fixtures ──────────────────────────────────────────────────────────────────

const campaign: CampaignDto = {
  id: 'camp-1',
  name: 'Test Campaign',
  emoji: '🌍',
  description: 'desc',
  goal: 10000,
  raised: 5000,
  status: 'LIVE',
  startDate: null,
  endDate: null,
  milestones: [],
  budgetSections: [],
  category: null,
  actionPlace: null,
  reason: null,
  impactGoals: null,
  coverImage: null,
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-01T00:00:00Z',
};

const sampleSummary = {
  confirmedAmount: 500,
  confirmedCount: 2,
  pendingAmount: 100,
  txTotal: 3,
  txConfirmed: 2,
  availableBalance: 4400,
  paymentsEnabled: true,
};

/**
 * Backend reports payouts as not issuable — production running Bridge in demo mode, where a
 * payout would be simulated rather than executed. Demo mode alone does not disable the button:
 * local and staging stay enabled.
 */
const paymentsDisabledSummary = { ...sampleSummary, paymentsEnabled: false };

const samplePayout: PayoutDto = {
  id: 'payout-1',
  campaignId: 'camp-1',
  payeeId: 'payee-1',
  payeeName: 'ACME Corp',
  payeeIbanId: 'iban-1',
  ibanValue: 'FR76 0000 0000 0000 0000',
  amount: 250,
  kind: 'EXPENSE',
  typeCode: '606-mat',
  publicRef: '9b2c4f1e-0000-4000-8000-000000000001',
  label: 'Achat fournitures',
  status: 'CONFIRMED',
  createdAt: '2026-06-01T10:00:00Z',
  confirmedAt: '2026-06-01T10:05:00Z',
  onchainJobId: null,
  bridgeStatus: 'ACSC',
  bridgeLastErrorCode: null,
  bridgeCheckoutUrl: null,
  bridgePaymentTransactionId: 'bridge-tx-1',
  proof: null,
};

/** Transfer authorised at the bank but not settled yet — still PENDING for accounting. */
const inFlightPayout: PayoutDto = {
  ...samplePayout,
  id: 'payout-2',
  status: 'PENDING',
  confirmedAt: null,
  bridgeStatus: 'PDNG',
};

/** Confirmed order still waiting for the association to authorise it at its own bank. */
const awaitingBankPayout: PayoutDto = {
  ...samplePayout,
  id: 'payout-3',
  status: 'PENDING',
  confirmedAt: null,
  bridgeStatus: 'CREA',
  bridgeCheckoutUrl: 'https://pay.bridgeapi.io/link/abc',
};

/**
 * Released after an attempt that moved no money — a Bridge refusal, or a link that died unused.
 * Still PENDING and re-issuable, with no authorisation URL because the old one is dead.
 */
const releasedPayout: PayoutDto = {
  ...samplePayout,
  id: 'payout-4',
  status: 'PENDING',
  confirmedAt: null,
  bridgeStatus: null,
  bridgeCheckoutUrl: null,
  bridgeLastErrorCode: PayoutErrorCode.LINK_EXPIRED,
};

const samplePayee: PayeeDto = {
  id: 'payee-1',
  payeeType: 'COMPANY' as const,
  name: 'ACME Corp',
  identifier1: '123456789',
  identifier2: null,
  activityCode: null,
  category: null,
  city: 'Paris',
  postalCode: '75001',
  active: true,
  hasPayouts: false,
  ibans: [{ id: 'iban-1', iban: 'FR76 0000 0000', status: 'VERIFIED', vopResult: null, vopSuggestedName: null, verifiedAt: null, active: true }],
  createdAt: '2026-01-01T00:00:00Z',
};

/** Same payee, but its only IBAN has not reached VERIFIED. */
const samplePayeeUnverifiedIban = {
  ...samplePayee,
  id: 'payee-2',
  name: 'Unverified Payee',
  ibans: [{ id: 'iban-2', iban: 'FR76 1111 1111', status: 'PENDING' as const, vopResult: null, vopSuggestedName: null, verifiedAt: null, active: true }],
};

/** PERSON-type payee, required for REMUNERATION typeCodes. */
const samplePayeePerson = {
  ...samplePayee,
  id: 'payee-person-1',
  payeeType: 'PERSON' as const,
  name: 'Marie Dupont',
  identifier1: null,
  ibans: [{ id: 'iban-person-1', iban: 'FR76 4444 4444', status: 'VERIFIED' as const, vopResult: null, vopSuggestedName: null, verifiedAt: null, active: true }],
};

/** Payee whose only IBAN is VERIFIED but disabled. */
const samplePayeeDisabledIban = {
  ...samplePayee,
  id: 'payee-4',
  name: 'Disabled Iban Payee',
  ibans: [{ id: 'iban-5', iban: 'FR76 5555 5555', status: 'VERIFIED' as const, vopResult: null, vopSuggestedName: null, verifiedAt: null, active: false }],
};

/** Payee with one VERIFIED and one non-VERIFIED IBAN. */
const samplePayeeMixedIbans = {
  ...samplePayee,
  id: 'payee-3',
  name: 'Mixed Payee',
  ibans: [
    { id: 'iban-3', iban: 'FR76 2222 2222', status: 'VERIFIED' as const, vopResult: null, vopSuggestedName: null, verifiedAt: null, active: true },
    { id: 'iban-4', iban: 'FR76 3333 3333', status: 'INVALID' as const, vopResult: null, vopSuggestedName: null, verifiedAt: null, active: true },
  ],
};

const defaultSubmit = vi.fn().mockResolvedValue(samplePayout);

function setupPayments(overrides: Partial<UsePaymentsReturn> = {}): UsePaymentsReturn {
  return {
    payouts: [],
    summary: null,
    isLoading: false,
    isSaving: false,
    error: null,
    submit: defaultSubmit,
    retry: vi.fn(),
    cancel: vi.fn(),
    refetch: vi.fn(),
    awaitingReturnPayoutId: null,
    ...overrides,
  };
}

function setupMocks(payeesOverride: PayeeDto[] = [samplePayee]) {
  mockUsePayees.mockReturnValue({
    payees: payeesOverride,
    isLoading: false,
    error: null,
    fetchPayees: vi.fn(),
    addPayeeIban: vi.fn(),
    removePayeeIban: vi.fn(),
    removePayee: vi.fn(),
    refreshPayee: vi.fn(),
  });
}

/**
 * Scopes queries to the issuance form, left column of the tab.
 *
 * Scoping matters: the journal below has selects of its own, so an index into every combobox on
 * the page would reach the wrong one.
 */
function issueForm() {
  return within(document.querySelector('.pay-form-grid .cm-card') as HTMLElement);
}

/** Fills the form with a valid payment. */
function fillValidForm(form: ReturnType<typeof issueForm>) {
  // Select payee (auto-fills IBAN since only one VERIFIED)
  fireEvent.change(form.getAllByRole('combobox')[1], { target: { value: 'payee-1' } });
  // Select typeCode
  fireEvent.change(form.getAllByRole('combobox')[0], { target: { value: '606-mat' } });
  fireEvent.change(form.getByPlaceholderText('0,00'), { target: { value: '100' } });
  fireEvent.change(form.getByPlaceholderText('form.labelPlaceholder'), {
    target: { value: 'Achat de fournitures diverses' },
  });
}

/**
 * Gives the header cells a measurable width.
 *
 * jsdom lays nothing out, so every `getBoundingClientRect` returns zero and the resize arithmetic
 * has nothing to divide by. These are the numbers the component would read from a real layout.
 */
function stubHeaderWidths(container: HTMLElement, widths: number[]) {
  container.querySelectorAll('.pj-table thead th').forEach((cell, i) => {
    (cell as HTMLElement).getBoundingClientRect = () => ({ width: widths[i] } as DOMRect);
  });
}

/** The row the journal renders for a payout, by its beneficiary cell. */
function journalRows() {
  return [...document.querySelectorAll('tr.pj-row')];
}

beforeEach(() => {
  vi.clearAllMocks();
  mockGetBlockingReasons.mockResolvedValue([]);
});

// ── Tests ──────────────────────────────────────────────────────────────────────

describe('CampaignPaymentsTab', () => {
  it('renders stats bar with summary data', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ summary: sampleSummary })} />);

    expect(screen.getByText('stats.availableBalance')).toBeDefined();
    expect(screen.getByText('stats.paid')).toBeDefined();
    expect(screen.getByText('stats.pending')).toBeDefined();
    expect(screen.getByText('stats.transactions')).toBeDefined();
    expect(screen.getByText('stats.confirmed')).toBeDefined();
  });

  it('the first stat is the amount payments can use, from the funds (same figure as the creation check)', () => {
    setupMocks();
    fundsState.value = {
      provider: 'HELLOASSO', raised: 100, atProvider: 40, payoutPreparing: 0, inTransit: 30, available: 30, withdrawn: 0,
      paidOut: 10, pendingPayouts: 0, disbursable: 20, cashOuts: [], manualReleases: [], lastSyncAt: null,
      syncError: false, syncErrorCode: null, nextRefreshAvailableAt: null,
    };
    try {
      render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ summary: sampleSummary })} />);
      const stat = screen.getByText('stats.availableBalance').closest('.cm-stat')!;
      expect(within(stat as HTMLElement).getByText('20,00 €')).toBeDefined();
      expect(within(stat as HTMLElement).getByText('stats.availableSub')).toBeDefined();
      expect(document.getElementById('funds-card')).not.toBeNull();
    } finally {
      fundsState.value = null;
    }
  });

  // ── Issuance panel ─────────────────────────────────────────────────────────

  it('keeps the issuance form beside the breakdown, above the journal', () => {
    setupMocks();
    const { container } = render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);

    const grid = container.querySelector('.pay-form-grid')!;
    expect(grid.querySelectorAll(':scope > .cm-card')).toHaveLength(2);
    expect(within(grid as HTMLElement).getByRole('button', { name: /form.submit/i })).toBeDefined();
  });

  it('submit button is disabled when form is empty', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);

    const btn = screen.getByRole('button', { name: /form.submit/i });
    expect((btn as HTMLButtonElement).disabled).toBe(true);
  });

  it('submit button enables when all required fields are valid', async () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    fillValidForm(issueForm());

    await waitFor(() => {
      const btn = screen.getByRole('button', { name: /form.submit/i });
      expect((btn as HTMLButtonElement).disabled).toBe(false);
    });
  });

  it('submit button stays disabled with an explanatory tooltip when payments are not enabled', async () => {
    setupMocks();
    render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ summary: paymentsDisabledSummary })} />,
    );
    fillValidForm(issueForm());

    await waitFor(() => {
      expect(mockGetBlockingReasons).toHaveBeenCalled();
    });
    const btn = screen.getByRole('button', { name: /form.submit/i });
    expect((btn as HTMLButtonElement).disabled).toBe(true);
    expect(btn.parentElement?.getAttribute('title')).toBe('form.paymentsDisabled');
  });

  it('clicking submit shows the confirm dialog', async () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    fillValidForm(issueForm());

    await waitFor(() => {
      expect((screen.getByRole('button', { name: /form.submit/i }) as HTMLButtonElement).disabled).toBe(false);
    });
    fireEvent.click(screen.getByRole('button', { name: /form.submit/i }));

    await waitFor(() => {
      expect(screen.getByText('confirm.title')).toBeDefined();
    });
  });

  it('confirming the dialog calls submit and resets form', async () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    fillValidForm(issueForm());

    await waitFor(() => {
      expect((screen.getByRole('button', { name: /form.submit/i }) as HTMLButtonElement).disabled).toBe(false);
    });
    fireEvent.click(screen.getByRole('button', { name: /form.submit/i }));

    await waitFor(() => screen.getByText('confirm.title'));
    fireEvent.click(screen.getByText('confirm.submit'));

    await waitFor(() => {
      expect(defaultSubmit).toHaveBeenCalledWith(
        expect.objectContaining({
          payeeId: 'payee-1',
          payeeIbanId: 'iban-1',
          amount: 100,
          kind: 'EXPENSE',
          typeCode: '606-mat',
          label: 'Achat de fournitures diverses',
        }),
      );
    });
    // The form empties itself rather than inviting a second, identical payment.
    await waitFor(() => expect((issueForm().getByPlaceholderText('0,00') as HTMLInputElement).value).toBe(''));
  });

  it('typeCode=641-rem sets kind to REMUNERATION', async () => {
    setupMocks([samplePayeePerson]);
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    const form = issueForm();

    // REMUNERATION typeCodes only list PERSON payees — select type first so the payee list updates
    fireEvent.change(form.getAllByRole('combobox')[0], { target: { value: '641-rem' } });
    fireEvent.change(form.getAllByRole('combobox')[1], { target: { value: 'payee-person-1' } });
    fireEvent.change(form.getByPlaceholderText('0,00'), { target: { value: '1000' } });
    fireEvent.change(form.getByPlaceholderText('form.labelPlaceholder'), {
      target: { value: 'Salaire mensuel développeur' },
    });

    await waitFor(() => {
      expect((screen.getByRole('button', { name: /form.submit/i }) as HTMLButtonElement).disabled).toBe(false);
    });
    fireEvent.click(screen.getByRole('button', { name: /form.submit/i }));
    await waitFor(() => screen.getByText('confirm.title'));
    fireEvent.click(screen.getByText('confirm.submit'));

    await waitFor(() => {
      expect(defaultSubmit).toHaveBeenCalledWith(
        expect.objectContaining({ kind: 'REMUNERATION', typeCode: '641-rem' }),
      );
    });
  });

  // ── Lot 1: verified-IBAN-only selector ─────────────────────────────────────

  it('excludes a payee with no VERIFIED IBAN from the payee dropdown entirely', () => {
    setupMocks([samplePayeeUnverifiedIban]);
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    const form = issueForm();

    const payeeSelect = form.getAllByRole('combobox')[1];
    expect(form.queryByRole('option', { name: 'Unverified Payee' })).toBeNull();
    fireEvent.change(payeeSelect, { target: { value: 'payee-2' } });
    expect((payeeSelect as HTMLSelectElement).value).toBe('');
  });

  it('excludes a payee whose only VERIFIED IBAN is disabled from the payee dropdown', () => {
    setupMocks([samplePayeeDisabledIban]);
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    const form = issueForm();

    expect(form.queryByRole('option', { name: 'Disabled Iban Payee' })).toBeNull();
  });

  it('does not auto-select and excludes non-VERIFIED IBANs from the multi-IBAN selector', () => {
    setupMocks([samplePayeeMixedIbans]);
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    const form = issueForm();

    fireEvent.change(form.getAllByRole('combobox')[1], { target: { value: 'payee-3' } });

    // Only one VERIFIED IBAN exists among the two -> auto-selected, no dropdown shown, invalid one not offered
    expect(form.queryByText('FR76 3333 3333')).toBeNull();
    expect(form.getByText('FR76 2222 2222')).toBeDefined();
  });

  // ── Lot 1: payment blocking reason pills ───────────────────────────────────

  it('renders a pill and disables submit when a blocking reason is active', async () => {
    mockGetBlockingReasons.mockResolvedValue(['INSUFFICIENT_BALANCE']);
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    fillValidForm(issueForm());

    await waitFor(() => {
      expect(screen.getByText('blocking.insufficientBalance')).toBeDefined();
    });
    expect((screen.getByRole('button', { name: /form.submit/i }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('renders the descriptionTooShort pill client-side, without waiting on the blocking-reasons API', async () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    const form = issueForm();

    fireEvent.change(form.getAllByRole('combobox')[1], { target: { value: 'payee-1' } });
    fireEvent.change(form.getAllByRole('combobox')[0], { target: { value: '606-mat' } });
    fireEvent.change(form.getByPlaceholderText('0,00'), { target: { value: '100' } });
    fireEvent.change(form.getByPlaceholderText('form.labelPlaceholder'), {
      target: { value: 'dfgdfg' },
    });

    expect(screen.getByText('blocking.descriptionTooShort')).toBeDefined();
    expect((screen.getByRole('button', { name: /form.submit/i }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('shows no pills when there are no active blocking reasons', async () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);
    const form = issueForm();

    fireEvent.change(form.getAllByRole('combobox')[1], { target: { value: 'payee-1' } });
    fireEvent.change(form.getByPlaceholderText('0,00'), { target: { value: '100' } });

    await waitFor(() => expect(mockGetBlockingReasons).toHaveBeenCalled());
    expect(screen.queryByText('blocking.insufficientBalance')).toBeNull();
    expect(screen.queryByText('blocking.descriptionTooShort')).toBeNull();
  });

  // ── Journal: anatomy of a row ──────────────────────────────────────────────

  it('gives each row its own cell per information, reference included', () => {
    setupMocks();
    const { container } = render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />,
    );

    const row = journalRows()[0];
    expect(row.querySelector('.pj-payee')?.textContent).toBe('ACME Corp');
    expect(row.querySelector('.pj-type')?.textContent).toBe('typeCodes.606-mat');
    expect(row.querySelector('.pj-code')?.textContent).toBe('606-mat');
    // The reference is Bridge's own transaction id — the payout's only identifier that also
    // exists outside CommonLink.
    expect(row.querySelector('.pj-ref')?.textContent).toBe('bridge-tx-1');
    // The amount carries no status colour — that is the badge's job alone.
    expect(row.querySelector('.pj-amount')?.getAttribute('style')).toBeNull();
    // The journal no longer stacks `.pay-row` flex lines; the breakdown card still does.
    expect(container.querySelector('.pj-card .pay-row')).toBeNull();
  });

  it('shows no reference at all on a payout no transfer was ever ordered for', () => {
    // Nothing is invented in its place: a made-up reference would not match anything Bridge or the
    // bank knows about.
    setupMocks();
    const payouts = [
      { ...samplePayout, id: 'with', bridgePaymentTransactionId: 'bridge-tx-9' },
      { ...releasedPayout, id: 'without', bridgePaymentTransactionId: null },
    ];
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    const refs = [...document.querySelectorAll('.pj-ref')].map((n) => n.textContent);
    expect(refs).toEqual(['bridge-tx-9']);
  });

  it('shows the translated label of a preset type code, in journal and breakdown', () => {
    setupMocks();
    const payout = { ...samplePayout, typeCode: '604-svc' };
    const { container } = render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [payout] })} />);

    expect(container.querySelector('.pj-type')?.textContent).toBe('typeCodes.604-svc');
    expect(container.querySelector('.breakdown-label')?.textContent).toBe('typeCodes.604-svc');
    // Lone category: the donut still draws its ring.
    expect(container.querySelector('path.donut-segment')).not.toBeNull();
  });

  it('shows a custom type code as typed', () => {
    setupMocks();
    const payout = { ...samplePayout, typeCode: 'Frais divers' };
    const { container } = render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [payout] })} />);

    expect(container.querySelector('.pj-type')?.textContent).toBe('Frais divers');
  });

  // ── Journal: breakdown card ────────────────────────────────────────────────

  it('lists each expense line under the donut, with its settled transactions in an expandable entry', () => {
    setupMocks();
    const payouts = [
      { ...samplePayout, id: 'a', typeCode: '604-svc', amount: 100, payeeName: 'Alpha' },
      { ...samplePayout, id: 'b', typeCode: '604-svc', amount: 50, payeeName: 'Beta' },
      { ...samplePayout, id: 'c', typeCode: '606-mat', amount: 400, payeeName: 'Gamma' },
      // Not settled: stays out of the breakdown.
      { ...inFlightPayout, id: 'd', typeCode: '604-svc', amount: 999, payeeName: 'Delta' },
    ];
    const { container } = render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    const items = container.querySelectorAll('details.breakdown-item');
    expect(items).toHaveLength(2);
    // Largest line first.
    expect(items[0].querySelector('.breakdown-label')?.textContent).toBe('typeCodes.606-mat');
    expect(items[1].querySelector('.breakdown-count')?.textContent).toBe('breakdown.count:{"count":2}');
    const names = [...items[1].querySelectorAll('.pay-row-name')].map((n) => n.textContent);
    expect(names).toEqual(['Alpha', 'Beta']);
  });

  it('lays the breakdown out as chart and lines side by side', () => {
    setupMocks();
    const { container } = render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />,
    );

    const split = container.querySelector('.breakdown-split')!;
    expect(split.querySelector('.cm-donut-center')).not.toBeNull();
    expect(split.querySelector('.breakdown-list')).not.toBeNull();
  });

  it('keeps a single expense line expanded at a time', () => {
    setupMocks();
    const payouts = [
      { ...samplePayout, id: 'a', typeCode: '604-svc', amount: 100 },
      { ...samplePayout, id: 'c', typeCode: '606-mat', amount: 400 },
    ];
    const { container } = render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);
    const [first, second] = [...container.querySelectorAll<HTMLDetailsElement>('details.breakdown-item')];

    act(() => { first.open = true; fireEvent(first, new Event('toggle')); });
    expect(first.open).toBe(true);

    act(() => { second.open = true; fireEvent(second, new Event('toggle')); });
    expect(second.open).toBe(true);
    expect(first.open).toBe(false);
  });

  // ── Journal: list states ───────────────────────────────────────────────────

  it('shows empty state when no payouts', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [] })} />);

    expect(screen.getByText('history.empty')).toBeDefined();
  });

  it('shows loading spinner while fetching', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ isLoading: true })} />);

    // spinner present (animate-spin div)
    const spinner = document.querySelector('.animate-spin');
    expect(spinner).toBeTruthy();
  });

  it('shows error state', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ error: 'common.errors.serverError' })} />);

    expect(screen.getByText('common.errors.serverError')).toBeDefined();
  });

  // ── Journal: search, filters, sort, counters ───────────────────────────────

  it('lets the content size the columns until someone resizes one', () => {
    // Content-driven widths are what keep a short beneficiary from leaving a gulf beside it; the
    // moment a viewer moves an edge, measured shares take over and the layout stops re-deriving
    // them. jsdom lays nothing out, so the table here stays on the browser's own algorithm.
    setupMocks();
    const { container } = render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />,
    );

    const table = container.querySelector('.pj-table')!;
    expect([...table.querySelectorAll('colgroup col')].map((c) => c.className)).toEqual([
      'pj-col-date', 'pj-col-payee', 'pj-col-type', 'pj-col-amount', 'pj-col-status', 'pj-col-proof', 'pj-col-action',
    ]);
    expect([...table.querySelectorAll('colgroup col')].every((c) => !c.getAttribute('style'))).toBe(true);
    expect(table.classList.contains('pj-table-sized')).toBe(false);

    // Five handles for seven columns: nothing follows the last one, and the proof icon column has none.
    expect(container.querySelectorAll('.pj-resizer')).toHaveLength(5);
  });

  it('moves width between two neighbours, never past the table', () => {
    // The whole point of shares that sum to 100%: a resize redistributes, it never widens the
    // table, so the journal can never grow a horizontal scrollbar.
    setupMocks();
    const { container } = render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />,
    );
    stubHeaderWidths(container, [100, 200, 300, 100, 150, 50, 100]);

    fireEvent.keyDown(container.querySelectorAll('.pj-resizer')[0], { key: 'ArrowRight' });

    const widths = [...container.querySelectorAll('.pj-table colgroup col')]
      .map((c) => parseFloat((c as HTMLElement).style.width));
    // 16px of a 1000px table: the date column gains 1.6 points, the beneficiary loses them.
    expect(widths[0]).toBeCloseTo(11.6, 5);
    expect(widths[1]).toBeCloseTo(18.4, 5);
    expect(widths.reduce((a, b) => a + b, 0)).toBeCloseTo(100, 5);
  });

  it('refuses to squeeze a neighbour below its minimum', () => {
    setupMocks();
    const { container } = render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />,
    );
    // The beneficiary column is already at the 64px floor, so it can give nothing away.
    stubHeaderWidths(container, [100, 64, 300, 100, 136, 64, 236]);

    fireEvent.keyDown(container.querySelectorAll('.pj-resizer')[0], { key: 'ArrowRight' });

    const widths = [...container.querySelectorAll('.pj-table colgroup col')]
      .map((c) => parseFloat((c as HTMLElement).style.width));
    expect(widths[0]).toBeCloseTo(10, 5);
    expect(widths[1]).toBeCloseTo(6.4, 5);
    expect(widths.reduce((a, b) => a + b, 0)).toBeCloseTo(100, 5);
  });

  it('searches across beneficiary, account line and reference', () => {
    setupMocks();
    const payouts = [
      { ...samplePayout, id: 'a', payeeName: 'Scale That' },
      { ...samplePayout, id: 'b', payeeName: 'Autre Fournisseur', typeCode: '628-ges' },
    ];
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'scale' } });
    expect(journalRows()).toHaveLength(1);
    expect(journalRows()[0].querySelector('.pj-payee')?.textContent).toBe('Scale That');

    // The reference is what the association reads off its bank statement, so it must match too.
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'bridge-tx-1' } });
    expect(journalRows()).toHaveLength(2);
  });

  it('counts each quick filter and narrows the list to it', () => {
    setupMocks();
    const payouts = [
      samplePayout,
      inFlightPayout,
      releasedPayout,
      { ...samplePayout, id: 'f', status: 'FAILED' as const, bridgeStatus: 'RJCT' as const, bridgeLastErrorCode: PayoutErrorCode.AM04 },
    ];
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    const pill = (name: string) => screen.getByRole('button', { name: new RegExp(`^${name}`) });
    expect(pill('journal.pills.ALL').textContent).toContain('4');
    // Only the released payout asks for a click here: a terminal refusal offers nothing.
    expect(pill('journal.pills.TODO').textContent).toContain('1');
    expect(pill('journal.pills.FAILED').textContent).toContain('1');
    expect(pill('journal.pills.DONE').textContent).toContain('1');

    fireEvent.click(pill('journal.pills.FAILED'));
    expect(journalRows()).toHaveLength(1);
    expect(screen.getByText('state.FAILED')).toBeDefined();
  });

  it('gives cancelled payouts a pill of their own', () => {
    setupMocks();
    const cancelled: PayoutDto = { ...releasedPayout, id: 'c', status: 'CANCELLED' };
    render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout, cancelled] })} />,
    );

    const pill = (name: string) => screen.getByRole('button', { name: new RegExp(`^${name}`) });
    expect(pill('journal.pills.CANCELLED').textContent).toContain('1');
    // A cancellation asks for nothing: it is never counted as something to handle.
    expect(pill('journal.pills.TODO').textContent).toContain('0');

    fireEvent.click(pill('journal.pills.CANCELLED'));
    expect(journalRows()).toHaveLength(1);
    expect(within(journalRows()[0] as HTMLElement).getByText('state.CANCELLED')).toBeDefined();
  });

  it('reaches refused payouts in one click whatever the page shows', () => {
    setupMocks();
    // Forty rows: a refusal in fortieth position is invisible in a chronological feed.
    const payouts: PayoutDto[] = Array.from({ length: 40 }, (_, i) => ({
      ...samplePayout,
      id: `p-${i}`,
      createdAt: `2026-06-${String((i % 28) + 1).padStart(2, '0')}T10:00:00Z`,
    }));
    payouts[39] = { ...payouts[39], status: 'FAILED', bridgeStatus: 'RJCT', bridgeLastErrorCode: PayoutErrorCode.AM04 };
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    // Default page size hides it.
    expect(journalRows()).toHaveLength(25);
    fireEvent.click(screen.getByRole('button', { name: /^journal\.pills\.FAILED/ }));
    expect(journalRows()).toHaveLength(1);
  });

  it('recomputes the displayed counter and total on every filter', () => {
    setupMocks();
    const payouts = [
      { ...samplePayout, id: 'a', amount: 100 },
      { ...inFlightPayout, id: 'b', amount: 50 },
    ];
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    expect(screen.getByText(/journal\.counter:\{"count":2/)).toBeDefined();
    fireEvent.click(screen.getByRole('button', { name: /^journal\.pills\.DONE/ }));
    expect(screen.getByText(/journal\.counter:\{"count":1/)).toBeDefined();
  });

  it('sorts by amount on a header button, and flips direction on a second click', () => {
    setupMocks();
    const payouts = [
      { ...samplePayout, id: 'a', amount: 100 },
      { ...samplePayout, id: 'b', amount: 900 },
    ];
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    const amounts = () => journalRows().map((r) => r.querySelector('.pj-amount')?.textContent);
    fireEvent.click(screen.getByRole('button', { name: /journal\.col\.amount/ }));
    expect(amounts()[0]).toContain('900');
    fireEvent.click(screen.getByRole('button', { name: /journal\.col\.amount/ }));
    expect(amounts()[0]).toContain('100');
  });

  it('sorts by date descending by default', () => {
    setupMocks();
    const payouts = [
      { ...samplePayout, id: 'old', amount: 100, createdAt: '2026-06-01T10:00:00Z' },
      { ...samplePayout, id: 'new', amount: 900, createdAt: '2026-07-01T10:00:00Z' },
    ];
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    const header = screen.getByRole('button', { name: /journal\.col\.date/ }).closest('th');
    expect(header?.getAttribute('aria-sort')).toBe('descending');
    expect(journalRows()[0].querySelector('.pj-amount')?.textContent).toContain('900');
  });

  it('dates an operation to the second, not to the day', () => {
    // Two transfers to the same beneficiary for the same amount on the same day are told apart by
    // nothing else, and a statement is reconciled on the instant.
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />);

    expect(journalRows()[0].querySelector('.pj-date')?.textContent)
      .toMatch(/^\d{2}\/\d{2}\/\d{4} \d{2}:\d{2}:\d{2}$/);
  });

  it('explains an empty result and offers a way out', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />);

    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'introuvable' } });
    expect(journalRows()).toHaveLength(0);
    expect(screen.getByText('journal.noMatch.title')).toBeDefined();
    expect(screen.getByText('journal.noMatch.hint')).toBeDefined();

    fireEvent.click(screen.getByRole('button', { name: 'journal.reset' }));
    expect(journalRows()).toHaveLength(1);
  });

  // ── Journal: status badges ─────────────────────────────────────────────────

  it('names every state in words, never in an icon alone', () => {
    setupMocks();
    const payouts = [samplePayout, inFlightPayout, awaitingBankPayout, releasedPayout];
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    expect(screen.getByText('state.CONFIRMED')).toBeDefined();
    expect(screen.getByText('state.AUTHORISED')).toBeDefined();
    expect(screen.getByText('state.AWAITING_AUTHORISATION')).toBeDefined();
    expect(screen.getByText('state.RETRYABLE')).toBeDefined();
  });

  it('marks a settled payout as executed', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />);

    expect(screen.getByText('state.CONFIRMED')).toBeDefined();
    expect(screen.queryByText('state.AWAITING_AUTHORISATION')).toBeNull();
  });

  it('shows an authorised but unsettled transfer as authorised, not settled', () => {
    // The bank has the order but the beneficiary is credited days later — "executed" here would
    // claim the money arrived.
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [inFlightPayout] })} />);

    expect(screen.getByText('state.AUTHORISED')).toBeDefined();
    expect(screen.queryByText('state.CONFIRMED')).toBeNull();
  });

  it('keeps the plain pending state for a payout never submitted to Bridge', () => {
    setupMocks();
    const neverAttempted: PayoutDto = {
      ...samplePayout,
      status: 'PENDING',
      confirmedAt: null,
      bridgeStatus: null,
      bridgeLastErrorCode: null,
    };
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [neverAttempted] })} />);

    expect(screen.getByText('state.PENDING')).toBeDefined();
    expect(screen.queryByText('state.RETRYABLE')).toBeNull();
  });

  it('distinguishes a payout whose last transfer attempt failed from one never attempted', () => {
    // The backend releases a failed initiation back to PENDING on purpose — FAILED is terminal and
    // nothing was debited. Without a distinct state the association sees the same row as a payout
    // it has not submitted yet, and never learns it has to retry.
    setupMocks();
    const releasedAfterFailure: PayoutDto = {
      ...samplePayout,
      status: 'PENDING',
      confirmedAt: null,
      bridgeStatus: null,
      bridgeLastErrorCode: PayoutErrorCode.DESTINATION_UNVERIFIED,
    };
    render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [releasedAfterFailure] })} />,
    );

    expect(screen.getByText('state.RETRYABLE')).toBeDefined();
    // The row must name the actual cause, not a generic "something went wrong" — here the
    // destination read-back guard, which is a control refusing rather than a bank being busy.
    expect(document.querySelector('.pj-reason')?.textContent)
      .toBe('history.errorCode.DESTINATION_UNVERIFIED');
    expect(screen.queryByText('state.CONFIRMED')).toBeNull();
  });

  it('surfaces the bank rejection reason on the row of a failed payout', () => {
    setupMocks();
    const failed: PayoutDto = {
      ...samplePayout,
      status: 'FAILED',
      bridgeStatus: 'RJCT',
      bridgeLastErrorCode: PayoutErrorCode.AM04,
    };
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [failed] })} />);

    // Translated from the stable code, never the stored string: that one is Bridge's bare ISO
    // reason or one of our English messages, and it used to land in a tooltip verbatim.
    expect(screen.getByText('state.FAILED')).toBeDefined();
    expect(document.querySelector('.pj-reason')?.textContent).toBe('history.errorCode.AM04');
  });

  it('never captions a settled transfer with a stale failure', () => {
    // An error code left over from an attempt that was later re-issued must not read as "solde
    // insuffisant" under a payment the beneficiary has been credited for.
    setupMocks();
    const settledAfterRetry: PayoutDto = { ...samplePayout, bridgeLastErrorCode: PayoutErrorCode.AM04 };
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [settledAfterRetry] })} />);

    expect(screen.getByText('state.CONFIRMED')).toBeDefined();
    expect(document.querySelector('.pj-reason')).toBeNull();
    fireEvent.click(journalRows()[0]);
    expect(document.querySelector('.pd-reason')).toBeNull();
  });

  // ── Journal: row actions ───────────────────────────────────────────────────

  it('offers a bank-authorisation link while the transfer awaits the association', () => {
    // The association is the debtor: an initiation it never authorised moves no money, so the tab
    // must let it resume instead of stranding the payout.
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [awaitingBankPayout] })} />);

    const link = screen.getByRole('link', { name: 'history.authorise' });
    expect(link.getAttribute('href')).toBe('https://pay.bridgeapi.io/link/abc');
  });

  it('states the wait instead of the link right after the return from the bank', () => {
    // Coming back from the bank the payout is still CREA only because Bridge has not finished
    // notifying — CREA, ACTC and PDNG landed within 24 seconds of each other on 2026-09-22. The
    // link here would re-open one being consumed, and re-clicking it is the natural reflex.
    setupMocks();
    render(
      <CampaignPaymentsTab
        campaign={campaign}
        payments={setupPayments({
          payouts: [awaitingBankPayout],
          awaitingReturnPayoutId: awaitingBankPayout.id,
        })}
      />,
    );

    expect(screen.queryByRole('link', { name: 'history.authorise' })).toBeNull();
    expect(screen.getByText('history.awaitingBank')).toBeTruthy();
  });

  it('offers a retry on a payout whose last attempt failed, without re-creating it', async () => {
    // Nothing was debited, so the payout was deliberately left retryable rather than failed. With
    // no action that only meant something in the database: the association re-created the payout
    // instead, which is how four identical rows appeared from one payment on 2026-09-23.
    setupMocks();
    const retry = vi.fn().mockResolvedValue(samplePayout);
    render(
      <CampaignPaymentsTab
        campaign={campaign}
        payments={setupPayments({ payouts: [releasedPayout], retry })}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'history.retry' }));

    await waitFor(() => expect(retry).toHaveBeenCalledWith(releasedPayout.id));
    // Re-issuing, not re-creating: the accounting row the association filled in is reused.
    expect(defaultSubmit).not.toHaveBeenCalled();
  });

  it('does not open the detail panel when the row action is clicked', () => {
    // Opening a panel and ordering a real bank transfer must not be the same gesture.
    setupMocks();
    const retry = vi.fn().mockResolvedValue(samplePayout);
    render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [releasedPayout], retry })} />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'history.retry' }));
    expect(document.querySelector('.side-panel')).toBeNull();
  });

  it('offers no retry while the transfer is still in flight', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [inFlightPayout] })} />);

    expect(screen.queryByRole('button', { name: 'history.retry' })).toBeNull();
  });

  it('offers no authorisation link once the transfer is settled', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />);

    expect(screen.queryByRole('link', { name: 'history.authorise' })).toBeNull();
  });

  // ── Detail panel ───────────────────────────────────────────────────────────

  it('opens the detail panel on a row click, with what the six columns cannot hold', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />);

    fireEvent.click(journalRows()[0]);

    const panel = within(document.querySelector('.side-panel') as HTMLElement);
    expect(panel.getByText('detail.title')).toBeDefined();
    expect(panel.getByText('FR76 0000 0000 0000 0000')).toBeDefined();
    expect(panel.getByText('detail.createdAt')).toBeDefined();
    // The payment's free-text justification stays out of the new screen entirely.
    expect(panel.queryByText('Achat fournitures')).toBeNull();
  });

  it('gives the full refusal sentence in the detail panel of a failed payout', () => {
    setupMocks();
    const failed: PayoutDto = {
      ...samplePayout,
      status: 'FAILED',
      bridgeStatus: 'RJCT',
      bridgeLastErrorCode: PayoutErrorCode.AM04,
    };
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [failed] })} />);

    fireEvent.click(journalRows()[0]);
    expect(document.querySelector('.pd-reason')?.textContent).toBe('history.errorCode.AM04');
  });

  it('opens the detail panel from the keyboard on a row whose action is a button', () => {
    // Those rows carry no chevron, and the panel is the only place the full refusal sentence is.
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [releasedPayout] })} />);

    const row = journalRows()[0];
    expect(row.querySelector('.pj-chevron')).toBeNull();
    fireEvent.keyDown(row, { key: 'Enter', target: row });

    expect(document.querySelector('.side-panel')).toBeTruthy();
  });

  it('pins the payout action to the panel footer, out of the scrolling body', () => {
    // The action is why a row is opened at all; at the end of the detail list it sat below the
    // fold on exactly the payouts that have one.
    setupMocks();
    const retry = vi.fn().mockResolvedValue(samplePayout);
    render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [releasedPayout], retry })} />,
    );

    fireEvent.keyDown(journalRows()[0], { key: 'Enter', target: journalRows()[0] });

    const footer = document.querySelector('.side-panel-f') as HTMLElement;
    expect(within(footer).getByRole('button', { name: 'history.retry' })).toBeDefined();
  });

  it('offers to cancel a released payout from the panel, after confirmation', async () => {
    setupMocks();
    const cancel = vi.fn().mockResolvedValue({ ...releasedPayout, status: 'CANCELLED' });
    render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [releasedPayout], cancel })} />,
    );

    fireEvent.keyDown(journalRows()[0], { key: 'Enter', target: journalRows()[0] });
    const footer = document.querySelector('.side-panel-f') as HTMLElement;
    fireEvent.click(within(footer).getByRole('button', { name: 'history.cancel' }));

    // Nothing is sent before the association confirms.
    expect(cancel).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'history.cancelConfirm.submit' }));

    await waitFor(() => expect(cancel).toHaveBeenCalledWith(releasedPayout.id));
  });

  it('keeps the payout when the association backs out of the confirmation', () => {
    setupMocks();
    const cancel = vi.fn();
    render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [releasedPayout], cancel })} />,
    );

    fireEvent.keyDown(journalRows()[0], { key: 'Enter', target: journalRows()[0] });
    fireEvent.click(screen.getByRole('button', { name: 'history.cancel' }));
    fireEvent.click(screen.getByRole('button', { name: 'history.cancelConfirm.keep' }));

    expect(cancel).not.toHaveBeenCalled();
  });

  it('never offers to cancel a transfer in flight', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [inFlightPayout] })} />);

    expect(screen.queryByRole('button', { name: 'history.cancelShort' })).toBeNull();
    fireEvent.click(journalRows()[0]);

    expect(screen.queryByRole('button', { name: 'history.cancel' })).toBeNull();
  });

  it('offers to cancel inline, beside the retry, without opening the panel', async () => {
    setupMocks();
    const cancel = vi.fn().mockResolvedValue({ ...releasedPayout, status: 'CANCELLED' });
    render(
      <CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [releasedPayout], cancel })} />,
    );

    const row = within(journalRows()[0] as HTMLElement);
    expect(row.getByRole('button', { name: 'history.retry' })).toBeDefined();
    fireEvent.click(row.getByRole('button', { name: 'history.cancelShort' }));

    expect(document.querySelector('.side-panel')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'history.cancelConfirm.submit' }));
    await waitFor(() => expect(cancel).toHaveBeenCalledWith(releasedPayout.id));
  });

  it('stacks the cancel confirmation above the detail panel', () => {
    // The panel lives in an overlay of its own; a confirmation rendered under it cannot be clicked.
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [releasedPayout] })} />);

    fireEvent.keyDown(journalRows()[0], { key: 'Enter', target: journalRows()[0] });
    fireEvent.click(screen.getByRole('button', { name: 'history.cancel' }));

    expect(document.querySelector('.modal-backdrop')?.classList.contains('confirm-backdrop')).toBe(true);
  });

  it('carries no footer on a payout that asks nothing', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />);

    fireEvent.click(journalRows()[0]);

    expect(document.querySelector('.side-panel-f')).toBeNull();
  });

  it('closes the detail panel on Escape', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />);

    fireEvent.click(journalRows()[0]);
    expect(document.querySelector('.side-panel')).toBeTruthy();

    fireEvent.keyDown(document, { key: 'Escape' });
    expect(document.querySelector('.side-panel')).toBeNull();
  });
});

// ── Journal: proof column (accounting-export EXP-9) ─────────────────────────

describe('CampaignPaymentsTab — proof column', () => {
  const mockSaveProof = savePaymentProof as ReturnType<typeof vi.fn>;
  const proof = { date: '2026-06-02', reference: 'FAC-2026-0187', fileName: 'facture.pdf', hasFile: true };

  it('offers a proof button on every payout, whatever its status (post-sprint Lot 5)', () => {
    setupMocks();
    const payouts = [
      { ...samplePayout, id: 'done' },
      { ...inFlightPayout, id: 'in-flight' },
      { ...releasedPayout, id: 'released' },
      { ...samplePayout, id: 'failed', status: 'FAILED' as const },
      { ...samplePayout, id: 'cancelled', status: 'CANCELLED' as const },
    ];
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    expect(screen.getAllByRole('button', { name: 'add' })).toHaveLength(5);
    expect(document.querySelectorAll('.acx-clip')).toHaveLength(5);
  });

  it('saves a proof on a PENDING payout in flight', async () => {
    setupMocks();
    const refetch = vi.fn().mockResolvedValue(undefined);
    const pending = { ...inFlightPayout, id: 'in-flight' };
    mockSaveProof.mockResolvedValue({ ...pending, proof });
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [pending], refetch })} />);

    fireEvent.click(screen.getByRole('button', { name: 'add' }));
    fireEvent.change(screen.getByPlaceholderText('referencePlaceholder'), { target: { value: 'FAC-2026-0187' } });
    fireEvent.click(screen.getByRole('button', { name: 'save' }));

    await waitFor(() => expect(refetch).toHaveBeenCalledWith(true));
    expect(mockSaveProof).toHaveBeenCalledWith('camp-1', 'in-flight', { date: '', reference: 'FAC-2026-0187', file: null });
  });

  it('shows 📎 titled with the reference when a proof exists, « +📎 » otherwise', () => {
    setupMocks();
    const payouts = [{ ...samplePayout, id: 'with', proof }, { ...samplePayout, id: 'without' }];
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts })} />);

    const has = screen.getByRole('button', { name: 'has:{"name":"FAC-2026-0187"}' });
    expect(has).toHaveClass('acx-clip', 'has');
    expect(has.textContent).toBe('📎');
    const add = screen.getByRole('button', { name: 'add' });
    expect(add).toHaveClass('acx-clip', 'add');
    expect(add.textContent).toBe('+📎');
  });

  it('opens the proof dialog prefilled, without opening the detail panel', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [{ ...samplePayout, proof }] })} />);

    fireEvent.click(screen.getByRole('button', { name: /^has:/ }));

    expect(document.querySelector('.side-panel')).toBeNull();
    const dialog = screen.getByRole('dialog');
    expect(dialog).toHaveClass('mod', 'mod-sm');
    expect(within(dialog).getByDisplayValue('2026-06-02')).toBeDefined();
    expect(within(dialog).getByDisplayValue('FAC-2026-0187')).toBeDefined();
    // Context line in the journal's own formatting: fr-FR amount, Paris day of the execution.
    expect(within(dialog).getByText(/^context:/).textContent).toContain('"label":"Achat fournitures"');
    expect(within(dialog).getByText(/^context:/).textContent).toContain('"date":"01/06/2026"');
  });

  it('saves the proof and asks the tab to refresh the payouts', async () => {
    setupMocks();
    const refetch = vi.fn().mockResolvedValue(undefined);
    mockSaveProof.mockResolvedValue({ ...samplePayout, proof });
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout], refetch })} />);

    fireEvent.click(screen.getByRole('button', { name: 'add' }));
    fireEvent.change(screen.getByPlaceholderText('referencePlaceholder'), { target: { value: 'FAC-2026-0187' } });
    fireEvent.click(screen.getByRole('button', { name: 'save' }));

    await waitFor(() => expect(refetch).toHaveBeenCalledWith(true));
    expect(mockSaveProof).toHaveBeenCalledWith('camp-1', 'payout-1', { date: '', reference: 'FAC-2026-0187', file: null });
    expect(screen.queryByRole('dialog')).toBeNull();
  });
});

// ── Journal: « Exporter cette campagne » (accounting-export EXP-12) ─────────

describe('CampaignPaymentsTab — export this campaign', () => {
  const SUMMARY = {
    newCount: 3,
    newIn: 2,
    newOut: 1,
    lastBaselineExport: { id: 'x1', createdAt: '2026-11-04T08:12:00Z', operationCount: 38, formatName: 'BasiCompta', fileName: 'basicompta-2026-11-04.xlsx' },
    hasExports: true,
    totalCount: 40,
    firstOperationDate: '2026-01-05',
    firstOperationDateByCampaign: {},
    basicomptaRowsPerFile: 898,
  };
  const exportButton = () => screen.getByRole('button', { name: '⬇ journal.export' });
  const exportDialog = () => screen.getByRole('dialog', { name: 'exportModal.title' });
  const accountingRequests = () => [
    accountingApi.getAccountingSummary, accountingApi.listExportProfiles, accountingApi.previewExport,
    accountingApi.getAssociationProfile, accountingApi.getCampaigns,
  ].reduce((n, fn) => n + fn.mock.calls.length, 0);

  beforeEach(() => {
    window.localStorage.clear();
    accountingApi.getAccountingSummary.mockResolvedValue(SUMMARY);
    accountingApi.listExportProfiles.mockResolvedValue([]);
    accountingApi.previewExport.mockResolvedValue({ count: 2, fileCount: 1 });
    accountingApi.getAssociationProfile.mockResolvedValue({ id: 'asso-1' });
    accountingApi.getCampaigns.mockResolvedValue([{ id: 'camp-1', name: 'Test Campaign' }]);
  });

  it('replaces the CSV export with « ⬇ Exporter cette campagne », enabled even on an empty journal', () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);

    expect(exportButton()).toHaveClass('cm-btn', 'cm-btn-ghost', 'cm-btn-sm');
    expect(exportButton()).toBeEnabled();
  });

  it('sends no accounting request before the window is opened', async () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />);

    // Let every mount effect of the tab settle: none of them may reach the accounting side.
    await act(async () => {});
    expect(accountingRequests()).toBe(0);
    expect(screen.queryByRole('dialog', { name: 'exportModal.title' })).toBeNull();
  });

  it('opens the export window preset on this campaign, its expenses and the whole history (all editable)', async () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments({ payouts: [samplePayout] })} />);

    fireEvent.click(exportButton());

    expect(exportDialog()).toBeInTheDocument();
    await waitFor(() => expect(accountingApi.previewExport.mock.calls.at(-1)?.[0]).toMatchObject({
      campaignId: 'camp-1', type: 'OUT', period: 'ALL',
    }), { timeout: 3000 });
    const dialog = within(exportDialog());
    expect(dialog.getByRole('button', { name: 'exportModal.types.OUT' })).toHaveAttribute('aria-pressed', 'true');
    expect(dialog.getByRole('combobox', { name: 'exportModal.rows.period' })).toHaveValue('ALL');
    await dialog.findByRole('option', { name: 'Test Campaign' });
    const campaignSelect = dialog.getByRole('combobox', { name: 'exportModal.rows.campaign' });
    expect(campaignSelect).toHaveValue('camp-1');
    expect(campaignSelect).toBeEnabled();
    // The format editor opens from here too (the window owns it).
    expect(dialog.getByRole('button', { name: /exportModal\.createFormat/ })).toBeEnabled();
    expect(accountingApi.getAccountingSummary).toHaveBeenCalledTimes(1);
    expect(accountingApi.listExportProfiles).toHaveBeenCalledTimes(1);
    expect(accountingApi.getAssociationProfile).toHaveBeenCalledTimes(1);
  });

  it('shows an error instead of an endless skeleton when a load fails, and « Réessayer » reloads only what failed', async () => {
    setupMocks();
    accountingApi.getAccountingSummary.mockRejectedValueOnce(new Error('down'));
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);

    fireEvent.click(exportButton());
    const error = await within(exportDialog()).findByTestId('export-modal-error');
    expect(error).toHaveTextContent('errors.serverError');
    expect(accountingApi.previewExport).not.toHaveBeenCalled();

    fireEvent.click(within(error).getByRole('button', { name: 'exportModal.retry' }));

    await waitFor(() => expect(accountingApi.getAccountingSummary).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(accountingApi.previewExport.mock.calls.at(-1)?.[0]).toMatchObject({
      campaignId: 'camp-1', type: 'OUT', period: 'ALL',
    }), { timeout: 3000 });
    expect(screen.queryByTestId('export-modal-error')).toBeNull();
    expect(accountingApi.listExportProfiles).toHaveBeenCalledTimes(1);
    expect(accountingApi.getAssociationProfile).toHaveBeenCalledTimes(1);
  });

  it('closes the window and reloads its data on the next opening', async () => {
    setupMocks();
    render(<CampaignPaymentsTab campaign={campaign} payments={setupPayments()} />);

    fireEvent.click(exportButton());
    await waitFor(() => expect(accountingApi.getAccountingSummary).toHaveBeenCalledTimes(1));
    fireEvent.click(within(exportDialog()).getByRole('button', { name: 'exportModal.cancel' }));
    expect(screen.queryByRole('dialog', { name: 'exportModal.title' })).toBeNull();

    fireEvent.click(exportButton());
    await waitFor(() => expect(accountingApi.getAccountingSummary).toHaveBeenCalledTimes(2));
    expect(exportDialog()).toBeInTheDocument();
  });
});
