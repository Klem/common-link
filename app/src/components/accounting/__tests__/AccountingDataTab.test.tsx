import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useState } from 'react';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { AccountingDataTab, type AccountingDataTabProps } from '../AccountingDataTab';
import { INITIAL_DATA_FILTERS, type AccountingDataFilters } from '@/hooks/accounting/useAccountingCardState';
import type { AccountingEntryDto } from '@/types/accounting';
import { useToastStore } from '@/stores/toastStore';
import fr from '../../../../messages/fr.json';
import en from '../../../../messages/en.json';

// Real messages, no next-intl mock: the labels below are the mock-up wording.

const { mockGetEntries, mockSaveProof } = vi.hoisted(() => ({
  mockGetEntries: vi.fn(),
  mockSaveProof: vi.fn(),
}));
vi.mock('@/lib/api/accounting', () => ({ getAccountingEntries: mockGetEntries, saveDownloadedFile: vi.fn() }));
vi.mock('@/lib/api/payment', () => ({ savePaymentProof: mockSaveProof, downloadPaymentProof: vi.fn() }));

const COUNTS = { ALL: 40, IN: 30, OUT: 10 };

const donation: AccountingEntryDto = {
  kind: 'DONATION',
  direction: 'IN',
  id: 'don-1',
  publicRef: 'ref-don-1',
  date: '2026-11-05',
  paymentDate: '2026-11-12',
  confirmedAt: '2026-11-05T09:00:00Z',
  label: 'Don',
  who: 'Marie Curie',
  receipt: '2026-0001',
  campaignId: 'c1',
  campaignName: 'Classe verte 2026',
  code: '7541',
  accountLabel: 'Dons manuels',
  category: 'Dons',
  amount: 1234.5,
  proof: null,
  isNew: true,
};

const expense: AccountingEntryDto = {
  ...donation,
  kind: 'PAYOUT',
  direction: 'OUT',
  id: 'pay-1',
  label: 'Location du car',
  who: 'Autocars Martin',
  receipt: null,
  code: '613',
  accountLabel: 'Locations',
  category: 'Location',
  amount: 450,
  isNew: false,
};

const expenseWithProof: AccountingEntryDto = {
  ...expense,
  id: 'pay-2',
  proof: { date: '2026-11-04', reference: 'FAC-2026-0187', fileName: 'facture.pdf', hasFile: true },
};

/** `n` filler rows. */
const rows = (from: number, n: number): AccountingEntryDto[] =>
  Array.from({ length: n }, (_, i) => ({ ...donation, id: `op-${from + i}`, isNew: false }));

type TabProps = Omit<AccountingDataTabProps, 'filters' | 'onFiltersChange'>;

const PROPS: TabProps = { campaignId: null, from: '2026-11-01', to: '2026-11-30', hasExports: true };

/** The tab with its filters held by a parent, as the card does. */
function Harness(props: TabProps) {
  const [filters, setFilters] = useState<AccountingDataFilters>(INITIAL_DATA_FILTERS);
  return <AccountingDataTab {...props} filters={filters} onFiltersChange={(p) => setFilters((f) => ({ ...f, ...p }))} />;
}

function renderTab(props: Partial<TabProps> = {}, locale: 'fr' | 'en' = 'fr') {
  const ui = (p: Partial<TabProps>) => (
    <NextIntlClientProvider locale={locale} messages={locale === 'fr' ? fr : en}>
      <Harness {...PROPS} {...p} />
    </NextIntlClientProvider>
  );
  const result = render(ui(props));
  return { ...result, rerenderTab: (p: Partial<TabProps>) => result.rerender(ui(p)) };
}

const lastQuery = () => mockGetEntries.mock.lastCall?.[0];
const spaces = (s: string | null | undefined) => (s ?? '').replace(/[  ]/g, ' ');
const bodyRows = () => screen.getAllByRole('row').slice(1);

beforeEach(() => {
  mockGetEntries.mockReset();
  mockSaveProof.mockReset();
  mockGetEntries.mockResolvedValue({ items: [donation, expense, expenseWithProof], total: 3, counts: COUNTS });
  useToastStore.setState({ toasts: [] });
});

describe('AccountingDataTab — table', () => {
  it('loads the first 15 rows of the window, newest first, and renders the mock-up row', async () => {
    const { container } = renderTab();

    await screen.findByText('Don · Marie Curie');
    expect(lastQuery()).toEqual({
      campaignId: null, from: '2026-11-01', to: '2026-11-30', type: 'ALL', q: '', sort: 'date', direction: 'desc',
      offset: 0, limit: 15,
    });
    expect(container.firstElementChild).toHaveClass('acx-fade');
    const table = screen.getByRole('table');
    expect(table).toHaveClass('cm-table');
    expect(table.parentElement).toHaveClass('overflow-x-auto', 'tw');
    expect(table.querySelector('caption')).toHaveClass('sr-only');
    expect(table.querySelector('caption')?.textContent).toBe('Recettes et dépenses');

    const [inRow, outRow] = bodyRows();
    expect(within(inRow).getByText('05/11/2026')).toHaveClass('pj-date');
    expect(within(inRow).getByText('Nouveau')).toHaveClass('chip', 'yellow', 'acx-chip-new');
    expect(within(inRow).getByText('Don · Marie Curie')).toHaveClass('pj-payee', 'acx-payee');
    expect(within(inRow).getByText('Classe verte 2026')).toHaveClass('acx-camp');
    expect(within(inRow).getByText('Dons')).toHaveClass('acx-cell-sm');
    const inAmount = inRow.querySelector('.pj-amount')!;
    expect(inAmount).toHaveClass('amount-teal');
    expect(spaces(inAmount.textContent)).toBe('+ 1 234,50 €');
    expect(inRow.querySelector('.acx-clip')).toBeNull();

    expect(within(outRow).queryByText('Nouveau')).toBeNull();
    expect(within(outRow).getByText('Location du car · Autocars Martin')).toBeInTheDocument();
    const outAmount = outRow.querySelector('.pj-amount')!;
    expect(outAmount).toHaveClass('amount-coral');
    expect(spaces(outAmount.textContent)).toBe('− 450,00 €');
  });

  it('hides the « Nouveau » chip before the first export (every operation is new then)', async () => {
    renderTab({ hasExports: false });

    await screen.findByText('Don · Marie Curie');
    expect(screen.queryByText('Nouveau')).toBeNull();
  });

  it('translates the donation label and the day in English, keeps the French amount', async () => {
    renderTab({}, 'en');

    await screen.findByText('Donation · Marie Curie');
    expect(screen.getAllByText('11/05/2026')[0]).toHaveClass('pj-date');
    expect(spaces(bodyRows()[0].querySelector('.pj-amount')?.textContent)).toBe('+ 1 234,50 €');
  });

  it('shows the pill counters from the server and filters on a pill', async () => {
    renderTab();
    await screen.findByText('Don · Marie Curie');

    expect(spaces(screen.getByRole('button', { name: /^Tout/ }).textContent)).toBe('Tout 40');
    expect(spaces(screen.getByRole('button', { name: /^Recettes/ }).textContent)).toBe('Recettes 30');
    const out = screen.getByRole('button', { name: /^Dépenses/ });
    expect(spaces(out.textContent)).toBe('Dépenses 10');

    fireEvent.click(out);
    expect(out).toHaveAttribute('aria-pressed', 'true');
    await waitFor(() => expect(lastQuery()).toMatchObject({ type: 'OUT', offset: 0, limit: 15 }));
  });

  it('shows « Aucune opération ne correspond. » when nothing matches', async () => {
    mockGetEntries.mockResolvedValue({ items: [], total: 0, counts: { ALL: 0, IN: 0, OUT: 0 } });
    renderTab();

    expect(await screen.findByText('Aucune opération ne correspond.')).toHaveClass('cm-table-empty-lg');
    expect(screen.queryByRole('button', { name: /Afficher plus/ })).toBeNull();
  });

  it('shows the load error and retries', async () => {
    mockGetEntries.mockRejectedValueOnce(new Error('down'));
    renderTab();

    const error = await screen.findByText(/Impossible de charger vos opérations\./);
    expect(error).toHaveClass('cm-table-error');
    fireEvent.click(screen.getByRole('button', { name: 'Réessayer' }));
    expect(await screen.findByText('Don · Marie Curie')).toBeInTheDocument();
  });
});

describe('AccountingDataTab — sort', () => {
  it('sorts server-side, first click in the column default direction, second click flips it', async () => {
    renderTab();
    await screen.findByText('Don · Marie Curie');
    const header = (name: string) => screen.getByRole('columnheader', { name: new RegExp(name) });

    expect(header('Date')).toHaveAttribute('aria-sort', 'descending');
    expect(header('Date').querySelector('.th-sort')).toHaveClass('active');
    expect(header('Date').querySelector('.th-sort-chev')).toHaveClass('desc');

    fireEvent.click(screen.getByRole('button', { name: 'Trier par Montant, ordre décroissant' }));
    await waitFor(() => expect(lastQuery()).toMatchObject({ sort: 'amount', direction: 'desc', offset: 0, limit: 15 }));
    expect(header('Montant')).toHaveAttribute('aria-sort', 'descending');
    expect(header('Date')).toHaveAttribute('aria-sort', 'none');

    fireEvent.click(screen.getByRole('button', { name: 'Trier par Montant, ordre croissant' }));
    await waitFor(() => expect(lastQuery()).toMatchObject({ sort: 'amount', direction: 'asc' }));

    fireEvent.click(screen.getByRole('button', { name: 'Trier par Opération, ordre croissant' }));
    await waitFor(() => expect(lastQuery()).toMatchObject({ sort: 'op', direction: 'asc' }));
    fireEvent.click(screen.getByRole('button', { name: 'Trier par Catégorie, ordre croissant' }));
    await waitFor(() => expect(lastQuery()).toMatchObject({ sort: 'type', direction: 'asc' }));
  });

  it('keeps the sort when the pill, the campaign or the window changes', async () => {
    const { rerenderTab } = renderTab();
    await screen.findByText('Don · Marie Curie');

    fireEvent.click(screen.getByRole('button', { name: 'Trier par Catégorie, ordre croissant' }));
    await waitFor(() => expect(lastQuery()).toMatchObject({ sort: 'type', direction: 'asc' }));

    fireEvent.click(screen.getByRole('button', { name: /^Recettes/ }));
    await waitFor(() => expect(lastQuery()).toMatchObject({ type: 'IN', sort: 'type', direction: 'asc' }));

    rerenderTab({ campaignId: 'c2', from: '2026-10-01', to: '2026-10-31' });
    await waitFor(() =>
      expect(lastQuery()).toMatchObject({
        campaignId: 'c2', from: '2026-10-01', to: '2026-10-31', type: 'IN', sort: 'type', direction: 'asc', offset: 0,
      }),
    );
    expect(screen.getByRole('columnheader', { name: /Catégorie/ })).toHaveAttribute('aria-sort', 'ascending');
  });
});

describe('AccountingDataTab — « Afficher plus » and search', () => {
  it('appends 20 rows from the rows shown, with the remaining count', async () => {
    mockGetEntries
      .mockResolvedValueOnce({ items: rows(0, 15), total: 40, counts: COUNTS })
      .mockResolvedValueOnce({ items: rows(15, 20), total: 40, counts: COUNTS });
    renderTab();

    const more = await screen.findByRole('button', { name: 'Afficher plus (25 restantes)' });
    expect(more.parentElement).toHaveClass('acx-more');
    expect(bodyRows()).toHaveLength(15);

    fireEvent.click(more);
    await waitFor(() => expect(bodyRows()).toHaveLength(35));
    expect(lastQuery()).toMatchObject({ offset: 15, limit: 20 });
    expect(screen.getByRole('button', { name: 'Afficher plus (5 restantes)' })).toBeInTheDocument();
  });

  it('caps the search input and sends the text once typing pauses', async () => {
    renderTab();
    await screen.findByText('Don · Marie Curie');
    const input = screen.getByRole('searchbox', { name: 'Rechercher une opération' });
    expect(input).toHaveAttribute('maxLength', '200');
    expect(input).toHaveAttribute('placeholder', 'Rechercher…');
    expect(input).toHaveClass('cm-fi', 'acx-search');
    const calls = mockGetEntries.mock.calls.length;

    fireEvent.change(input, { target: { value: 'lo' } });
    fireEvent.change(input, { target: { value: 'loyer' } });
    expect(mockGetEntries.mock.calls.length).toBe(calls);

    await waitFor(() => expect(lastQuery()).toMatchObject({ q: 'loyer', offset: 0, limit: 15 }));
    expect(mockGetEntries.mock.calls.length).toBe(calls + 1);
  });

  it('never sends more than 200 characters even if the input is filled programmatically', async () => {
    renderTab();
    await screen.findByText('Don · Marie Curie');

    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'x'.repeat(250) } });

    await waitFor(() => expect(lastQuery()?.q).toHaveLength(200));
  });
});

describe('AccountingDataTab — proof', () => {
  it('offers 📎 on expenses only: titled with the reference, « +📎 » when absent', async () => {
    renderTab();
    await screen.findByText('Don · Marie Curie');
    const [inRow, outRow, proofRow] = bodyRows();

    expect(inRow.querySelector('.acx-clip')).toBeNull();
    const add = within(outRow).getByRole('button', { name: 'Ajouter un justificatif (facultatif)' });
    expect(add).toHaveClass('acx-clip', 'add');
    expect(add.textContent).toBe('+📎');
    const has = within(proofRow).getByRole('button', { name: 'Justificatif FAC-2026-0187' });
    expect(has).toHaveClass('acx-clip', 'has');
    expect(has).toHaveAttribute('title', 'Justificatif FAC-2026-0187');
  });

  it('saves a proof from the dialog and patches the row in place, without reloading', async () => {
    renderTab();
    await screen.findByText('Don · Marie Curie');
    const proof = { date: null, reference: 'FAC-1', fileName: null, hasFile: false };
    mockSaveProof.mockResolvedValue({ id: 'pay-1', proof });
    const calls = mockGetEntries.mock.calls.length;

    fireEvent.click(screen.getByRole('button', { name: 'Ajouter un justificatif (facultatif)' }));
    const dialog = screen.getByRole('dialog', { name: 'Justificatif' });
    expect(spaces(within(dialog).getByText(/Location du car/).textContent))
      .toBe('Location du car · Autocars Martin · 450,00 € · 05/11/2026');
    fireEvent.change(within(dialog).getByPlaceholderText('ex. FAC-2026-0187'), { target: { value: 'FAC-1' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Enregistrer' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(mockSaveProof).toHaveBeenCalledWith('c1', 'pay-1', { date: '', reference: 'FAC-1', file: null });
    expect(within(bodyRows()[1]).getByRole('button', { name: 'Justificatif FAC-1' })).toBeInTheDocument();
    expect(mockGetEntries.mock.calls.length).toBe(calls);
    expect(useToastStore.getState().toasts).toEqual([
      expect.objectContaining({ type: 'success', messageKey: 'proofSaved' }),
    ]);
  });
});

describe('AccountingDataTab — refresh after an export', () => {
  it('reloads the first rows when the page bumps refreshKey, not on mount', async () => {
    const { rerenderTab } = renderTab({ refreshKey: 0 });
    await waitFor(() => expect(bodyRows()).toHaveLength(3));
    expect(mockGetEntries).toHaveBeenCalledTimes(1);

    mockGetEntries.mockResolvedValue({ items: [{ ...donation, isNew: false }], total: 1, counts: COUNTS });
    rerenderTab({ refreshKey: 1 });

    await waitFor(() => expect(bodyRows()).toHaveLength(1));
    expect(mockGetEntries).toHaveBeenCalledTimes(2);
    expect(lastQuery()).toMatchObject({ offset: 0, limit: 15 });
  });
});
