import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import AssociationBillingPage from '../page';
import { useToastStore } from '@/stores/toastStore';
import {
  AssociationInvoiceLineKind,
  BillingInvoiceDisplayStatus,
  type AssociationBillingSummaryDto,
  type AssociationInvoiceDetailDto,
  type AssociationInvoiceSummaryDto,
  type AssociationInvoicesPage,
} from '@/types/billing';
import { DirectDebitMandateTabState, type DirectDebitMandateStateDto } from '@/types/directDebitMandate';
import fr from '../../../../../../../messages/fr.json';

// Real French messages; the API modules are mocked, the page's hooks and components are real.

vi.mock('@/components/dashboard', () => ({
  Topbar: ({ title }: { title: string }) => <header data-testid="topbar">{title}</header>,
}));

vi.mock('next/link', () => ({
  default: ({ href, children, className }: { href: string; children: React.ReactNode; className?: string }) => (
    <a href={href} className={className}>{children}</a>
  ),
}));

const { mockList, mockDetail, mockSummary, mockPdf, mockMandate } = vi.hoisted(() => ({
  mockList: vi.fn(),
  mockDetail: vi.fn(),
  mockSummary: vi.fn(),
  mockPdf: vi.fn(),
  mockMandate: vi.fn(),
}));
vi.mock('@/lib/api/billing', () => ({
  getAssociationInvoices: mockList,
  getAssociationInvoice: mockDetail,
  getAssociationBillingSummary: mockSummary,
  downloadAssociationInvoicePdf: mockPdf,
}));
vi.mock('@/lib/api/directDebitMandate', () => ({
  getDirectDebitMandateState: mockMandate,
  cancelDirectDebitMandateRequest: vi.fn(),
  directDebitMandateFailureOf: vi.fn(),
  downloadDirectDebitMandatePdf: vi.fn(),
  requestDirectDebitMandateSignature: vi.fn(),
  resumeDirectDebitMandateSignature: vi.fn(),
  revokeDirectDebitMandate: vi.fn(),
}));

const SUMMARY: AssociationBillingSummaryDto = {
  estimate: {
    base: 165,
    net: 13.2,
    vat: 2.64,
    total: 15.84,
    donationCount: 3,
    donations: [
      { date: '2027-03-02', campaignTitle: 'Rénovation école Kaolack', amount: 40 },
      { date: '2027-03-04', campaignTitle: 'Cantine solidaire Dakar', amount: 100 },
      { date: '2027-03-06', campaignTitle: 'Bibliothèque mobile Thiès', amount: 25 },
    ],
  },
  period: '2027-03',
  nextInvoiceDate: '2027-04-01',
  nextDebitDate: '2027-04-15',
  hasInvoiceToPayByTransfer: false,
  nonPaymentSuspendedOn: null,
  dueInvoicesDebitOn: null,
};

const MANDATE: DirectDebitMandateStateDto = {
  state: DirectDebitMandateTabState.ACTIVE,
  replacementInProgress: false,
  uniqueMandateReference: '4X7K9P2QF8',
  maskedIban: 'FR76 •••• 4521',
  signedOn: '2026-12-02',
  signerName: 'Marie Galante',
  signerRole: 'Trésorière',
  signaturePlace: 'Paris',
  lapsesOn: '2029-12-02',
  lastDebitOn: null,
  revokedOn: null,
  pdfAvailable: true,
  collectSuspended: false,
  pendingRequest: null,
  lastSignerName: null,
  lastSignerRole: null,
  creditorName: 'CommonLink',
  creditorIdentifier: 'FR00ZZZ000000',
  revocable: false,
  revocationBlockedBy: null,
  revokedByAssociation: false,
  invoicesToPayByTransfer: false,
  nonPaymentSuspendedOn: null,
  dueInvoicesDebitOn: null,
};

const row = (overrides: Partial<AssociationInvoiceSummaryDto>): AssociationInvoiceSummaryDto => ({
  id: 'inv-feb',
  number: 'F-2027-004',
  periodMonth: '2027-02',
  totalAmount: 33.6,
  displayStatus: BillingInvoiceDisplayStatus.DEBIT_SCHEDULED,
  displayDate: '2027-03-15',
  pdfAvailable: true,
  ...overrides,
});

const FEB = row({});
const JAN = row({
  id: 'inv-jan', number: 'F-2027-002', periodMonth: '2027-01', totalAmount: 30.72,
  displayStatus: BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER, displayDate: null,
});
const DEC = row({
  id: 'inv-dec', number: 'F-2027-001', periodMonth: '2026-12', totalAmount: 72.96,
  displayStatus: BillingInvoiceDisplayStatus.CONTESTED, displayDate: null, pdfAvailable: false,
});

const page = (content: AssociationInvoiceSummaryDto[], totalPages = 1): AssociationInvoicesPage => ({
  content, totalElements: content.length, totalPages, number: 0, size: 20, first: true, last: totalPages <= 1,
});

const JAN_DETAIL: AssociationInvoiceDetailDto = {
  id: 'inv-jan',
  number: 'F-2027-002',
  periodMonth: '2027-01',
  displayStatus: BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER,
  displayDate: null,
  pdfAvailable: true,
  feeRate: 0.08,
  vatRate: 0.2,
  baseAmount: 320,
  netAmount: 25.6,
  vatAmount: 5.12,
  totalAmount: 30.72,
  lines: [
    {
      kind: AssociationInvoiceLineKind.LATE, sourceMonth: '2026-12', periodMonth: '2027-01', baseAmount: 20, netAmount: 1.6,
      donations: [{ date: '2026-12-31', campaignTitle: 'Cantine solidaire Dakar', amount: 20 }],
    },
    {
      kind: AssociationInvoiceLineKind.MONTH, sourceMonth: '2027-01', periodMonth: '2027-01', baseAmount: 300, netAmount: 24,
      donations: [
        { date: '2027-01-06', campaignTitle: 'Cantine solidaire Dakar', amount: 35 },
        { date: '2027-01-12', campaignTitle: 'Rénovation école Kaolack', amount: 265 },
      ],
    },
  ],
  transfer: { beneficiary: 'CommonLink', iban: 'FR76 1234 5678 9012', bic: 'QNTOFRP1XXX', reference: 'F-2027-002' },
};

const FEB_DETAIL: AssociationInvoiceDetailDto = {
  ...JAN_DETAIL,
  id: 'inv-feb',
  number: 'F-2027-004',
  periodMonth: '2027-02',
  displayStatus: BillingInvoiceDisplayStatus.DEBIT_SCHEDULED,
  displayDate: '2027-03-15',
  baseAmount: 350,
  netAmount: 28,
  vatAmount: 5.6,
  totalAmount: 33.6,
  lines: [{
    kind: AssociationInvoiceLineKind.MONTH, sourceMonth: '2027-02', periodMonth: '2027-02', baseAmount: 350, netAmount: 28,
    donations: [{ date: '2027-02-03', campaignTitle: 'Rénovation école Kaolack', amount: 350 }],
  }],
  transfer: null,
};

const DEC_DETAIL: AssociationInvoiceDetailDto = {
  ...FEB_DETAIL,
  id: 'inv-dec',
  number: 'F-2027-001',
  periodMonth: '2026-12',
  displayStatus: BillingInvoiceDisplayStatus.CONTESTED,
  displayDate: null,
  lines: [{ ...FEB_DETAIL.lines[0], sourceMonth: '2026-12', periodMonth: '2026-12' }],
};

const renderPage = () => render(
  <NextIntlClientProvider locale="fr" messages={fr}>
    <AssociationBillingPage />
  </NextIntlClientProvider>,
);

const estimatePanel = () => screen.getByRole('region', { name: 'Ce mois-ci' });
const payPanel = () => screen.getByRole('region', { name: 'Comment vous payez' });
const invoicesCard = () => screen.getByRole('region', { name: 'Vos factures' });
const toastKeys = () => useToastStore.getState().toasts.map((toast) => toast.messageKey);

beforeEach(() => {
  mockList.mockReset().mockResolvedValue(page([FEB, JAN, DEC]));
  mockDetail.mockReset().mockImplementation((id: string) =>
    Promise.resolve({ 'inv-jan': JAN_DETAIL, 'inv-feb': FEB_DETAIL, 'inv-dec': DEC_DETAIL }[id]));
  mockSummary.mockReset().mockResolvedValue(SUMMARY);
  mockPdf.mockReset().mockResolvedValue(undefined);
  mockMandate.mockReset().mockResolvedValue(MANDATE);
  useToastStore.setState({ toasts: [] });
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe('Billing page — header', () => {
  it('shows the title in the top bar and the page head', async () => {
    renderPage();
    expect(screen.getByTestId('topbar')).toHaveTextContent('Facturation');
    expect(screen.getByRole('heading', { level: 1, name: 'Facturation' })).toBeInTheDocument();
    await waitFor(() => expect(mockList).toHaveBeenCalled());
  });
});

describe('Billing page — « Ce mois-ci »', () => {
  it('shows the estimate, its total and base, the invoice and debit days, and the month\'s donations on demand', async () => {
    renderPage();
    const panel = estimatePanel();

    expect(await within(panel).findByText('Mars 2027, mois en cours')).toBeInTheDocument();
    expect(within(panel).getByText('13,20 €')).toHaveClass('est-big');
    expect(within(panel).getByText('HT estimés')).toBeInTheDocument();
    expect(within(panel).getByText('15,84 € TTC sur 165,00 € de dons')).toBeInTheDocument();
    expect(within(panel).getByText('Facture le 1er avril, prélèvement le 15 avril.')).toBeInTheDocument();

    const toggle = within(panel).getByRole('button', { name: 'Voir les 3 dons du mois' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(within(panel).queryByRole('table')).not.toBeInTheDocument();

    fireEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(toggle).toHaveTextContent('Masquer les dons');
    const list = within(panel).getByRole('table', { name: 'Dons du mois en cours' });
    expect(within(list).getAllByRole('row')).toHaveLength(4);
    expect(within(list).getByText('Cantine solidaire Dakar')).toBeInTheDocument();
    expect(within(list).getByText('02/03')).toBeInTheDocument();
    expect(within(list).getByText('100,00 €')).toBeInTheDocument();
    expect(list.querySelector('tfoot')).toBeNull();

    fireEvent.click(toggle);
    expect(toggle).toHaveTextContent('Voir les 3 dons du mois');
  });

  it('without a donation: zero, the plain sentence, no invoice next month, no toggle', async () => {
    mockSummary.mockResolvedValue({ ...SUMMARY, estimate: null });
    renderPage();
    const panel = estimatePanel();

    expect(await within(panel).findByText('Aucun don encaissé ce mois-ci.')).not.toHaveClass('placeholder');
    expect(within(panel).getByText('0,00 €')).toBeInTheDocument();
    expect(within(panel).getByText('Pas de facture le 1er avril sans don.')).toBeInTheDocument();
    expect(within(panel).queryByRole('button')).not.toBeInTheDocument();
  });

  it('without a debit date: the invoice is to pay by transfer', async () => {
    mockSummary.mockResolvedValue({ ...SUMMARY, nextDebitDate: null });
    renderPage();

    expect(await within(estimatePanel()).findByText('Facture le 1er avril, à régler par virement.')).toBeInTheDocument();
  });

  it('says so when the summary cannot be loaded', async () => {
    mockSummary.mockRejectedValue(new Error('500'));
    renderPage();

    expect(await within(estimatePanel()).findByRole('alert'))
      .toHaveTextContent('Impossible de charger l\'estimation du mois. Réessayez dans quelques instants.');
  });
});

describe('Billing page — « Comment vous payez »', () => {
  it('active mandate: debit on the 15th, debited account, how it works, signature date and RUM', async () => {
    renderPage();
    const panel = payPanel();

    expect(await within(panel).findByText('Prélèvement le 15 de chaque mois.')).toHaveClass('pay-lead');
    expect(within(panel).getByText('Compte prélevé')).toBeInTheDocument();
    expect(within(panel).getByText('FR76 •••• 4521')).toBeInTheDocument();
    expect(within(panel).getByRole('link', { name: 'Changer de compte' }))
      .toHaveAttribute('href', '/fr/dashboard/association/profile?tab=debitMandate');
    expect(within(panel).getByText('Comment ça marche ?').tagName).toBe('SUMMARY');
    const steps = panel.querySelectorAll('ol.steps li');
    expect(Array.from(steps).map((li) => li.textContent)).toEqual([
      'Le 1er du mois. Vous recevez par e-mail la facture du mois précédent, avec le montant et la date du prélèvement.',
      '5 jours avant. Rappel par e-mail.',
      'Le 15. Prélèvement sur votre compte.',
      'Fonds arrivés. La facture passe à « Réglée ».',
    ]);
    expect(within(panel).getByText('Le 1er du mois.').tagName).toBe('STRONG');
    expect(within(panel).getByText('Si votre banque refuse :').tagName).toBe('STRONG');
    expect(within(panel).getByText('Signé le 02/12/2026')).toBeInTheDocument();
    expect(within(panel).getByText('Référence du mandat de prélèvement (RUM)')).toBeInTheDocument();
    expect(within(panel).getByText('4X7K9P2QF8')).toBeInTheDocument();
  });

  it('active mandate with a replacement in progress: the same view', async () => {
    mockMandate.mockResolvedValue({ ...MANDATE, replacementInProgress: true });
    renderPage();

    expect(await within(payPanel()).findByText('Prélèvement le 15 de chaque mois.')).toBeInTheDocument();
  });

  it('revoked by the association\'s button: neutral information and the signer form link', async () => {
    mockMandate.mockResolvedValue({
      ...MANDATE, state: DirectDebitMandateTabState.REVOKED, revokedOn: '2027-03-05', revokedByAssociation: true,
    });
    renderPage();
    const panel = payPanel();

    expect(await within(panel).findByText(
      'Mandat de prélèvement révoqué le 05/03/2027. Signez-en un nouveau avant de publier une campagne.',
    )).toHaveClass('pay-info');
    expect(panel.querySelector('.pay-alert')).toBeNull();
    expect(within(panel).getByRole('link', { name: 'Signer un nouveau mandat de prélèvement' }))
      .toHaveAttribute('href', '/fr/dashboard/association/profile?tab=debitMandate&sign=1');
  });

  it('revoked otherwise (J3) with an invoice due by transfer: the alert, the transfer sentence and the link', async () => {
    mockMandate.mockResolvedValue({ ...MANDATE, state: DirectDebitMandateTabState.REVOKED, revokedOn: '2027-03-05' });
    mockSummary.mockResolvedValue({ ...SUMMARY, hasInvoiceToPayByTransfer: true });
    renderPage();
    const panel = payPanel();

    expect(await within(panel).findByText(
      'Mandat de prélèvement révoqué le 05/03/2027. La collecte de vos campagnes est suspendue.',
    )).toHaveClass('pay-alert');
    expect(await within(panel).findByText(
      'Les factures dues se règlent par virement. Coordonnées dans le détail de chaque facture.',
    )).toHaveClass('pay-lead');
    expect(within(panel).getByRole('link', { name: 'Signer un nouveau mandat de prélèvement' }))
      .toHaveAttribute('href', '/fr/dashboard/association/profile?tab=debitMandate&sign=1');
  });

  const B4C_LINE_1 = 'Collecte de vos campagnes suspendue depuis le 05/02/2027. '
    + 'Elle reprend dès que vos factures dues sont réglées.';

  it('suspended for non-payment (B4c) with an invoice to pay by transfer: the alert first, the bank details line', async () => {
    mockSummary.mockResolvedValue({
      ...SUMMARY, hasInvoiceToPayByTransfer: true, nonPaymentSuspendedOn: '2027-02-05', dueInvoicesDebitOn: '2027-03-15',
    });
    mockMandate.mockResolvedValue({ ...MANDATE, nonPaymentSuspendedOn: '2027-02-05' });
    renderPage();
    const panel = payPanel();

    const alert = await within(panel).findByRole('alert');
    await waitFor(() => expect(alert).toHaveTextContent(B4C_LINE_1));
    expect(alert).toHaveClass('pay-alert');
    // Both cases at once → the transfer line wins (plan E).
    expect(within(alert).getAllByText(/./)).toHaveLength(2);
    expect(within(alert).getByText('Coordonnées du virement dans le détail de chaque facture.')).toBeInTheDocument();
    expect(alert).not.toHaveTextContent('prélevées');
    expect(await within(panel).findByText('Prélèvement le 15 de chaque mois.')).toBeInTheDocument();
    expect(alert.compareDocumentPosition(within(panel).getByText('Prélèvement le 15 de chaque mois.')))
      .toBe(Node.DOCUMENT_POSITION_FOLLOWING);
  });

  it('suspended (B4c), invoices taken up on a new mandate with one announced day: the debit line', async () => {
    mockSummary.mockResolvedValue({ ...SUMMARY, nonPaymentSuspendedOn: '2027-02-05', dueInvoicesDebitOn: '2027-03-15' });
    mockMandate.mockResolvedValue({ ...MANDATE, nonPaymentSuspendedOn: '2027-02-05', dueInvoicesDebitOn: '2027-03-15' });
    renderPage();
    const alert = await within(payPanel()).findByRole('alert');

    await waitFor(() => expect(alert).toHaveTextContent(B4C_LINE_1));
    expect(within(alert).getByText('Elles seront prélevées le 15/03/2027.')).toBeInTheDocument();
    expect(alert).not.toHaveTextContent('Coordonnées du virement');
  });

  it('suspended (B4c), nothing to pay by transfer and no announced day: the first line only', async () => {
    mockSummary.mockResolvedValue({ ...SUMMARY, nonPaymentSuspendedOn: '2027-02-05' });
    mockMandate.mockResolvedValue({ ...MANDATE, nonPaymentSuspendedOn: '2027-02-05' });
    renderPage();
    const alert = await within(payPanel()).findByRole('alert');

    await waitFor(() => expect(alert).toHaveTextContent(B4C_LINE_1));
    expect(alert.textContent).toBe(B4C_LINE_1);
  });

  it('not suspended for non-payment: no B4c alert', async () => {
    renderPage();
    const panel = payPanel();

    expect(await within(panel).findByText('Prélèvement le 15 de chaque mois.')).toBeInTheDocument();
    await waitFor(() => expect(mockSummary).toHaveBeenCalled());
    expect(within(panel).queryByText(/suspendue depuis/)).not.toBeInTheDocument();
    expect(within(panel).queryByRole('alert')).not.toBeInTheDocument();
  });

  it('revoked otherwise (J3) with no invoice due: no transfer sentence', async () => {
    mockMandate.mockResolvedValue({ ...MANDATE, state: DirectDebitMandateTabState.REVOKED, revokedOn: '2027-03-05' });
    renderPage();
    const panel = payPanel();

    expect(await within(panel).findByText(/La collecte de vos campagnes est suspendue/)).toBeInTheDocument();
    await waitFor(() => expect(mockSummary).toHaveBeenCalled());
    expect(within(panel).queryByText(/Les factures dues se règlent par virement/)).not.toBeInTheDocument();
  });

  it('no mandate: the sentence and the link to sign it', async () => {
    mockMandate.mockResolvedValue({ ...MANDATE, state: DirectDebitMandateTabState.NONE });
    renderPage();
    const panel = payPanel();

    expect(await within(panel).findByText(
      'Aucun mandat de prélèvement signé. Il est nécessaire pour publier une campagne.',
    )).toHaveClass('pay-lead');
    expect(within(panel).getByRole('link', { name: 'Signer le mandat de prélèvement' }))
      .toHaveAttribute('href', '/fr/dashboard/association/profile?tab=debitMandate');
  });

  it('signature in progress: the sentence and the link to the tab', async () => {
    mockMandate.mockResolvedValue({ ...MANDATE, state: DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS });
    renderPage();
    const panel = payPanel();

    expect(await within(panel).findByText('Signature du mandat de prélèvement en cours sur la page Qonto.')).toBeInTheDocument();
    expect(within(panel).getByRole('link', { name: 'Voir le mandat de prélèvement' }))
      .toHaveAttribute('href', '/fr/dashboard/association/profile?tab=debitMandate');
  });

  it('lapsed mandate: the alert with its date and the link to the tab', async () => {
    mockMandate.mockResolvedValue({ ...MANDATE, state: DirectDebitMandateTabState.LAPSED, lapsesOn: '2029-12-02' });
    renderPage();
    const panel = payPanel();

    expect(await within(panel).findByText(
      'Mandat de prélèvement caduc depuis le 02/12/2029. Signez-en un nouveau avant de publier votre prochaine campagne.',
    )).toHaveClass('pay-alert');
    expect(within(panel).getByRole('link', { name: 'Signer un nouveau mandat de prélèvement' }))
      .toHaveAttribute('href', '/fr/dashboard/association/profile?tab=debitMandate');
  });

  it('says so when the mandate cannot be loaded', async () => {
    mockMandate.mockRejectedValue(new Error('500'));
    renderPage();

    expect(await within(payPanel()).findByRole('alert'))
      .toHaveTextContent('Impossible de charger votre mandat de prélèvement. Réessayez dans quelques instants.');
  });
});

describe('Billing page — « Vos factures »', () => {
  it('lists the invoices as received: month, amount, status badge, PDF when available', async () => {
    renderPage();
    const table = await within(invoicesCard()).findByRole('table', { name: 'Vos factures mensuelles' });
    const rows = within(table).getAllByRole('row').filter((tr) => tr.classList.contains('inv-row'));

    expect(rows.map((tr) => within(tr).getAllByRole('button')[0].textContent))
      .toEqual(['Février 2027', 'Janvier 2027', 'Décembre 2026']);
    expect(within(rows[0]).getByText('33,60 €').tagName).toBe('STRONG');
    expect(within(rows[0]).getByText('Prélèvement prévu le 15/03')).toHaveClass('badge', 'b-sched');
    expect(within(rows[1]).getByText('À régler par virement')).toHaveClass('badge', 'b-transfer');
    expect(within(rows[2]).getByText('Contestée')).toHaveClass('badge', 'b-retry');
    expect(within(rows[0]).getByRole('button', { name: 'Télécharger la facture de Février 2027 (PDF)' })).toHaveTextContent('PDF');
    expect(within(rows[2]).queryByRole('button', { name: /PDF/ })).not.toBeInTheDocument();
    expect(within(table).getByText('Télécharger')).toHaveClass('sr-only');
  });

  it('labels every status with its date', async () => {
    mockList.mockResolvedValue(page([
      row({ id: '1', displayStatus: BillingInvoiceDisplayStatus.DEBIT_SENT, displayDate: '2027-02-26' }),
      row({ id: '2', displayStatus: BillingInvoiceDisplayStatus.SETTLED, displayDate: '2027-01-26' }),
      row({ id: '3', displayStatus: BillingInvoiceDisplayStatus.REFUSED_RETRY, displayDate: '2027-02-26' }),
      row({ id: '4', displayStatus: BillingInvoiceDisplayStatus.REFUNDED_RETRY, displayDate: '2027-03-15' }),
      row({ id: '5', displayStatus: BillingInvoiceDisplayStatus.POSTPONED, displayDate: '2027-03-15' }),
      row({ id: '6', displayStatus: BillingInvoiceDisplayStatus.REFUSED, displayDate: null }),
      row({ id: '7', displayStatus: BillingInvoiceDisplayStatus.REFUNDED, displayDate: null }),
      row({ id: '8', displayStatus: BillingInvoiceDisplayStatus.DEBIT_SCHEDULED, displayDate: null }),
    ]));
    renderPage();
    const card = invoicesCard();

    expect(await within(card).findByText('Prélèvement envoyé le 26/02')).toHaveClass('b-sent');
    expect(within(card).getByText('Réglée le 26/01')).toHaveClass('b-paid');
    expect(within(card).getByText('Refusé, nouvelle tentative le 26/02')).toHaveClass('b-retry');
    expect(within(card).getByText('Remboursé par votre banque, nouvelle tentative le 15/03')).toHaveClass('b-retry');
    expect(within(card).getByText('Reporté au prélèvement du 15/03')).toHaveClass('b-retry');
    expect(within(card).getByText('Refusé')).toHaveClass('b-retry');
    expect(within(card).getByText('Remboursé par votre banque')).toHaveClass('b-retry');
    // A date missing where one is documented: the label without « le … ».
    expect(within(card).getByText('Prélèvement prévu')).toHaveClass('b-sched');
  });

  it('sorts on the server: Mois active newest first, Montant TTC asked largest first, back to page 0', async () => {
    renderPage();
    const table = await within(invoicesCard()).findByRole('table');
    const [monthHeader, amountHeader] = within(table).getAllByRole('columnheader');

    expect(mockList).toHaveBeenCalledWith({ page: 0, size: 20, sort: 'period', direction: 'desc' });
    expect(monthHeader).toHaveAttribute('aria-sort', 'descending');
    expect(amountHeader).toHaveAttribute('aria-sort', 'none');
    expect(amountHeader).toHaveClass('num');

    fireEvent.click(within(amountHeader).getByRole('button', { name: 'Trier par Montant TTC, ordre décroissant' }));

    await waitFor(() => expect(mockList).toHaveBeenLastCalledWith({ page: 0, size: 20, sort: 'amount', direction: 'desc' }));
    await waitFor(() => expect(amountHeader).toHaveAttribute('aria-sort', 'descending'));
    expect(monthHeader).toHaveAttribute('aria-sort', 'none');
  });

  it('pages on the server and keeps the rows while the next page loads', async () => {
    mockList.mockResolvedValue(page([FEB, JAN], 2));
    renderPage();
    const card = invoicesCard();
    await within(card).findByText('Page 1 sur 2');

    mockList.mockReturnValue(new Promise(() => {}));
    fireEvent.click(within(card).getByRole('button', { name: 'Suivant' }));

    await waitFor(() => expect(mockList).toHaveBeenLastCalledWith({ page: 1, size: 20, sort: 'period', direction: 'desc' }));
    expect(within(card).getByRole('table')).toHaveAttribute('aria-busy', 'true');
    expect(within(card).getByText('Février 2027')).toBeInTheDocument();
  });

  it('downloads the PDF, and toasts a failure', async () => {
    renderPage();
    const button = await within(invoicesCard()).findByRole('button', { name: 'Télécharger la facture de Février 2027 (PDF)' });

    fireEvent.click(button);
    expect(mockPdf).toHaveBeenCalledWith('inv-feb', 'F-2027-004');

    mockPdf.mockRejectedValueOnce(new Error('404'));
    fireEvent.click(button);
    await waitFor(() => expect(toastKeys()).toContain('errors.serverError'));
  });

  it('opens one invoice at a time, loading each detail once', async () => {
    renderPage();
    const card = invoicesCard();
    const feb = await within(card).findByRole('button', { name: 'Février 2027' });
    const jan = within(card).getByRole('button', { name: 'Janvier 2027' });

    fireEvent.click(feb);
    expect(feb).toHaveAttribute('aria-expanded', 'true');
    const febDetail = document.getElementById(feb.getAttribute('aria-controls') as string) as HTMLElement;
    expect(febDetail).toHaveClass('inv-detail');
    expect(febDetail).not.toHaveAttribute('hidden');
    expect(await within(febDetail).findByRole('heading', { name: 'Facture n° F-2027-004' })).toBeInTheDocument();

    fireEvent.click(jan);
    expect(jan).toHaveAttribute('aria-expanded', 'true');
    expect(feb).toHaveAttribute('aria-expanded', 'false');
    expect(febDetail).toHaveAttribute('hidden');

    fireEvent.click(feb);
    expect(await within(febDetail).findByRole('heading', { name: 'Facture n° F-2027-004' })).toBeInTheDocument();
    expect(mockDetail.mock.calls.map(([id]) => id)).toEqual(['inv-feb', 'inv-jan']);

    fireEvent.click(feb);
    expect(feb).toHaveAttribute('aria-expanded', 'false');
  });

  it('detail to pay by transfer: lines, VAT and total, each line\'s donations, the bank details with copy', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    renderPage();
    const card = invoicesCard();
    const jan = await within(card).findByRole('button', { name: 'Janvier 2027' });

    fireEvent.click(jan);
    const detail = document.getElementById(jan.getAttribute('aria-controls') as string) as HTMLElement;
    const invoice = await within(detail).findByRole('table', { name: 'Facture n° F-2027-002' });

    const lines = within(invoice).getAllByRole('row').map((tr) => tr.textContent?.replace(/\s+/g, ' '));
    expect(lines).toEqual([
      'DésignationMontant',
      'Dons encaissés en décembre 2026 non facturés jusqu\'ici (base : 20,00 €)1,60 €',
      '8 % HT des dons encaissés du 01/01 au 31/01/2027 (base : 300,00 €)24,00 €',
      'TVA (20 %)5,12 €',
      'Total TTC30,72 €',
    ]);
    expect(within(invoice).getByText('Total TTC').closest('tr')).toHaveClass('ttc');

    expect(within(detail).getByRole('heading', { name: 'Dons de décembre 2026 non facturés jusqu\'ici' })).toHaveClass('h-sub');
    expect(within(detail).getByRole('heading', { name: 'Dons du mois' })).toHaveClass('h-sub');
    const monthDonations = within(detail).getByRole('table', { name: 'Dons du mois' });
    expect(within(monthDonations).getByText('12/01')).toBeInTheDocument();
    expect(within(monthDonations).getByText('Total des dons (base)').nextElementSibling).toHaveTextContent('300,00 €');

    expect(detail.querySelector('.detail')).not.toHaveClass('single');
    const transfer = within(detail).getByText('Régler par virement');
    expect(transfer.tagName).toBe('SUMMARY');
    expect(within(detail).getByText('Bénéficiaire').nextElementSibling).toHaveTextContent('CommonLink');
    expect(within(detail).getByText('BIC').nextElementSibling).toHaveTextContent('QNTOFRP1XXX');
    expect(within(detail).getByText('Référence').nextElementSibling).toHaveTextContent('F-2027-002');
    expect(within(detail).getByText('Le numéro de la facture sert de référence du virement.')).toHaveClass('how-note');
    expect(detail.querySelector('.detail-note')).toBeNull();

    fireEvent.click(within(detail).getByRole('button', { name: 'Copier l\'IBAN' }));
    await waitFor(() => expect(toastKeys()).toContain('billingIbanCopied'));
    expect(writeText).toHaveBeenCalledWith('FR76 1234 5678 9012');

    fireEvent.click(within(detail).getByRole('button', { name: 'Copier la référence du virement' }));
    await waitFor(() => expect(toastKeys()).toContain('billingReferenceCopied'));
    expect(writeText).toHaveBeenLastCalledWith('F-2027-002');
  });

  it('detail postponed by e-mail 5: « Régler plus tôt par virement » with its deadline', async () => {
    mockDetail.mockImplementation((id: string) => Promise.resolve(id === 'inv-feb' ? {
      ...FEB_DETAIL,
      displayStatus: BillingInvoiceDisplayStatus.POSTPONED,
      transfer: { beneficiary: 'CommonLink', iban: 'FR76 1234 5678 9012', bic: 'QNTOFRP1XXX', reference: 'F-2027-004', deadline: '2027-03-08' },
    } : JAN_DETAIL));
    renderPage();
    const feb = await within(invoicesCard()).findByRole('button', { name: 'Février 2027' });

    fireEvent.click(feb);
    const detail = document.getElementById(feb.getAttribute('aria-controls') as string) as HTMLElement;

    expect((await within(detail).findByText('Régler plus tôt par virement')).tagName).toBe('SUMMARY');
    expect(within(detail).queryByText('Régler par virement')).not.toBeInTheDocument();
    expect(within(detail).getByText(
      'Virement à faire au plus tard le 08/03/2027. Après cette date, le prélèvement part quand même, et nous vous remboursons le virement.',
    )).toHaveClass('how-note');
    expect(detail.querySelector('.detail')).not.toHaveClass('single');
  });

  it('detail without transfer nor contestation: a single column', async () => {
    renderPage();
    const feb = await within(invoicesCard()).findByRole('button', { name: 'Février 2027' });

    fireEvent.click(feb);
    const detail = document.getElementById(feb.getAttribute('aria-controls') as string) as HTMLElement;
    await within(detail).findByRole('heading', { name: 'Facture n° F-2027-004' });

    expect(detail.querySelector('.detail')).toHaveClass('single');
    expect(within(detail).queryByText('Régler par virement')).not.toBeInTheDocument();
  });

  it('contested detail: the note, no bank details', async () => {
    renderPage();
    const dec = await within(invoicesCard()).findByRole('button', { name: 'Décembre 2026' });

    fireEvent.click(dec);
    const detail = document.getElementById(dec.getAttribute('aria-controls') as string) as HTMLElement;

    expect(await within(detail).findByText('Nous ne la prélèverons pas avant de vous avoir répondu.')).toHaveClass('detail-note');
    expect(detail.querySelector('.detail')).not.toHaveClass('single');
    expect(within(detail).queryByText('Régler par virement')).not.toBeInTheDocument();
  });

  it('says so when a detail cannot be loaded, and retries on the next opening', async () => {
    mockDetail.mockRejectedValueOnce(new Error('500'));
    renderPage();
    const feb = await within(invoicesCard()).findByRole('button', { name: 'Février 2027' });

    fireEvent.click(feb);
    const detail = document.getElementById(feb.getAttribute('aria-controls') as string) as HTMLElement;
    expect(await within(detail).findByRole('alert'))
      .toHaveTextContent('Impossible de charger le détail de cette facture. Réessayez dans quelques instants.');

    fireEvent.click(feb);
    fireEvent.click(feb);
    expect(await within(detail).findByRole('heading', { name: 'Facture n° F-2027-004' })).toBeInTheDocument();
  });

  it('no invoice yet: the empty state', async () => {
    mockList.mockResolvedValue(page([]));
    renderPage();

    expect(await within(invoicesCard()).findByText('Aucune facture pour l\'instant.')).toHaveClass('cm-table-empty');
    expect(within(invoicesCard()).queryByRole('table')).not.toBeInTheDocument();
  });

  it('says so when the invoices cannot be loaded', async () => {
    mockList.mockRejectedValue(new Error('500'));
    renderPage();

    expect(await within(invoicesCard()).findByRole('alert'))
      .toHaveTextContent('Impossible de charger vos factures. Réessayez dans quelques instants.');
  });
});
