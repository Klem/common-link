import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { BillingPaymentPanel } from '@/components/billing/BillingPaymentPanel';
import { formatDay } from '@/components/billing/billingFormat';
import { DirectDebitMandateTab } from '@/components/settings/DirectDebitMandateTab';
import { PrePublishModal } from '@/components/campaign/PrePublishModal';
import { getLegalAcceptanceState } from '@/lib/api/legal';
import { getMandateState } from '@/lib/api/mandate';
import { getDirectDebitMandateState } from '@/lib/api/directDebitMandate';
import { VerificationStatus } from '@/types/association';
import { BankSetupStatus } from '@/lib/bankSetupStatus';
import type { CampaignDto } from '@/types/campaign';
import { DirectDebitMandateTabState, type DirectDebitMandateStateDto } from '@/types/directDebitMandate';
import fr from '../../../../messages/fr.json';
import en from '../../../../messages/en.json';

/**
 * Billing part 2 (Julian, 17/12): the association never reads « impayé » / "non-payment" — not in its banners, not in
 * its windows, in French and in English. Curator and compliance screens keep the word. Checked on the real messages:
 * every string outside the curator namespaces, then each state of the screens rendered, their windows included.
 */

vi.mock('@/lib/api/legal', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/legal')>()),
  getLegalAcceptanceState: vi.fn(),
}));
vi.mock('@/lib/api/public', () => ({ getLegalDocument: vi.fn() }));
vi.mock('@/lib/api/mandate', () => ({ getMandateState: vi.fn() }));
vi.mock('@/lib/api/directDebitMandate', () => ({ getDirectDebitMandateState: vi.fn() }));

/** The word, in French and in English, whatever its form. */
const FORBIDDEN = /impay|non-payment|non payment|nonpayment|unpaid/i;

/** Namespaces read only by curators, compliance officers and admins: they keep « impayé ». */
const CURATOR_NAMESPACES = ['curator', 'compliance', 'admin'];

const LOCALES = [['fr', fr], ['en', en]] as const;

type Messages = typeof fr;

/** Every [path, text] of a message tree. */
function strings(tree: unknown, path = ''): [string, string][] {
  if (typeof tree === 'string') return [[path, tree]];
  if (tree && typeof tree === 'object') {
    return Object.entries(tree).flatMap(([key, value]) => strings(value, path ? `${path}.${key}` : key));
  }
  return [];
}

const withMessages = (locale: string, messages: Messages, ui: React.ReactNode) => (
  <NextIntlClientProvider locale={locale} messages={messages}>{ui}</NextIntlClientProvider>
);

/** The three forms of banner B4c (plan E): bank details line, announced debit line, first line only. */
const BANNERS = [
  ['transfer line', { invoicesToPayByTransfer: true, dueInvoicesDebitOn: '2027-03-15' }],
  ['debit line', { invoicesToPayByTransfer: false, dueInvoicesDebitOn: '2027-03-15' }],
  ['first line only', { invoicesToPayByTransfer: false, dueInvoicesDebitOn: null }],
] as const;

const MANDATE: DirectDebitMandateStateDto = {
  state: DirectDebitMandateTabState.ACTIVE,
  replacementInProgress: false,
  uniqueMandateReference: 'RUM-4X7K',
  maskedIban: 'FR76 •••• 4521',
  signedOn: '2026-12-02',
  signerName: 'Marie Galante',
  signerRole: 'Trésorière',
  signaturePlace: 'Paris',
  lapsesOn: '2029-12-02',
  lastDebitOn: null,
  revokedOn: '2027-01-30',
  pdfAvailable: true,
  collectSuspended: false,
  pendingRequest: null,
  lastSignerName: 'Marie Galante',
  lastSignerRole: 'Trésorière',
  creditorName: 'CommonLink',
  creditorIdentifier: 'FR00ZZZ000000',
  revocable: true,
  revocationBlockedBy: null,
  revokedByAssociation: false,
  invoicesToPayByTransfer: false,
  nonPaymentSuspendedOn: '2027-02-05',
  dueInvoicesDebitOn: null,
};

/** Each mandate state the screens draw differently. */
const MANDATE_STATES: [string, Partial<DirectDebitMandateStateDto>][] = [
  ['active', {}],
  ['active, replacement in progress', {
    replacementInProgress: true,
    pendingRequest: { requestedAt: '2027-02-01T09:00:00Z', signerName: 'Marie Galante', signerRole: 'Trésorière' },
  }],
  ['revoked by the button', { state: DirectDebitMandateTabState.REVOKED, revokedByAssociation: true, revocable: false }],
  ['revoked otherwise', { state: DirectDebitMandateTabState.REVOKED, collectSuspended: true, revocable: false }],
  ['lapsed', { state: DirectDebitMandateTabState.LAPSED, revocable: false }],
  ['signature in progress', {
    state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS,
    pendingRequest: { requestedAt: '2027-02-01T09:00:00Z', signerName: 'Marie Galante', signerRole: 'Trésorière' },
  }],
  ['none', { state: DirectDebitMandateTabState.NONE, uniqueMandateReference: null, signedOn: null, revocable: false }],
];

describe('association wording of the suspension — messages', () => {
  it.each(LOCALES)('%s: no association-facing message says « impayé » / "non-payment"', (_locale, messages) => {
    const offending = strings(messages)
      .filter(([path]) => !CURATOR_NAMESPACES.includes(path.split('.')[0]))
      .filter(([, text]) => FORBIDDEN.test(text))
      .map(([path]) => path);

    expect(offending).toEqual([]);
  });

  it('the check sees the word where the curator keeps it (it is not blind)', () => {
    expect(FORBIDDEN.test(fr.curator.dossier.billing.suspension.suspend)).toBe(true);
    expect(FORBIDDEN.test(en.curator.dossier.billing.suspension.suspend)).toBe(true);
  });
});

describe('association wording of the suspension — Billing screen « Comment vous payez »', () => {
  for (const [locale, messages] of LOCALES) {
    for (const [stateName, mandateState] of MANDATE_STATES) {
      it.each(BANNERS)(`${locale}, ${stateName}, %s`, (_name, banner) => {
        const mandate = { ...MANDATE, ...mandateState, ...banner };
        const { container } = render(withMessages(locale, messages, (
          <BillingPaymentPanel
            mandate={mandate}
            isLoading={false}
            loadFailed={false}
            hasInvoiceToPayByTransfer={banner.invoicesToPayByTransfer}
            nonPaymentSuspendedOn={mandate.nonPaymentSuspendedOn}
            dueInvoicesDebitOn={banner.dueInvoicesDebitOn}
          />
        )));

        expect(screen.getByRole('alert')).toHaveTextContent(formatDay('2027-02-05', locale));
        expect(container.textContent).not.toMatch(FORBIDDEN);
      });
    }
  }
});

describe('association wording of the suspension — tab « Mandat de prélèvement »', () => {
  const noop = vi.fn().mockResolvedValue({ ok: true });

  for (const [locale, messages] of LOCALES) {
    for (const [stateName, mandateState] of MANDATE_STATES) {
      it.each(BANNERS)(`${locale}, ${stateName}, %s (revocation window open when offered)`, (_name, banner) => {
        const state = { ...MANDATE, ...mandateState, ...banner };
        render(withMessages(locale, messages, (
          <DirectDebitMandateTab
            state={state}
            isLoading={false}
            loadFailed={false}
            associationName="Les Petits Écoliers"
            headOfficeCity="Paris"
            onSign={noop}
            onResume={noop}
            onCancelRequest={noop}
            onRevoke={noop}
            onDownloadPdf={vi.fn()}
          />
        )));

        expect(screen.getAllByRole('alert').map((a) => a.textContent).join(' ')).toContain(formatDay('2027-02-05', locale));
        expect(document.body.textContent).not.toMatch(FORBIDDEN);

        const revoke = screen.queryByRole('button', { name: messages.dashboard.association.profile.directDebit.revoke });
        if (revoke) {
          fireEvent.click(revoke);
          expect(screen.getByRole('dialog')).toBeInTheDocument();
          expect(document.body.textContent).not.toMatch(FORBIDDEN);
        }
      });
    }

    it(`${locale}: the revocation window is reached at least once (the check above is not vacuous)`, () => {
      render(withMessages(locale, messages, (
        <DirectDebitMandateTab
          state={MANDATE}
          isLoading={false}
          loadFailed={false}
          associationName="Les Petits Écoliers"
          headOfficeCity="Paris"
          onSign={noop}
          onResume={noop}
          onCancelRequest={noop}
          onRevoke={noop}
          onDownloadPdf={vi.fn()}
        />
      )));

      fireEvent.click(screen.getByRole('button', { name: messages.dashboard.association.profile.directDebit.revoke }));
      expect(screen.getByRole('dialog')).toHaveTextContent(messages.dashboard.association.profile.directDebit.revokeModal.title);
      expect(document.body.textContent).not.toMatch(FORBIDDEN);
    });
  }
});

describe('association wording of the suspension — publication window', () => {
  beforeEach(() => {
    vi.mocked(getLegalAcceptanceState).mockImplementation(async (documentType) => ({
      documentType,
      currentVersion: '2026-08-26',
      accepted: true,
    }));
    vi.mocked(getMandateState).mockResolvedValue({
      signed: true, blocked: false, mandateDocs: [], receiptPrerequisitesMissing: [],
    });
    vi.mocked(getDirectDebitMandateState).mockResolvedValue(MANDATE);
  });

  const campaign = {
    name: 'Campagne test',
    description: 'Une description suffisamment longue',
    startDate: '2026-01-01',
    endDate: '2026-06-01',
    goal: 10_000,
    budgetSections: [
      { side: 'EXPENSE', code: 'CHARGES', name: 'Charges', items: [{ label: 'Achat', amount: 10_000 }] },
      { side: 'REVENUE', code: 'PRODUITS', name: 'Produits', items: [{ label: 'Dons', amount: 10_000 }] },
    ],
    milestones: [],
    reason: null,
    impactGoals: ' 200 repas servis chaque semaine pendant six mois',
  } as unknown as CampaignDto;

  it.each(LOCALES)('%s: Julian\'s sentence, never the word', async (locale, messages) => {
    render(withMessages(locale, messages, (
      <PrePublishModal
        campaign={campaign}
        verificationStatus={VerificationStatus.VERIFIED}
        bankStatus={BankSetupStatus.COMPLETED}
        bankResolved
        bankActionUrl={null}
        onClose={vi.fn()}
        onConfirm={vi.fn().mockResolvedValue(undefined)}
      />
    )));

    expect(await screen.findByText(messages.dashboard.campaigns.publish.account.billingSuspended)).toBeInTheDocument();
    // The row comes after both reads (fiscal mandate, then direct debit mandate): the window is complete here.
    expect(document.body.textContent).not.toMatch(FORBIDDEN);
  });

  it('the French sentence is Julian\'s, word for word', () => {
    expect(fr.dashboard.campaigns.publish.account.billingSuspended).toBe(
      'Votre collecte est suspendue : vous pourrez publier dès que vos factures dues seront réglées.',
    );
  });
});
