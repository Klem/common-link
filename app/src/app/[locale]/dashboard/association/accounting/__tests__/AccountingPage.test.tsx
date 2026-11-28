import { describe, it, expect, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import AccountingPage from '../page';
import type { AccountingResource } from '@/hooks/accounting/useAccountingResource';
import type { AccountingSummaryDto } from '@/types/accounting';

vi.mock('next-intl', () => ({
  useTranslations: () => (key: string) => key,
}));

vi.mock('@/components/dashboard', () => ({
  Topbar: ({ title }: { title: string }) => <header data-testid="topbar">{title}</header>,
}));

const { summary, mockUseSummary } = vi.hoisted(() => {
  const summary = { data: null, isLoading: true, error: null, refetch: () => Promise.resolve() };
  return { summary, mockUseSummary: vi.fn(() => summary) };
});
vi.mock('@/hooks/accounting/useAccountingSummary', () => ({ useAccountingSummary: mockUseSummary }));

vi.mock('@/components/accounting/AccountingCard', () => ({
  AccountingCard: ({ summary: s }: { summary: AccountingResource<AccountingSummaryDto> }) => (
    <div data-testid="accounting-card" data-summary-loading={String(s.isLoading)} />
  ),
}));

describe('AccountingPage', () => {
  it('renders the page head, the banner slot and the card fed with the page summary', () => {
    render(<AccountingPage />);

    expect(screen.getByTestId('topbar')).toHaveTextContent('nav.accounting');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('nav.accounting');
    expect(screen.getByText('association.accounting.page.subtitle')).toBeInTheDocument();
    const hero = screen.getByTestId('accounting-hero');
    expect(hero.tagName).toBe('SECTION');
    expect(hero).toHaveClass('acx-hero');
    expect(hero).toHaveAttribute('aria-live', 'polite');
    expect(mockUseSummary).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('accounting-card')).toHaveAttribute('data-summary-loading', String(summary.isLoading));
  });
});
