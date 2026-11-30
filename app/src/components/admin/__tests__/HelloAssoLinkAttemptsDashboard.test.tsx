import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import HelloAssoLinkAttemptsDashboard from '../HelloAssoLinkAttemptsDashboard';
import { getHelloAssoLinkAttemptStats, listHelloAssoLinkAttempts } from '@/lib/api/admin';
import { HelloAssoLinkAttemptSort, HelloAssoLinkOutcome, type HelloAssoLinkAttemptStats } from '@/types/admin';

vi.mock('next-intl', () => ({
  useTranslations: () => (key: string, values?: Record<string, unknown>) =>
    values ? `${key} ${JSON.stringify(values)}` : key,
  useLocale: () => 'fr',
}));

vi.mock('@/lib/api/admin', () => ({
  getHelloAssoLinkAttemptStats: vi.fn(),
  listHelloAssoLinkAttempts: vi.fn(),
}));

const stats: HelloAssoLinkAttemptStats = {
  from: '2026-10-27T00:00:00Z',
  to: '2026-11-26T00:00:00Z',
  total: 4,
  associations: 2,
  byOutcome: Object.values(HelloAssoLinkOutcome).map((outcome) => ({
    outcome,
    count: outcome === HelloAssoLinkOutcome.MATCHED ? 1 : outcome === HelloAssoLinkOutcome.NAME_MISMATCH ? 3 : 0,
  })),
};

const row = {
  id: 'a1',
  attemptedAt: '2026-11-25T15:04:00Z',
  associationId: 'asso-1',
  associationName: 'FOOTBALL CLUB DE MOUGINS',
  outcome: HelloAssoLinkOutcome.NAME_MISMATCH,
  clientIdMasked: '4cde…5647',
  organizationsCount: 1,
  organizationSlug: 'fc-mougins',
  organizationName: 'FC Mougins',
  organizationType: 'Association1901',
  organizationRna: null,
  associationRna: 'W061006975',
};

beforeEach(() => {
  vi.mocked(getHelloAssoLinkAttemptStats).mockReset().mockResolvedValue(stats);
  vi.mocked(listHelloAssoLinkAttempts)
    .mockReset()
    .mockResolvedValue({ content: [row], page: 0, size: 20, totalElements: 1, totalPages: 1 });
});

describe('HelloAssoLinkAttemptsDashboard', () => {
  it('shows the KPIs, success rate included', async () => {
    render(<HelloAssoLinkAttemptsDashboard />);

    expect(await screen.findByTestId('kpi-total')).toHaveTextContent('4');
    expect(screen.getByTestId('kpi-associations')).toHaveTextContent('2');
    expect(screen.getByTestId('kpi-success')).toHaveTextContent('percent {"value":25}');
  });

  it('draws only the outcomes that have attempts, and lists every outcome in the table', async () => {
    render(<HelloAssoLinkAttemptsDashboard />);

    expect(await screen.findByTestId('donut-NAME_MISMATCH')).toBeInTheDocument();
    expect(screen.getByTestId('donut-MATCHED')).toBeInTheDocument();
    expect(screen.queryByTestId('donut-RNA_MISMATCH')).not.toBeInTheDocument();
    Object.values(HelloAssoLinkOutcome).forEach((o) => {
      expect(screen.getByRole('button', { name: `outcome.${o}` })).toBeInTheDocument();
    });
  });

  it('lists the attempts with both RNAs, HelloAsso missing one shown as not provided', async () => {
    render(<HelloAssoLinkAttemptsDashboard />);

    const cell = await screen.findByText('FOOTBALL CLUB DE MOUGINS');
    const tr = cell.closest('tr')!;
    expect(within(tr).getByText('W061006975')).toBeInTheDocument();
    expect(within(tr).getByText('list.missingRna')).toBeInTheDocument();
    expect(within(tr).getByText(/Association1901/)).toBeInTheDocument();
  });

  it('filters the list by the outcome clicked in the legend, and clears it', async () => {
    render(<HelloAssoLinkAttemptsDashboard />);
    fireEvent.click(await screen.findByRole('button', { name: 'outcome.NAME_MISMATCH' }));

    await waitFor(() =>
      expect(listHelloAssoLinkAttempts).toHaveBeenLastCalledWith(
        expect.objectContaining({ outcome: HelloAssoLinkOutcome.NAME_MISMATCH, page: 0 }),
      ),
    );
    fireEvent.click(screen.getByRole('button', { name: /list.clearFilter/ }));
    await waitFor(() =>
      expect(listHelloAssoLinkAttempts).toHaveBeenLastCalledWith(expect.objectContaining({ outcome: null })),
    );
  });

  it('loads the attempts with no sort (server default, newest first) until a column is chosen', async () => {
    render(<HelloAssoLinkAttemptsDashboard />);
    await screen.findByText('FOOTBALL CLUB DE MOUGINS');

    const firstCall = vi.mocked(listHelloAssoLinkAttempts).mock.calls[0][0];
    expect(firstCall).not.toHaveProperty('sort');
    expect(firstCall).not.toHaveProperty('direction');
  });

  it('sorts the attempts server-side: header click sends sort + direction and goes back to page 0', async () => {
    vi.mocked(listHelloAssoLinkAttempts).mockResolvedValue({
      content: [row], page: 0, size: 20, totalElements: 41, totalPages: 3,
    });
    render(<HelloAssoLinkAttemptsDashboard />);
    await screen.findByText('FOOTBALL CLUB DE MOUGINS');
    fireEvent.click(screen.getByRole('button', { name: 'list.next' }));
    await waitFor(() =>
      expect(listHelloAssoLinkAttempts).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1 })),
    );

    const header = screen.getByRole('button', { name: /col\.organizationRna/ });
    fireEvent.click(header);
    await waitFor(() =>
      expect(listHelloAssoLinkAttempts).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort: HelloAssoLinkAttemptSort.ORGANIZATION_RNA, direction: 'asc', page: 0 }),
      ),
    );

    fireEvent.click(screen.getByRole('button', { name: /col\.organizationRna/ }));
    await waitFor(() =>
      expect(listHelloAssoLinkAttempts).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort: HelloAssoLinkAttemptSort.ORGANIZATION_RNA, direction: 'desc', page: 0 }),
      ),
    );
  });

  it('renders the attempts in the order received from the server (no client re-sort)', async () => {
    vi.mocked(listHelloAssoLinkAttempts).mockResolvedValue({
      content: [
        { ...row, id: 'z', associationName: 'ZETA' },
        { ...row, id: 'a', associationName: 'ALPHA' },
      ],
      page: 0, size: 20, totalElements: 2, totalPages: 1,
    });
    render(<HelloAssoLinkAttemptsDashboard />);
    await screen.findByText('ZETA');

    fireEvent.click(screen.getByRole('button', { name: /col\.association"/ }));
    await waitFor(() =>
      expect(listHelloAssoLinkAttempts).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort: HelloAssoLinkAttemptSort.ASSOCIATION, direction: 'asc' }),
      ),
    );
    const names = screen.getAllByText(/^(ZETA|ALPHA)$/).map((el) => el.textContent);
    expect(names).toEqual(['ZETA', 'ALPHA']);
  });

  it('first click on « Date » sorts newest first, and the header exposes aria-sort', async () => {
    render(<HelloAssoLinkAttemptsDashboard />);
    await screen.findByText('FOOTBALL CLUB DE MOUGINS');
    const dateButton = screen.getByRole('button', { name: /col\.date/ });
    expect(dateButton).toHaveAccessibleName(/^sortDescendingAria/);
    expect(dateButton.closest('th')).toHaveAttribute('aria-sort', 'none');

    fireEvent.click(dateButton);
    await waitFor(() =>
      expect(listHelloAssoLinkAttempts).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort: HelloAssoLinkAttemptSort.DATE, direction: 'desc', page: 0 }),
      ),
    );
    await waitFor(() =>
      expect(screen.getByRole('button', { name: /col\.date/ }).closest('th')).toHaveAttribute('aria-sort', 'descending'),
    );
    // Every sortable header of both tables carries aria-sort (2 outcome-table + 6 attempts-table columns).
    const sortable = document.querySelectorAll('th[aria-sort]');
    expect(sortable).toHaveLength(8);
  });

  it('outcome table: first click on « count » puts the largest first', async () => {
    render(<HelloAssoLinkAttemptsDashboard />);
    await screen.findByTestId('kpi-total');
    const countButton = screen.getByRole('button', { name: /col\.count/ });
    fireEvent.click(countButton);

    const th = screen.getByRole('button', { name: /col\.count/ }).closest('th')!;
    expect(th).toHaveAttribute('aria-sort', 'descending');
    const firstRow = th.closest('table')!.querySelectorAll('tbody tr')[0];
    expect(firstRow).toHaveTextContent(`outcome.${HelloAssoLinkOutcome.NAME_MISMATCH}`);
  });

  it('reloads both endpoints over 7 days when that period is chosen', async () => {
    render(<HelloAssoLinkAttemptsDashboard />);
    await screen.findByTestId('kpi-total');
    fireEvent.click(screen.getByRole('button', { name: 'period {"days":7}' }));

    await waitFor(() => expect(getHelloAssoLinkAttemptStats).toHaveBeenCalledTimes(2));
    const { from, to } = vi.mocked(getHelloAssoLinkAttemptStats).mock.calls[1][0];
    expect(Date.parse(to) - Date.parse(from)).toBe(7 * 24 * 60 * 60 * 1000);
  });

  it('shows the empty state when the period has no attempt', async () => {
    vi.mocked(getHelloAssoLinkAttemptStats).mockResolvedValue({
      ...stats,
      total: 0,
      associations: 0,
      byOutcome: stats.byOutcome.map((c) => ({ ...c, count: 0 })),
    });
    render(<HelloAssoLinkAttemptsDashboard />);

    expect(await screen.findByText('empty')).toBeInTheDocument();
    expect(screen.getByTestId('kpi-success')).toHaveTextContent('none');
  });

  it('reports a loading failure', async () => {
    vi.mocked(getHelloAssoLinkAttemptStats).mockRejectedValue(new Error('down'));
    render(<HelloAssoLinkAttemptsDashboard />);

    expect(await screen.findByRole('alert')).toHaveTextContent('error');
  });
});
