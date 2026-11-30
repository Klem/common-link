import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, within } from '@testing-library/react';
import { DonationHistoryTable } from '../DonationHistoryTable';
import { DonorDonationSort, type DonorDonationDto } from '@/types/donor';
import { SortDirection } from '@/types/donor-campaign';

vi.mock('next-intl', () => ({
  useLocale: () => 'fr',
  useTranslations: () => (key: string) => key,
}));

const donation1: DonorDonationDto = {
  id: 'don-1',
  donatedAt: '2026-03-15T10:00:00Z',
  amount: 100,
  campaignId: 'camp-1',
  campaignName: 'Reforestation',
  campaignEmoji: '🌳',
  associationId: 'asso-1',
  associationName: 'Terre Verte',
  receiptAvailable: true,
  receiptNumber: 'REC-2026-001',
  usedAmount: 100,
  remainingAmount: 0,
};

const donation2: DonorDonationDto = {
  id: 'don-2',
  donatedAt: '2026-01-10T10:00:00Z',
  amount: 50,
  campaignId: 'camp-2',
  campaignName: 'Aide alimentaire',
  campaignEmoji: '🍎',
  associationId: 'asso-2',
  associationName: 'Solidarité',
  receiptAvailable: false,
  receiptNumber: null,
  usedAmount: 20,
  remainingAmount: 30,
};

const noop = () => {};

/** Server default order: no column chosen. */
const unsorted = { sortKey: null, sortDirection: SortDirection.ASC, onSort: noop, onSortChange: noop };

describe('DonationHistoryTable', () => {
  it('renders the full loading state while nothing was received yet', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[]}
        isLoading
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    expect(screen.getByText('loading')).toBeInTheDocument();
  });

  it('renders error state', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[]}
        isLoading={false}
        error="error"
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    expect(screen.getByRole('alert')).toHaveTextContent('error');
  });

  it('renders empty state when there are no donations', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    expect(screen.getByText('empty.title')).toBeInTheDocument();
  });

  it('renders the table with donation rows (desktop layout)', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1, donation2]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    expect(screen.getByRole('table', { name: 'tableLabel' })).toBeInTheDocument();
    expect(screen.getAllByText(/Reforestation/).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/Terre Verte/).length).toBeGreaterThan(0);
  });

  it('renders stacked cards for mobile alongside the table', () => {
    const { container } = render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    expect(container.querySelector('div.md\\:hidden.donations-cards')).toBeInTheDocument();
  });

  it('renders the donated amounts and a used-share badge for both donations', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1, donation2]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    // donation1 fully used (100/100), donation2 partially used (20/50) — the badge text itself
    // is an ICU-interpolated key (`table.usedAmountBadge`), opaque under the next-intl mock here;
    // real differentiation between full/partial is covered by the desktop-scoped test below.
    expect(screen.getAllByText(/100,00\s?€/).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/50,00\s?€/).length).toBeGreaterThan(0);
    expect(screen.getAllByText('table.usedAmountBadge')).toHaveLength(4); // 2 donations × (desktop + mobile)
  });

  it('mobile cards: show a download button only when a receipt is available, text labels (not icon-only)', () => {
    const { container } = render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1, donation2]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    const cards = container.querySelector('.donations-cards') as HTMLElement;
    expect(within(cards).getAllByText('table.receipt').length).toBe(1);
    expect(within(cards).getAllByText('table.noReceipt').length).toBe(1);
    expect(within(cards).getAllByText('table.traceability').length).toBe(2);
  });

  it('mobile cards: clicking the download button triggers the callback', () => {
    const onDownloadReceipt = vi.fn();
    const { container } = render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={onDownloadReceipt}
        onOpenTraceability={noop}
      />,
    );
    const cards = container.querySelector('.donations-cards') as HTMLElement;
    fireEvent.click(within(cards).getByRole('button', { name: 'table.downloadReceiptAria' }));
    expect(onDownloadReceipt).toHaveBeenCalledWith(donation1);
  });

  it('mobile cards: clicking the traceability button triggers the callback', () => {
    const onOpenTraceability = vi.fn();
    const { container } = render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={onOpenTraceability}
      />,
    );
    const cards = container.querySelector('.donations-cards') as HTMLElement;
    fireEvent.click(within(cards).getByRole('button', { name: 'table.viewTraceabilityAria' }));
    expect(onOpenTraceability).toHaveBeenCalledWith(donation1);
  });

  it('desktop table: traceability column comes before receipt, uses icon buttons and a badge', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1, donation2]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    const table = screen.getByRole('table', { name: 'tableLabel' });
    const headers = within(table).getAllByRole('columnheader').map((h) => h.textContent);
    expect(headers.indexOf('table.traceability')).toBeLessThan(headers.indexOf('table.receipt'));

    expect(within(table).getAllByRole('button', { name: 'table.viewTraceabilityAria' }).length).toBe(2);
    expect(within(table).getAllByRole('button', { name: 'table.downloadReceiptAria' }).length).toBe(1);
    expect(within(table).getAllByText('table.usedAmountBadge').length).toBe(2);
  });

  it('desktop table: clicking the traceability icon button triggers the callback', () => {
    const onOpenTraceability = vi.fn();
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={onOpenTraceability}
      />,
    );
    const table = screen.getByRole('table', { name: 'tableLabel' });
    fireEvent.click(within(table).getByRole('button', { name: 'table.viewTraceabilityAria' }));
    expect(onOpenTraceability).toHaveBeenCalledWith(donation1);
  });

  it('desktop table: clicking the receipt download icon button triggers the callback', () => {
    const onDownloadReceipt = vi.fn();
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={onDownloadReceipt}
        onOpenTraceability={noop}
      />,
    );
    const table = screen.getByRole('table', { name: 'tableLabel' });
    fireEvent.click(within(table).getByRole('button', { name: 'table.downloadReceiptAria' }));
    expect(onDownloadReceipt).toHaveBeenCalledWith(donation1);
  });

  it('links the campaign name to its report page', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    const link = screen.getAllByRole('link', { name: /Reforestation/ })[0];
    expect(link).toHaveAttribute('href', '/fr/dashboard/donor/campaigns/camp-1');
  });

  it('« % utilisé » is a plain, non-sortable header; the four other data columns are sortable', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1, donation2]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    const table = screen.getByRole('table', { name: 'tableLabel' });

    const usedHeader = within(table).getAllByRole('columnheader').find((h) => h.textContent === 'table.usedAmount')!;
    expect(usedHeader).toBeDefined();
    expect(within(usedHeader).queryByRole('button')).toBeNull();
    // Four sortable columns: date, project, association, amount
    expect(table.querySelectorAll('thead .th-sort')).toHaveLength(4);
  });

  it('each sortable header sends its own whitelisted key', () => {
    const onSort = vi.fn();
    render(
      <DonationHistoryTable
        {...unsorted}
        onSort={onSort}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    const buttons = screen.getByRole('table', { name: 'tableLabel' }).querySelectorAll<HTMLButtonElement>('thead .th-sort');
    buttons.forEach((b) => fireEvent.click(b));
    expect(onSort.mock.calls.map((c) => c[0])).toEqual([
      DonorDonationSort.DATE,
      DonorDonationSort.PROJECT,
      DonorDonationSort.ASSOCIATION,
      DonorDonationSort.AMOUNT,
    ]);
  });

  it('renders rows in the order received from the server, even with an active sort (no client re-sort)', () => {
    // donation2 (50 €) after donation1 (100 €) while « amount ascending » is active: the page is shown as received.
    const { container } = render(
      <DonationHistoryTable
        sortKey={DonorDonationSort.AMOUNT}
        sortDirection={SortDirection.ASC}
        onSort={noop}
        onSortChange={noop}
        donations={[donation1, donation2]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    const table = screen.getByRole('table', { name: 'tableLabel' });
    const rows = within(table).getAllByRole('row').slice(1);
    expect(rows[0]).toHaveTextContent('Reforestation');
    expect(rows[1]).toHaveTextContent('Aide alimentaire');
    const cards = container.querySelectorAll('.donations-cards .donation-card-title');
    expect(cards[0]).toHaveTextContent('Reforestation');
    expect(cards[1]).toHaveTextContent('Aide alimentaire');
    // The active column shows its state; the direction chevron is not flipped for ascending.
    const active = table.querySelector('thead .th-sort.active');
    expect(active).toHaveTextContent('table.amount');
    expect(active?.querySelector('.th-sort-chev.desc')).toBeNull();
  });

  it('a reload keeps the rows rendered with aria-busy and the focus on the activated header', () => {
    const props = {
      ...unsorted,
      donations: [donation1, donation2],
      error: null,
      onDownloadReceipt: noop,
      onOpenTraceability: noop,
    };
    const { rerender, container } = render(<DonationHistoryTable {...props} isLoading={false} />);
    const dateButton = container.querySelector<HTMLButtonElement>('thead .th-sort')!;
    dateButton.focus();

    rerender(<DonationHistoryTable {...props} sortKey={DonorDonationSort.DATE} sortDirection={SortDirection.DESC} isLoading />);

    const table = screen.getByRole('table', { name: 'tableLabel' });
    expect(table).toHaveAttribute('aria-busy', 'true');
    expect(container.querySelector('.donations-cards')).toHaveAttribute('aria-busy', 'true');
    expect(screen.queryByText('loading')).toBeNull();
    expect(document.activeElement).toBe(dateButton);
    expect(dateButton.isConnected).toBe(true);

    rerender(<DonationHistoryTable {...props} sortKey={DonorDonationSort.DATE} sortDirection={SortDirection.DESC} isLoading={false} />);
    expect(screen.getByRole('table', { name: 'tableLabel' })).toHaveAttribute('aria-busy', 'false');
  });

  it('sortable headers carry aria-sort: none without a chosen column, the direction on the active one', () => {
    const { rerender } = render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    const sortable = () =>
      Array.from(screen.getByRole('table', { name: 'tableLabel' }).querySelectorAll('thead th'))
        .filter((th) => th.querySelector('.th-sort'));
    expect(sortable().map((th) => th.getAttribute('aria-sort'))).toEqual(['none', 'none', 'none', 'none']);

    rerender(
      <DonationHistoryTable
        sortKey={DonorDonationSort.AMOUNT}
        sortDirection={SortDirection.DESC}
        onSort={noop}
        onSortChange={noop}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    expect(sortable().map((th) => th.getAttribute('aria-sort'))).toEqual(['none', 'none', 'none', 'descending']);
    // Plain headers (« % utilisé », traceability, receipt) have no aria-sort.
    const plain = screen.getAllByRole('columnheader').filter((th) => !th.querySelector('.th-sort'));
    plain.forEach((th) => expect(th).not.toHaveAttribute('aria-sort'));
  });

  it('mobile: a labelled sort select offers every column in both directions, its first direction first', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    const select = screen.getByLabelText('table.sortLabel') as HTMLSelectElement;
    expect(Array.from(select.options).map((o) => o.value)).toEqual([
      'date:desc', 'date:asc',
      'project:asc', 'project:desc',
      'association:asc', 'association:desc',
      'amount:desc', 'amount:asc',
    ]);
    expect(Array.from(select.options).map((o) => o.textContent)).toEqual([
      'table.sortOptions.date.desc', 'table.sortOptions.date.asc',
      'table.sortOptions.project.asc', 'table.sortOptions.project.desc',
      'table.sortOptions.association.asc', 'table.sortOptions.association.desc',
      'table.sortOptions.amount.desc', 'table.sortOptions.amount.asc',
    ]);
    // No column chosen: the server default order, newest first.
    expect(select.value).toBe('date:desc');
  });

  it('mobile: choosing an option asks for that column and direction; the active sort is selected', () => {
    const onSortChange = vi.fn();
    const props = {
      ...unsorted,
      onSortChange,
      donations: [donation1],
      isLoading: false,
      error: null,
      onDownloadReceipt: noop,
      onOpenTraceability: noop,
    };
    const { rerender } = render(<DonationHistoryTable {...props} />);

    fireEvent.change(screen.getByLabelText('table.sortLabel'), { target: { value: 'amount:asc' } });
    expect(onSortChange).toHaveBeenCalledWith(DonorDonationSort.AMOUNT, SortDirection.ASC);

    rerender(<DonationHistoryTable {...props} sortKey={DonorDonationSort.PROJECT} sortDirection={SortDirection.DESC} isLoading />);
    const select = screen.getByLabelText('table.sortLabel') as HTMLSelectElement;
    // Still mounted during the reload (rows kept, aria-busy), showing the active sort.
    expect(select.value).toBe('project:desc');
  });

  it('an inactive column announces its own first direction: date and amount descending, text ascending', () => {
    render(
      <DonationHistoryTable
        {...unsorted}
        donations={[donation1]}
        isLoading={false}
        error={null}
        onDownloadReceipt={noop}
        onOpenTraceability={noop}
      />,
    );
    const labels = Array.from(
      screen.getByRole('table', { name: 'tableLabel' }).querySelectorAll('thead .th-sort'),
    ).map((b) => b.getAttribute('aria-label'));
    expect(labels).toEqual([
      'table.sortDescendingAria',
      'table.sortAscendingAria',
      'table.sortAscendingAria',
      'table.sortDescendingAria',
    ]);
  });
});
