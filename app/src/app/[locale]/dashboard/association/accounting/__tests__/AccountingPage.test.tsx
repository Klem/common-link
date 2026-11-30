import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { configure, fireEvent, render, screen, waitFor, within } from '@testing-library/react';

// The preview is debounced (300 ms): leave room for it on a loaded CI machine.
configure({ asyncUtilTimeout: 3000 });
import { NextIntlClientProvider } from 'next-intl';
import AccountingPage from '../page';
import { readStoredDefaultFormat, writeDefaultFormat } from '@/lib/accountingPreferences';
import type { AccountingResource } from '@/hooks/accounting/useAccountingResource';
import type { AccountingSummaryDto, ExportProfileDto } from '@/types/accounting';
import fr from '../../../../../../../messages/fr.json';

// Real French messages; API modules mocked, the page's own hooks and components are real (except the card).

vi.mock('@/components/dashboard', () => ({
  Topbar: ({ title }: { title: string }) => <header data-testid="topbar">{title}</header>,
}));

vi.mock('@/components/accounting/AccountingCard', () => ({
  AccountingCard: ({ summary, refreshKey }: { summary: AccountingResource<AccountingSummaryDto>; refreshKey: number }) => (
    <div data-testid="accounting-card" data-has-summary={String(summary.data !== null)} data-refresh-key={refreshKey} />
  ),
}));

const { mockSummary, mockProfiles, mockCreateExport, mockPreview, mockSave, mockAssociation, mockCampaigns } = vi.hoisted(() => ({
  mockSummary: vi.fn(),
  mockProfiles: vi.fn(),
  mockCreateExport: vi.fn(),
  mockPreview: vi.fn(),
  mockSave: vi.fn(),
  mockAssociation: vi.fn(),
  mockCampaigns: vi.fn(),
}));
vi.mock('@/lib/api/accounting', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/accounting')>()),
  getAccountingSummary: mockSummary,
  listExportProfiles: mockProfiles,
  createExport: mockCreateExport,
  previewExport: mockPreview,
  saveDownloadedFile: mockSave,
  listExports: vi.fn().mockResolvedValue([]),
  getAccountingEntries: vi.fn().mockResolvedValue({ items: [], total: 0, counts: { ALL: 0, IN: 0, OUT: 0 } }),
}));
vi.mock('@/lib/api/association', () => ({ getAssociationProfile: mockAssociation, updateAssociationProfile: vi.fn() }));
vi.mock('@/lib/api/campaign', () => ({ getCampaigns: mockCampaigns, deleteCampaign: vi.fn() }));

const ASSOCIATION = 'asso-1';

const MOREL: ExportProfileDto = {
  id: 'p-morel',
  name: 'Cabinet Morel',
  fileType: 'CSV',
  separator: ';',
  columns: [{ field: 'date', header: 'Date' }],
  createdAt: '2026-11-01T10:00:00Z',
  updatedAt: '2026-11-01T10:00:00Z',
  version: 0,
};

const SUMMARY: AccountingSummaryDto = {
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
const FIRST: AccountingSummaryDto = { ...SUMMARY, hasExports: false, lastBaselineExport: null, newCount: 40 };

const renderPage = () => render(
  <NextIntlClientProvider locale="fr" messages={fr}>
    <AccountingPage />
  </NextIntlClientProvider>,
);
const hero = () => screen.getByTestId('accounting-hero');
const exportDialog = () => screen.getByRole('dialog', { name: 'Exporter mes opérations' });

describe('AccountingPage', () => {
  beforeEach(() => {
    window.localStorage.clear();
    mockSummary.mockResolvedValue(SUMMARY);
    mockProfiles.mockResolvedValue([MOREL]);
    mockAssociation.mockResolvedValue({ id: ASSOCIATION });
    mockCampaigns.mockResolvedValue([]);
    mockPreview.mockResolvedValue({ count: 3, fileCount: 1 });
    mockCreateExport.mockResolvedValue({ blob: new Blob(['x']), fileName: 'f.xlsx', exportId: 'e', operationCount: 3 });
  });
  afterEach(() => vi.clearAllMocks());

  it('renders the page head, the action banner and the card fed with the page summary', async () => {
    renderPage();

    expect(screen.getByTestId('topbar')).toHaveTextContent('Comptabilité');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Comptabilité');
    expect(hero().tagName).toBe('SECTION');
    expect(hero()).toHaveClass('acx-hero');
    // State changes are announced by the banner's status region, not by a live region around the whole banner.
    expect(within(hero()).getByRole('status')).toBeInTheDocument();
    await waitFor(() => expect(hero()).toHaveAttribute('data-state', 'new'));
    expect(screen.getByTestId('accounting-card')).toHaveAttribute('data-has-summary', 'true');
    expect(mockSummary).toHaveBeenCalledTimes(1);
  });

  it('shows the stored custom default format once the formats are loaded', async () => {
    writeDefaultFormat(ASSOCIATION, 'p:p-morel');
    renderPage();
    expect(await screen.findByRole('button', { name: '⬇ Exporter pour Cabinet Morel' })).toBeInTheDocument();
  });

  it('after a one-click export: summary reloaded, card told to refresh, default format kept', async () => {
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: '⬇ Exporter pour BasiCompta' }));

    await waitFor(() => expect(mockSummary).toHaveBeenCalledTimes(2));
    expect(screen.getByTestId('accounting-card')).toHaveAttribute('data-refresh-key', '1');
    expect(readStoredDefaultFormat(ASSOCIATION)).toBeNull();
  });

  it('remembers the format of the guided first export as the default', async () => {
    mockSummary.mockResolvedValueOnce(FIRST);
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: /J’importe dans BasiCompta/ }));
    fireEvent.click(screen.getByRole('button', { name: '⬇ Exporter 40 opérations' }));

    await waitFor(() => expect(readStoredDefaultFormat(ASSOCIATION)).toBe('basicompta'));
    expect(mockSummary).toHaveBeenCalledTimes(2);
  });

  it('in the « first » situation, any export from the window makes its format the default (mock-up l.1116)', async () => {
    mockSummary.mockResolvedValueOnce(FIRST);
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: /J’importe dans BasiCompta/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Modifier' }));

    fireEvent.click(within(exportDialog()).getByRole('radio', { name: /Cabinet Morel/ }));
    fireEvent.click(within(exportDialog()).getByRole('button', { name: 'Dépenses' }));
    await waitFor(() => expect(mockPreview.mock.calls.at(-1)?.[0]).toMatchObject({
      format: 'p-morel', type: 'OUT', period: 'ALL', baseline: true,
    }));
    await waitFor(() => expect(within(exportDialog()).getByRole('button', { name: /^⬇ Exporter 3/ })).toBeEnabled());
    fireEvent.click(within(exportDialog()).getByRole('button', { name: /^⬇ Exporter 3/ }));

    await waitFor(() => expect(readStoredDefaultFormat(ASSOCIATION)).toBe('p:p-morel'));
    expect(screen.queryByRole('dialog', { name: 'Exporter mes opérations' })).not.toBeInTheDocument();
  });

  it('once an export exists, an export from the window leaves the default format alone', async () => {
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Changer de format d’export' }));
    fireEvent.click(screen.getByRole('menuitem', { name: /Choisir une campagne/ }));
    fireEvent.click(within(exportDialog()).getByRole('radio', { name: /Cabinet Morel/ }));
    await waitFor(() => expect(mockPreview.mock.calls.at(-1)?.[0]).toMatchObject({ format: 'p-morel', baseline: false }));
    await waitFor(() => expect(within(exportDialog()).getByRole('button', { name: /^⬇ Exporter 3/ })).toBeEnabled());
    fireEvent.click(within(exportDialog()).getByRole('button', { name: /^⬇ Exporter 3/ }));

    await waitFor(() => expect(mockSave).toHaveBeenCalled());
    expect(readStoredDefaultFormat(ASSOCIATION)).toBeNull();
  });

  it('the format menu stores the new default and relabels the button', async () => {
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Changer de format d’export' }));
    fireEvent.click(screen.getAllByRole('menuitemradio')[1]);

    expect(readStoredDefaultFormat(ASSOCIATION)).toBe('p:p-morel');
    expect(screen.getByRole('button', { name: '⬇ Exporter pour Cabinet Morel' })).toBeInTheDocument();
  });

  it('opens « Tous les exports » from the banner', async () => {
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Tous les exports' }));
    expect(screen.getByRole('dialog', { name: 'Tous les exports' })).toBeInTheDocument();
  });
});
