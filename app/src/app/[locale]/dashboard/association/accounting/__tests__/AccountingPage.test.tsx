import { describe, it, expect, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import AccountingPage from '../page';

vi.mock('next-intl', () => ({
  useTranslations: () => (key: string) => key,
}));

vi.mock('@/components/dashboard', () => ({
  Topbar: ({ title }: { title: string }) => <header data-testid="topbar">{title}</header>,
}));

describe('AccountingPage', () => {
  it('renders the page head and the empty slots of the banner and the card', () => {
    render(<AccountingPage />);

    expect(screen.getByTestId('topbar')).toHaveTextContent('nav.accounting');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('nav.accounting');
    expect(screen.getByText('association.accounting.page.subtitle')).toBeInTheDocument();
    const hero = screen.getByTestId('accounting-hero');
    expect(hero.tagName).toBe('SECTION');
    expect(hero).toHaveClass('acx-hero');
    expect(hero).toHaveAttribute('aria-live', 'polite');
    expect(screen.getByTestId('accounting-card')).toBeInTheDocument();
  });
});
