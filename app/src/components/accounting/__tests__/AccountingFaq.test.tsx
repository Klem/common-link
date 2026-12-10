import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { AccountingFaq } from '../AccountingFaq';
import fr from '../../../../messages/fr.json';
import en from '../../../../messages/en.json';

// Real messages: the questions below are the wording shown to the association.
const renderFaq = (locale: 'fr' | 'en' = 'fr') =>
  render(
    <NextIntlClientProvider locale={locale} messages={locale === 'fr' ? fr : en}>
      <AccountingFaq />
    </NextIntlClientProvider>,
  );

const QUESTIONS = [
  'Comment envoyer mes opérations vers BasiCompta ?',
  'J’utilise un autre logiciel ou un expert-comptable : comment exporter ?',
  'Pourquoi un don n’apparaît-il pas encore ?',
  'Date d’opération, date de paiement : quelle différence ?',
];

describe('AccountingFaq', () => {
  it('lists the four questions in two groups, every answer closed', () => {
    renderFaq();
    expect(screen.getByRole('heading', { name: 'Vos questions' })).toBeInTheDocument();
    expect(screen.getByText('Envoyer vers votre comptabilité')).toHaveClass('faq-group-label');
    expect(screen.getByText('Vos opérations')).toHaveClass('faq-group-label');
    const triggers = screen.getAllByRole('button');
    expect(triggers.map((b) => b.querySelector('.acc-q')?.textContent)).toEqual(QUESTIONS);
    triggers.forEach((b) => expect(b).toHaveAttribute('aria-expanded', 'false'));
    expect(screen.queryByRole('region')).not.toBeInTheDocument();
  });

  it('opens and closes an answer, wired by aria-controls / aria-labelledby', () => {
    renderFaq();
    const trigger = screen.getByRole('button', { name: /Comment envoyer mes opérations vers BasiCompta/ });
    fireEvent.click(trigger);

    expect(trigger).toHaveAttribute('aria-expanded', 'true');
    const panel = screen.getByRole('region', { name: /Comment envoyer mes opérations vers BasiCompta/ });
    expect(trigger).toHaveAttribute('aria-controls', panel.id);
    const steps = within(panel).getAllByRole('listitem');
    expect(steps).toHaveLength(4);
    expect(within(steps[0]).getByText('BasiCompta').tagName).toBe('STRONG');
    expect(steps[3]).toHaveTextContent('900 lignes par import');

    fireEvent.click(trigger);
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('region')).not.toBeInTheDocument();
  });

  it('explains that a HelloAsso donation shows once arrived, and the two dates', () => {
    renderFaq();
    fireEvent.click(screen.getByRole('button', { name: /Pourquoi un don/ }));
    fireEvent.click(screen.getByRole('button', { name: /quelle différence/ }));

    const notYet = screen.getByRole('region', { name: /Pourquoi un don/ });
    expect(notYet).toHaveTextContent('une fois l’argent arrivé sur le compte bancaire de l’association');
    expect(notYet).toHaveTextContent('Depuis votre dernier export');
    const dates = screen.getByRole('region', { name: /quelle différence/ });
    expect(dates).toHaveTextContent('Pour un paiement, les deux dates sont les mêmes.');
  });

  it('is translated in English', () => {
    renderFaq('en');
    expect(screen.getByRole('heading', { name: 'Your questions' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /How do I send my operations to BasiCompta\?/ })).toBeInTheDocument();
  });
});
