import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import AssociationProfilePage from '../page';
import { useAccStatusStore } from '@/stores/accStatusStore';
import { PaymentProviderId } from '@/types/paymentProvider';
import { HelloAssoLink, HelloAssoWebhookState } from '@/types/helloasso';
import { DirectDebitMandateTabState, type DirectDebitMandateStateDto } from '@/types/directDebitMandate';

// ── Mocks ────────────────────────────────────────────────────────────────────

vi.mock('next-intl', () => {
  const t = Object.assign((key: string) => key, { rich: (key: string) => key });
  return { useTranslations: () => t, useLocale: () => 'fr' };
});

vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn() }),
  useSearchParams: () => ({ get: () => null, toString: () => '' }),
}));

vi.mock('@/hooks/dashboard/useAssociationProfile', () => ({
  useAssociationProfile: () => ({
    profile: { id: 'uuid-1', name: 'Asso', city: 'Vallauris', verificationStatus: 'VERIFIED', contactEmail: 'a@b.fr', contactName: 'A B' },
    isLoading: false,
    error: null,
    isSuccess: false,
    updateProfile: vi.fn(),
    refreshProfile: vi.fn(),
  }),
}));

const directDebit = vi.hoisted(() => ({ state: null as DirectDebitMandateStateDto | null }));
vi.mock('@/hooks/dashboard/useDirectDebitMandate', () => ({
  useDirectDebitMandate: () => ({
    state: directDebit.state,
    isLoading: directDebit.state === null,
    loadFailed: false,
    refresh: vi.fn(),
    sign: vi.fn(),
    resume: vi.fn(),
    revoke: vi.fn(),
    downloadPdf: vi.fn(),
  }),
}));

// The tab content is tested on its own (DirectDebitMandateTab.test.tsx); the badge helper stays real.
vi.mock('@/components/settings/DirectDebitMandateTab', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/components/settings/DirectDebitMandateTab')>()),
  DirectDebitMandateTab: (props: { associationName: string; headOfficeCity: string }) => (
    <p>test.directDebitTab {props.associationName} {props.headOfficeCity}</p>
  ),
}));

// Signed fiscal mandate: the bank tab is unlocked.
vi.mock('@/hooks/dashboard/useMandate', () => ({
  useMandate: () => ({
    state: { signed: true, mandateDocs: [], blocked: false, receiptPrerequisitesMissing: [] },
    isLoading: false,
    uploadDoc: vi.fn(),
    deleteDoc: vi.fn(),
    sign: vi.fn(),
    revoke: vi.fn(),
    downloadPdf: vi.fn(),
    refresh: vi.fn(),
  }),
}));

vi.mock('@/hooks/mollie/useMollieKycStatus', () => ({
  useMollieKycStatus: () => ({
    connected: false,
    pending: false,
    broken: false,
    onboardingStatus: null,
    canReceivePayments: null,
    dashboardUrl: null,
    canForceComplete: false,
    complementRequested: false,
    lastUpdatedAt: null,
    isLoading: false,
    error: null,
    refresh: vi.fn(),
    forceRefresh: vi.fn(),
  }),
}));

vi.mock('@/components/dashboard/mollie-onboarding/MollieOnboardingFlow', () => ({ default: () => null }));
vi.mock('@/components/dashboard/helloasso-onboarding/HelloAssoOnboardingFlow', () => ({ default: () => null }));
vi.mock('@/components/dashboard/MollieOnboardModal', () => ({ default: () => null }));
vi.mock('@/components/dashboard/MollieInfoModal', () => ({ default: () => null }));
vi.mock('@/components/settings/diffusion/DiffusionTab', () => ({ DiffusionTab: () => null }));
vi.mock('@/components/settings/VerificationTab', () => ({ VerificationTab: () => null }));
vi.mock('@/components/settings/MandateTab', () => ({ MandateTab: () => null }));
vi.mock('@/hooks/auth/useSetPassword', () => ({ useSetPassword: () => ({ onSubmit: vi.fn(), loading: false }) }));
vi.mock('@/stores/authStore', () => ({
  useAuthStore: (sel: (s: { user: { provider: 'EMAIL' } }) => unknown) => sel({ user: { provider: 'EMAIL' } }),
}));
vi.mock('@/components/dashboard/Topbar', () => ({ Topbar: () => null }));
vi.mock('@/components/auth/SetPasswordForm', () => ({ SetPasswordForm: () => null }));

// ── Helpers ──────────────────────────────────────────────────────────────────

const tabButton = (key: string): HTMLElement =>
  screen.getByText((_, el) => el?.tagName === 'BUTTON' && !!el.textContent?.includes(`association.profile.tabs.${key}`));

/** HelloAsso link; [canCollect] decides "Encaissement des dons" done. */
const helloAsso = (canCollect: boolean) => ({
  link: HelloAssoLink.OK,
  notificationUrl: null,
  organizationSlug: 'les-amis',
  canCollect,
  everCompliant: canCollect,
  lastEligibilityCheckAt: null,
  webhook: HelloAssoWebhookState.UNKNOWN,
  clientIdMasked: null,
  linkedAt: null,
  linkedBy: null,
  secretWipedAt: null,
  lastRefreshAt: null,
});

const state = (tab: DirectDebitMandateTabState): DirectDebitMandateStateDto => ({
  state: tab,
  replacementInProgress: false,
  uniqueMandateReference: null,
  maskedIban: null,
  signedOn: null,
  signerName: null,
  signerRole: null,
  signaturePlace: null,
  lapsesOn: null,
  lastDebitOn: null,
  revokedOn: null,
  pdfAvailable: false,
  collectSuspended: false,
  pendingRequest: null,
  lastSignerName: null,
  lastSignerRole: null,
  creditorName: 'CommonLink SAS',
  creditorIdentifier: 'FR77ZZZ8B4614',
  revocable: true,
  revocationBlockedBy: null,
  revokedByAssociation: false,
  invoicesToPayByTransfer: false,
  nonPaymentSuspendedOn: null,
  dueInvoicesDebitOn: null,
});

function renderPage(canCollect: boolean) {
  useAccStatusStore.setState({ paymentProvider: PaymentProviderId.HELLOASSO, bankResolved: true, helloasso: helloAsso(canCollect) });
  render(<AssociationProfilePage />);
}

// ── Tests ────────────────────────────────────────────────────────────────────

describe('"Mandat de prélèvement" tab — unlock and badge (SEPA mandate sprint S6.2)', () => {
  beforeEach(() => {
    window.localStorage.clear();
    window.sessionStorage.clear();
    directDebit.state = state(DirectDebitMandateTabState.NONE);
  });

  it('stays locked until "Encaissement des dons" is done, the server rule of the signature request', () => {
    renderPage(false);

    const tab = tabButton('debitMandate');
    expect(tab).toBeDisabled();
    expect(tab).toHaveTextContent('🔒');
    expect(tab).toHaveAttribute('title', 'association.profile.tabs.locked');
  });

  it('unlocks once donations can be collected and opens the tab with the association name and head office city', () => {
    renderPage(true);

    const tab = tabButton('debitMandate');
    expect(tab).toBeEnabled();
    expect(tab).toHaveTextContent('🏦');
    fireEvent.click(tab);
    expect(screen.getByText('test.directDebitTab Asso Vallauris')).toBeInTheDocument();
  });

  it('sits between "Encaissement des dons" and "Diffusion", as in maquette 7', () => {
    renderPage(true);

    const labels = Array.from(document.querySelectorAll('.set-tabs .set-tab')).map((b) => b.textContent ?? '');
    const bank = labels.findIndex((l) => l.includes('tabs.bank'));
    const debit = labels.findIndex((l) => l.includes('tabs.debitMandate'));
    const diffusion = labels.findIndex((l) => l.includes('tabs.diffusion'));
    expect(bank).toBeLessThan(debit);
    expect(debit).toBeLessThan(diffusion);
  });

  it('keeps "Diffusion" unlocked by "Encaissement des dons", never chained to the direct debit mandate', () => {
    renderPage(true);

    expect(tabButton('diffusion')).toBeEnabled();
  });

  it.each([
    [DirectDebitMandateTabState.NONE, 'notSigned', null],
    [DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, 'signing', 'pending'],
    [DirectDebitMandateTabState.ACTIVE, 'active', 'ok'],
    [DirectDebitMandateTabState.LAPSED, 'lapsed', 'pending'],
    [DirectDebitMandateTabState.REVOKED, 'revoked', 'err'],
  ])('shows the %s state as the %s badge', (tab, label, tone) => {
    directDebit.state = state(tab);
    renderPage(true);

    const badge = tabButton('debitMandate').querySelector('.set-tab-badge');
    expect(badge).toHaveTextContent(`association.profile.tabs.debitMandateBadge.${label}`);
    expect(badge?.className).toBe(tone ? `set-tab-badge ${tone}` : 'set-tab-badge');
  });

  it('shows no badge while the state is not read', () => {
    directDebit.state = null;
    renderPage(true);

    expect(tabButton('debitMandate').querySelector('.set-tab-badge')).toBeNull();
  });
});
