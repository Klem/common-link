'use client';

import { useState } from 'react';
import type { ReactNode } from 'react';
import { useTranslations } from 'next-intl';

const strong = (chunks: ReactNode) => <strong>{chunks}</strong>;

interface FaqEntry {
  /** Entry id, also the i18n key prefix under `faq.` and the panel id suffix. */
  id: string;
  icon: string;
  panel: () => ReactNode;
}

/**
 * Help of the accounting page (« Vos questions »): how to send the operations to BasiCompta or to another software,
 * why a donation is not listed yet, and what the two dates of an operation mean. Same accordion as the FAQ of the
 * « Liaison du compte » tab (`HelloAssoFaq`): `faq-group` / `acc-*` classes, triggers with `aria-expanded` /
 * `aria-controls`, panels `role=region`, every entry closed at first.
 *
 * BasiCompta's own screens are not described (their import menu path is not known to us): the steps name « le module
 * d'import de BasiCompta » only, plus the rules of its import tutorial (ordered parts, 900 lines per import).
 */
export function AccountingFaq() {
  const t = useTranslations('dashboard.association.accounting.faq');
  const [open, setOpen] = useState<Record<string, boolean>>({});

  const send: FaqEntry[] = [
    {
      id: 'basicompta',
      icon: '📤',
      panel: () => (
        <ol>
          {(['format', 'period', 'import', 'parts'] as const).map((step) => (
            <li key={step}>{t.rich(`basicompta.steps.${step}`, { strong })}</li>
          ))}
        </ol>
      ),
    },
    { id: 'otherSoftware', icon: '🧾', panel: () => <p>{t.rich('otherSoftware.text', { strong })}</p> },
  ];
  const operations: FaqEntry[] = [
    {
      id: 'notYet',
      icon: '⏳',
      panel: () => (
        <>
          <p>{t.rich('notYet.arrival', { strong })}</p>
          <p>{t('notYet.export')}</p>
        </>
      ),
    },
    { id: 'dates', icon: '📅', panel: () => <p>{t.rich('dates.text', { strong })}</p> },
  ];

  const renderGroup = (label: string, entries: FaqEntry[]) => (
    <div className="faq-group">
      <div className="faq-group-label">{label}</div>
      <div className="acc-list">
        {entries.map((entry) => {
          const isOpen = open[entry.id] === true;
          const panelId = `acx-faq-${entry.id}`;
          return (
            <div className="acc-item" key={entry.id}>
              <button
                type="button"
                className="acc-trigger"
                id={`${panelId}-t`}
                aria-expanded={isOpen}
                aria-controls={panelId}
                onClick={() => setOpen((o) => ({ ...o, [entry.id]: !isOpen }))}
              >
                <span className="acc-ico" aria-hidden="true">{entry.icon}</span>
                <span className="acc-q">{t(`${entry.id}.q`)}</span>
                <span className="acc-chev" aria-hidden="true">▾</span>
              </button>
              <div className="acc-panel" id={panelId} role="region" aria-labelledby={`${panelId}-t`} hidden={!isOpen}>
                {isOpen && entry.panel()}
              </div>
            </div>
          );
        })}
      </div>
    </div>
  );

  return (
    <div className="card card-no-hover acx-faq-card">
      <div className="card-header-bar">
        <h3>{t('title')}</h3>
      </div>
      <div className="card-body">
        {renderGroup(t('groups.send'), send)}
        {renderGroup(t('groups.operations'), operations)}
      </div>
    </div>
  );
}
