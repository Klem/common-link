import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { AccountingCard } from '../AccountingCard';
import type { AccountingResource } from '@/hooks/accounting/useAccountingResource';
import type { AccountingChartBarDto, AccountingSummaryDto } from '@/types/accounting';
import fr from '../../../../messages/fr.json';
import en from '../../../../messages/en.json';

// Real messages, no next-intl mock: the labels below are the mock-up wording.

const { mockGetChart, mockGetCampaigns, mockGetEntries } = vi.hoisted(() => ({
  mockGetChart: vi.fn(),
  mockGetCampaigns: vi.fn(),
  mockGetEntries: vi.fn(),
}));
vi.mock('@/lib/api/accounting', () => ({
  getAccountingChart: mockGetChart,
  getAccountingEntries: mockGetEntries,
  saveDownloadedFile: vi.fn(),
}));
vi.mock('@/lib/api/campaign', () => ({ getCampaigns: mockGetCampaigns, deleteCampaign: vi.fn() }));

const SUMMARY: AccountingSummaryDto = {
  newCount: 3,
  newIn: 2,
  newOut: 1,
  lastBaselineExport: null,
  hasExports: false,
  totalCount: 12,
  firstOperationDate: '2026-10-15',
  firstOperationDateByCampaign: {},
  basicomptaRowsPerFile: 898,
};

function summaryOf(over: Partial<AccountingResource<AccountingSummaryDto>> = {}): AccountingResource<AccountingSummaryDto> {
  return { data: SUMMARY, isLoading: false, error: null, refetch: vi.fn().mockResolvedValue(undefined), ...over };
}

/** Zero-filled daily bars of [from, to] with the given amounts per day. */
function dailyBars(from: string, to: string, amounts: Record<string, [number, number]> = {}): AccountingChartBarDto[] {
  const bars: AccountingChartBarDto[] = [];
  for (let d = new Date(`${from}T00:00:00Z`); d <= new Date(`${to}T00:00:00Z`); d = new Date(d.getTime() + 86_400_000)) {
    const day = d.toISOString().slice(0, 10);
    const [vIn, vOut] = amounts[day] ?? [0, 0];
    bars.push({ start: day, in: vIn, out: vOut });
  }
  return bars;
}

/** Chart API answering zero-filled bars for any window, with amounts on the given days. */
function chartAnswering(amounts: Record<string, [number, number]> = {}) {
  mockGetChart.mockImplementation(({ scale, from, to }: { scale: string; from: string; to: string }) => {
    if (scale === 'year') {
      const year = from.slice(0, 4);
      return Promise.resolve({
        bars: Array.from({ length: 12 }, (_, m) => {
          const start = `${year}-${String(m + 1).padStart(2, '0')}-01`;
          const [vIn, vOut] = amounts[start] ?? [0, 0];
          return { start, in: vIn, out: vOut };
        }),
      });
    }
    return Promise.resolve({ bars: dailyBars(from, to, amounts) });
  });
}

function renderCard(
  props: { summary?: AccountingResource<AccountingSummaryDto>; today?: string } = {},
  locale: 'fr' | 'en' = 'fr',
) {
  return render(
    <NextIntlClientProvider locale={locale} messages={locale === 'fr' ? fr : en}>
      <AccountingCard summary={props.summary ?? summaryOf()} today={'today' in props ? props.today : '2026-11-28'} />
    </NextIntlClientProvider>,
  );
}

/** Text of the window label between ‹ and ›. */
const navLabel = (container: HTMLElement) => container.querySelector('.acx-nav-l')?.textContent;
const spaces = (s: string | null | undefined) => (s ?? '').replace(/[  ]/g, ' ');
const reducedMotion = () => vi.stubGlobal('matchMedia', (q: string) => ({ matches: q.includes('reduce') }));

beforeEach(() => {
  mockGetChart.mockReset();
  mockGetCampaigns.mockReset();
  mockGetCampaigns.mockResolvedValue([
    { id: 'c1', name: 'Classe verte 2026' },
    { id: 'c2', name: 'Rénovation de la cour' },
  ]);
  chartAnswering({ '2026-11-03': [1200, 300], '2026-11-20': [0, 1500] });
  mockGetEntries.mockReset();
  mockGetEntries.mockResolvedValue({ items: [], total: 0, counts: { ALL: 0, IN: 0, OUT: 0 } });
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

describe('AccountingCard — header', () => {
  it('renders the title, the tabs (Graphique selected), the campaign and scale selects', async () => {
    reducedMotion();
    renderCard();

    expect(screen.getByRole('heading', { level: 3 })).toHaveTextContent('Recettes et dépenses');
    const chartTab = screen.getByRole('tab', { name: 'Graphique' });
    const dataTab = screen.getByRole('tab', { name: 'Données' });
    expect(chartTab).toHaveAttribute('aria-selected', 'true');
    expect(chartTab).toHaveAttribute('tabindex', '0');
    expect(dataTab).toHaveAttribute('aria-selected', 'false');
    expect(dataTab).toHaveAttribute('tabindex', '-1');
    expect(screen.getByRole('tabpanel')).toHaveAttribute('aria-labelledby', chartTab.id);

    const campaign = screen.getByRole('combobox', { name: 'Campagne' });
    await waitFor(() => expect(within(campaign).getAllByRole('option')).toHaveLength(3));
    expect(within(campaign).getAllByRole('option').map((o) => o.textContent)).toEqual([
      'Toutes les campagnes', 'Classe verte 2026', 'Rénovation de la cour',
    ]);
    const scale = screen.getByRole('combobox', { name: 'Échelle' });
    expect(scale).toHaveValue('month');
    expect(within(scale).getAllByRole('option').map((o) => o.textContent)).toEqual(['Semaine', 'Mois', 'Année']);
  });

  it('labels the window: month, week within a month, year', async () => {
    reducedMotion();
    const { container } = renderCard();
    expect(navLabel(container)).toBe('Novembre 2026');
    await waitFor(() => expect(mockGetChart).toHaveBeenCalledWith({
      campaignId: null, scale: 'month', from: '2026-11-01', to: '2026-11-30',
    }));

    fireEvent.change(screen.getByRole('combobox', { name: 'Échelle' }), { target: { value: 'week' } });
    expect(navLabel(container)).toBe('23 – 29 nov. 2026');
    await waitFor(() => expect(mockGetChart).toHaveBeenLastCalledWith({
      campaignId: null, scale: 'week', from: '2026-11-23', to: '2026-11-29',
    }));

    fireEvent.change(screen.getByRole('combobox', { name: 'Échelle' }), { target: { value: 'year' } });
    expect(navLabel(container)).toBe('2026');
    await waitFor(() => expect(mockGetChart).toHaveBeenLastCalledWith({
      campaignId: null, scale: 'year', from: '2026-01-01', to: '2026-12-31',
    }));
  });

  it('labels a week spanning two months with both months', () => {
    reducedMotion();
    const { container } = renderCard({ today: '2026-12-02' });
    fireEvent.change(screen.getByRole('combobox', { name: 'Échelle' }), { target: { value: 'week' } });
    expect(navLabel(container)).toBe('30 nov. – 6 déc. 2026');
  });

  it('labels the window in English', () => {
    reducedMotion();
    const { container } = renderCard({ today: '2026-12-02' }, 'en');
    expect(navLabel(container)).toBe('December 2026');
    fireEvent.change(screen.getByRole('combobox', { name: 'Scale' }), { target: { value: 'week' } });
    expect(navLabel(container)).toBe('30 Nov – 6 Dec 2026');
  });

  it('defaults to the Europe/Paris day of the current time', () => {
    reducedMotion();
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-11-30T23:30:00Z')); // 1 December, 00:30 in Paris
    const { container } = renderCard({ today: undefined });
    expect(navLabel(container)).toBe('Décembre 2026');
  });

  it('‹ goes back until the window reaches the oldest operation, › and « Ce mois-ci » come back', async () => {
    reducedMotion();
    const { container } = renderCard();
    const prev = screen.getByRole('button', { name: 'Période précédente' });
    const next = screen.getByRole('button', { name: 'Période suivante' });
    expect(prev).toBeEnabled();
    expect(next).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Ce mois-ci' })).not.toBeInTheDocument();

    fireEvent.click(prev);
    expect(navLabel(container)).toBe('Octobre 2026');
    // October starts before the oldest operation (15 October): no further back.
    expect(prev).toBeDisabled();
    expect(next).toBeEnabled();
    await waitFor(() => expect(mockGetChart).toHaveBeenLastCalledWith({
      campaignId: null, scale: 'month', from: '2026-10-01', to: '2026-10-31',
    }));

    fireEvent.click(screen.getByRole('button', { name: 'Ce mois-ci' }));
    expect(navLabel(container)).toBe('Novembre 2026');
    expect(next).toBeDisabled();

    fireEvent.click(prev);
    fireEvent.click(next);
    expect(navLabel(container)).toBe('Novembre 2026');
    expect(screen.queryByRole('button', { name: 'Ce mois-ci' })).not.toBeInTheDocument();
  });

  it('shows « Cette semaine » / « Cette année » when offset, and resets the offset on a scale change', () => {
    reducedMotion();
    const { container } = renderCard({ summary: summaryOf({ data: { ...SUMMARY, firstOperationDate: '2020-01-01' } }) });
    const scale = screen.getByRole('combobox', { name: 'Échelle' });
    fireEvent.change(scale, { target: { value: 'week' } });
    fireEvent.click(screen.getByRole('button', { name: 'Période précédente' }));
    expect(navLabel(container)).toBe('16 – 22 nov. 2026');
    expect(screen.getByRole('button', { name: 'Cette semaine' })).toBeInTheDocument();

    fireEvent.change(scale, { target: { value: 'year' } });
    expect(navLabel(container)).toBe('2026');
    fireEvent.click(screen.getByRole('button', { name: 'Période précédente' }));
    expect(navLabel(container)).toBe('2025');
    expect(screen.getByRole('button', { name: 'Cette année' })).toBeInTheDocument();
  });

  it('disables ‹ when the association has no operation date', () => {
    reducedMotion();
    renderCard({ summary: summaryOf({ data: { ...SUMMARY, firstOperationDate: null } }) });
    expect(screen.getByRole('button', { name: 'Période précédente' })).toBeDisabled();
  });

  it('bounds ‹ by the selected campaign\'s oldest operation, not the association\'s', async () => {
    reducedMotion();
    renderCard({
      summary: summaryOf({ data: { ...SUMMARY, firstOperationDate: '2026-10-15', firstOperationDateByCampaign: { c1: '2026-11-03' } } }),
    });
    const prev = screen.getByRole('button', { name: 'Période précédente' });
    // Every campaign: November starts after 15 October.
    expect(prev).toBeEnabled();

    const campaign = screen.getByRole('combobox', { name: 'Campagne' });
    await waitFor(() => expect(within(campaign).getAllByRole('option')).toHaveLength(3));
    // c1 starts on 3 November: November is its first window.
    fireEvent.change(campaign, { target: { value: 'c1' } });
    expect(prev).toBeDisabled();
    // c2 has no operation at all.
    fireEvent.change(campaign, { target: { value: 'c2' } });
    expect(prev).toBeDisabled();
    fireEvent.change(campaign, { target: { value: '' } });
    expect(prev).toBeEnabled();
  });

  it('keeps the offset when the campaign changes and sends its id', async () => {
    reducedMotion();
    const { container } = renderCard();
    fireEvent.click(screen.getByRole('button', { name: 'Période précédente' }));
    const campaign = screen.getByRole('combobox', { name: 'Campagne' });
    await waitFor(() => expect(within(campaign).getAllByRole('option')).toHaveLength(3));
    fireEvent.change(campaign, { target: { value: 'c2' } });
    expect(navLabel(container)).toBe('Octobre 2026');
    await waitFor(() => expect(mockGetChart).toHaveBeenLastCalledWith({
      campaignId: 'c2', scale: 'month', from: '2026-10-01', to: '2026-10-31',
    }));
    fireEvent.change(campaign, { target: { value: '' } });
    await waitFor(() => expect(mockGetChart).toHaveBeenLastCalledWith({
      campaignId: null, scale: 'month', from: '2026-10-01', to: '2026-10-31',
    }));
  });

  it('loads the Données tab on the card campaign and window, and follows ‹ and the campaign select', async () => {
    renderCard();
    fireEvent.click(screen.getByRole('tab', { name: 'Données' }));

    expect(await screen.findByText('Aucune opération ne correspond.')).toBeInTheDocument();
    expect(mockGetEntries).toHaveBeenLastCalledWith(
      expect.objectContaining({ campaignId: null, from: '2026-11-01', to: '2026-11-30', offset: 0, limit: 15 }),
    );
    expect(screen.getByRole('tabpanel').firstElementChild).toHaveClass('acx-fade');

    fireEvent.click(screen.getByRole('button', { name: 'Période précédente' }));
    await waitFor(() =>
      expect(mockGetEntries).toHaveBeenLastCalledWith(expect.objectContaining({ from: '2026-10-01', to: '2026-10-31' })),
    );
    await waitFor(() => expect(screen.getByRole('option', { name: 'Classe verte 2026' })).toBeInTheDocument());
    fireEvent.change(screen.getByRole('combobox', { name: 'Campagne' }), { target: { value: 'c1' } });
    await waitFor(() =>
      expect(mockGetEntries).toHaveBeenLastCalledWith(
        expect.objectContaining({ campaignId: 'c1', from: '2026-10-01', to: '2026-10-31' }),
      ),
    );
  });

  it('keeps the Données pill, search and sort after a Graphique → Données round trip (mock-up)', async () => {
    reducedMotion();
    renderCard();
    fireEvent.click(screen.getByRole('tab', { name: 'Données' }));
    await screen.findByText('Aucune opération ne correspond.');

    fireEvent.click(screen.getByRole('button', { name: /^Dépenses/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Trier par Montant, ordre décroissant' }));
    fireEvent.change(screen.getByRole('searchbox', { name: 'Rechercher une opération' }), { target: { value: 'loyer' } });
    await waitFor(() =>
      expect(mockGetEntries).toHaveBeenLastCalledWith(
        expect.objectContaining({ type: 'OUT', q: 'loyer', sort: 'amount', direction: 'desc' }),
      ),
    );

    fireEvent.click(screen.getByRole('tab', { name: 'Graphique' }));
    expect(screen.queryByRole('searchbox')).not.toBeInTheDocument();
    const callsBefore = mockGetEntries.mock.calls.length;
    fireEvent.click(screen.getByRole('tab', { name: 'Données' }));

    expect(screen.getByRole('searchbox', { name: 'Rechercher une opération' })).toHaveValue('loyer');
    expect(screen.getByRole('button', { name: /^Dépenses/ })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('columnheader', { name: /Montant/ })).toHaveAttribute('aria-sort', 'descending');
    // The remount loads once, already with every kept filter (no first request with an empty search).
    await waitFor(() => expect(mockGetEntries.mock.calls.length).toBe(callsBefore + 1));
    expect(mockGetEntries.mock.calls[callsBefore][0]).toMatchObject({ type: 'OUT', q: 'loyer', sort: 'amount', direction: 'desc' });
    await new Promise((r) => setTimeout(r, 400));
    expect(mockGetEntries.mock.calls.length).toBe(callsBefore + 1);
  });

  it('switches tabs by click, by arrow keys and from the hint link', async () => {
    reducedMotion();
    const { container } = renderCard();
    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());
    const chartTab = screen.getByRole('tab', { name: 'Graphique' });
    const dataTab = screen.getByRole('tab', { name: 'Données' });

    fireEvent.keyDown(chartTab, { key: 'ArrowRight' });
    expect(dataTab).toHaveAttribute('aria-selected', 'true');
    expect(dataTab).toHaveFocus();
    expect(screen.getByRole('tabpanel')).toHaveAttribute('aria-labelledby', dataTab.id);
    expect(container.querySelector('svg.acx-chart')).not.toBeInTheDocument();

    fireEvent.keyDown(dataTab, { key: 'ArrowRight' }); // wraps around
    expect(chartTab).toHaveAttribute('aria-selected', 'true');
    expect(chartTab).toHaveFocus();
    fireEvent.keyDown(chartTab, { key: 'End' });
    expect(dataTab).toHaveAttribute('aria-selected', 'true');
    fireEvent.keyDown(dataTab, { key: 'Home' });
    expect(chartTab).toHaveAttribute('aria-selected', 'true');

    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());
    fireEvent.click(screen.getByRole('button', { name: 'Données' }));
    expect(dataTab).toHaveAttribute('aria-selected', 'true');
    fireEvent.click(chartTab);
    expect(chartTab).toHaveAttribute('aria-selected', 'true');
  });
});

describe('AccountingCard — card states', () => {
  it('shows skeletons while the summary loads', () => {
    renderCard({ summary: summaryOf({ data: null, isLoading: true }) });
    const loading = screen.getByTestId('accounting-card-loading');
    expect(loading.querySelectorAll('.acx-skel')).toHaveLength(2);
    expect(mockGetChart).not.toHaveBeenCalled();
  });

  it('shows the error and retries the summary', () => {
    const summary = summaryOf({ data: null, error: 'common.errors.serverError' });
    renderCard({ summary });
    expect(screen.getByText(/Impossible de charger vos opérations\./)).toHaveClass('cm-table-error');
    fireEvent.click(screen.getByRole('button', { name: 'Réessayer' }));
    expect(summary.refetch).toHaveBeenCalledTimes(1);
  });

  it('shows 🌱 when the association has no operation at all', () => {
    renderCard({ summary: summaryOf({ data: { ...SUMMARY, totalCount: 0, firstOperationDate: null } }) });
    expect(screen.getByText('Pas encore d’opération')).toBeInTheDocument();
    expect(screen.getByText(/Dès votre premier don reçu ou paiement réglé, vous le verrez ici\./)).toBeInTheDocument();
    expect(screen.getByText('🌱')).toBeInTheDocument();
    expect(mockGetChart).not.toHaveBeenCalled();
  });
});

describe('AccountingCard — chart', () => {
  it('shows skeletons until the first bars arrive', async () => {
    mockGetChart.mockReturnValue(new Promise(() => {}));
    renderCard();
    expect(screen.getByTestId('accounting-chart-loading').querySelectorAll('.acx-skel')).toHaveLength(2);
  });

  it('shows the chart error and retries', async () => {
    reducedMotion();
    mockGetChart.mockRejectedValueOnce(new Error('boom'));
    const { container } = renderCard();
    const retry = await screen.findByRole('button', { name: 'Réessayer' });
    expect(screen.getByText(/Impossible de charger vos opérations\./)).toHaveClass('cm-table-error');
    fireEvent.click(retry);
    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());
    expect(mockGetChart).toHaveBeenCalledTimes(2);
  });

  it('shows 📭 on an empty period, with the hint depending on scale and offset', async () => {
    reducedMotion();
    chartAnswering({});
    renderCard({ summary: summaryOf({ data: { ...SUMMARY, firstOperationDate: '2024-03-01' } }) });
    expect(await screen.findByText('Aucune opération sur cette période')).toBeInTheDocument();
    expect(screen.getByText(/Essayez une échelle plus large ou une autre période\./)).toBeInTheDocument();

    fireEvent.change(screen.getByRole('combobox', { name: 'Échelle' }), { target: { value: 'year' } });
    expect(await screen.findByText(/Changez de campagne ou de période\./)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Période précédente' }));
    expect(await screen.findByText(/Essayez une échelle plus large ou une autre période\./)).toBeInTheDocument();
  });

  it('draws the totals, the balance, round graduations, one bar pair per day with titles', async () => {
    reducedMotion();
    const { container } = renderCard();
    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());

    expect(spaces(screen.getByTestId('accounting-total-in').textContent)).toBe('1 200 €');
    expect(spaces(screen.getByTestId('accounting-total-out').textContent)).toBe('1 800 €');
    const balance = screen.getByTestId('accounting-balance');
    expect(spaces(balance.textContent)).toBe('− 600 €');
    expect(balance).toHaveClass('acx-total-v', 'acx-total-neg');

    const svg = container.querySelector('svg.acx-chart')!;
    expect(svg).toHaveAttribute('viewBox', '0 0 720 230');
    expect(svg).toHaveAttribute('aria-label', 'Recettes et dépenses, par jour');
    // Highest bar 1 500 € → 4 × 500.
    const ticks = Array.from(svg.querySelectorAll('text.axis[text-anchor="end"]')).map((t) => spaces(t.textContent));
    expect(ticks).toEqual(['0', '500', '1 k', '1,5 k', '2 k']);

    const ins = svg.querySelectorAll('rect.b-in');
    const outs = svg.querySelectorAll('rect.b-out');
    expect(ins).toHaveLength(30);
    expect(outs).toHaveLength(30);
    // 1 200 € on a 2 000 € axis of 194 px.
    expect(Number(ins[2].getAttribute('height'))).toBeCloseTo((194 * 1200) / 2000);
    expect(Number(outs[19].getAttribute('height'))).toBeCloseTo((194 * 1500) / 2000);
    expect(Number(ins[0].getAttribute('height'))).toBe(0);
    expect(spaces(ins[2].querySelector('title')?.textContent)).toBe('mar. 3 nov. — recettes : 1 200,00 €');
    expect(spaces(outs[19].querySelector('title')?.textContent)).toBe('ven. 20 nov. — dépenses : 1 500,00 €');

    const xLabels = Array.from(svg.querySelectorAll('text.axis[text-anchor="middle"]'));
    expect(xLabels[0]).toHaveTextContent('1');
    expect(xLabels[1]).toHaveAttribute('visibility', 'hidden'); // 30 bars: one label out of two
    expect(xLabels[29]).not.toHaveAttribute('visibility');
    expect(xLabels[27]).not.toHaveClass('future'); // 28 November = today
    expect(xLabels[28]).toHaveClass('future');

    expect(screen.getByText(/Survolez une barre pour le montant exact/)).toHaveClass('acx-chart-hint');
  });

  it('keeps French amounts in English (totals, graduations, bar titles), only the day labels are translated', async () => {
    reducedMotion();
    const { container } = renderCard({}, 'en');
    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());

    expect(spaces(screen.getByTestId('accounting-total-in').textContent)).toBe('1 200 €');
    expect(spaces(screen.getByTestId('accounting-balance').textContent)).toBe('− 600 €');
    const svg = container.querySelector('svg.acx-chart')!;
    const ticks = Array.from(svg.querySelectorAll('text.axis[text-anchor="end"]')).map((t) => spaces(t.textContent));
    expect(ticks).toEqual(['0', '500', '1 k', '1,5 k', '2 k']);
    const title = spaces(svg.querySelectorAll('rect.b-in')[2].querySelector('title')?.textContent);
    expect(title).toMatch(/receipts: 1 200,00 €$/);
    expect(title).toMatch(/^Tue/);
  });

  it('shows a positive balance in teal with a + sign, and year bars per month', async () => {
    reducedMotion();
    chartAnswering({ '2026-03-01': [500, 100] });
    const { container } = renderCard();
    fireEvent.change(screen.getByRole('combobox', { name: 'Échelle' }), { target: { value: 'year' } });
    await waitFor(() => expect(container.querySelectorAll('rect.b-in')).toHaveLength(12));
    const balance = screen.getByTestId('accounting-balance');
    expect(spaces(balance.textContent)).toBe('+ 400 €');
    expect(balance).toHaveClass('acx-total-pos');
    expect(container.querySelector('svg.acx-chart')).toHaveAttribute('aria-label', 'Recettes et dépenses, par mois');
    expect(spaces(container.querySelectorAll('rect.b-in')[2].querySelector('title')?.textContent))
      .toBe('mars 2026 — recettes : 500,00 €');
  });
});

describe('AccountingCard — animation', () => {
  it('does not call requestAnimationFrame under prefers-reduced-motion', async () => {
    reducedMotion();
    const raf = vi.fn(() => 1);
    vi.stubGlobal('requestAnimationFrame', raf);
    const { container } = renderCard();
    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());
    fireEvent.click(screen.getByRole('button', { name: 'Période précédente' }));
    await waitFor(() => expect(mockGetChart).toHaveBeenCalledTimes(2));
    expect(raf).not.toHaveBeenCalled();
  });

  it('rises from 0 frame by frame and lands on the target', async () => {
    const callbacks: FrameRequestCallback[] = [];
    vi.stubGlobal('requestAnimationFrame', vi.fn((cb: FrameRequestCallback) => callbacks.push(cb)));
    vi.stubGlobal('cancelAnimationFrame', vi.fn());
    const { container } = renderCard();
    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());

    const height = () => Number(container.querySelectorAll('rect.b-in')[2].getAttribute('height'));
    expect(height()).toBe(0);
    expect(spaces(screen.getByTestId('accounting-total-in').textContent)).toBe('0 €');

    const start = performance.now();
    act(() => callbacks[callbacks.length - 1](start + 300));
    expect(height()).toBeGreaterThan(0);
    expect(height()).toBeLessThan((194 * 1200) / 2000);

    act(() => callbacks[callbacks.length - 1](start + 10_000));
    expect(height()).toBeCloseTo((194 * 1200) / 2000);
    expect(spaces(screen.getByTestId('accounting-total-in').textContent)).toBe('1 200 €');
  });

  it('redraws the bars from 0 on a tab return, without a new request nor a skeleton', async () => {
    const raf = vi.fn(() => 3);
    vi.stubGlobal('requestAnimationFrame', raf);
    vi.stubGlobal('cancelAnimationFrame', vi.fn());
    const { container } = renderCard();
    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());
    expect(mockGetChart).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('tab', { name: 'Données' }));
    raf.mockClear();
    fireEvent.click(screen.getByRole('tab', { name: 'Graphique' }));

    expect(screen.queryByTestId('accounting-chart-loading')).not.toBeInTheDocument();
    expect(Number(container.querySelectorAll('rect.b-in')[2].getAttribute('height'))).toBe(0);
    expect(raf).toHaveBeenCalled();
    expect(mockGetChart).toHaveBeenCalledTimes(1);
  });

  it('cancels the pending frame on unmount', async () => {
    const raf = vi.fn(() => 42);
    const cancel = vi.fn();
    vi.stubGlobal('requestAnimationFrame', raf);
    vi.stubGlobal('cancelAnimationFrame', cancel);
    const { container, unmount } = renderCard();
    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());
    expect(raf).toHaveBeenCalled();
    unmount();
    expect(cancel).toHaveBeenCalledWith(42);
  });

  it('cancels the pending frame when leaving the Graphique tab', async () => {
    vi.stubGlobal('requestAnimationFrame', vi.fn(() => 7));
    const cancel = vi.fn();
    vi.stubGlobal('cancelAnimationFrame', cancel);
    const { container } = renderCard();
    await waitFor(() => expect(container.querySelector('svg.acx-chart')).toBeInTheDocument());
    fireEvent.click(screen.getByRole('tab', { name: 'Données' }));
    expect(cancel).toHaveBeenCalledWith(7);
  });
});
