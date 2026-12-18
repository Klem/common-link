'use client';

import { useState, useCallback, useEffect, useRef } from 'react';
import { useTranslations } from 'next-intl';
import { useSearchParams } from 'next/navigation';
import { useForm } from 'react-hook-form';
import type { Path, RegisterOptions } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import { z } from 'zod';
import { useAuthStore } from '@/stores/authStore';
import { useToastStore } from '@/stores/toastStore';
import { useAssociationProfile } from '@/hooks/dashboard/useAssociationProfile';
import { useMollieKycStatus } from '@/hooks/mollie/useMollieKycStatus';
import { useAccStatusStore } from '@/stores/accStatusStore';
import { PaymentProviderId } from '@/types/paymentProvider';
import HelloAssoOnboardingFlow from '@/components/dashboard/helloasso-onboarding/HelloAssoOnboardingFlow';
import { canCollectDonations, helloAssoTabBadge } from '@/components/dashboard/helloasso-onboarding/helloAssoFlow';
import { Topbar } from '@/components/dashboard/Topbar';
import { SetPasswordForm } from '@/components/auth/SetPasswordForm';
import MollieOnboardModal from '@/components/dashboard/MollieOnboardModal';
import MollieInfoModal from '@/components/dashboard/MollieInfoModal';
import MollieOnboardingFlow from '@/components/dashboard/mollie-onboarding/MollieOnboardingFlow';
import { bankTabBadge } from '@/components/dashboard/mollie-onboarding/onboardingFlow';
import { forceCompleteMollieOnboarding } from '@/lib/api/mollie-connect';
import { MollieOnboardingStatus } from '@/types/mollie-connect';
import { useSetPassword } from '@/hooks/auth/useSetPassword';
import { VerificationTab } from '@/components/settings/VerificationTab';
import { MandateTab } from '@/components/settings/MandateTab';
import { DirectDebitMandateTab, directDebitTabBadge } from '@/components/settings/DirectDebitMandateTab';
import { DiffusionTab } from '@/components/settings/diffusion/DiffusionTab';
import { useMandate } from '@/hooks/dashboard/useMandate';
import { useDirectDebitMandate } from '@/hooks/dashboard/useDirectDebitMandate';
import { useDebouncedPatchSave } from '@/hooks/campaign/useDebouncedSave';
import { VerificationStatus } from '@/types/association';
import type {
  AssociationProfileDto,
  UpdateAssociationProfileRequest,
} from '@/types/association';

// ─── Schema ──────────────────────────────────────────────────────────────────

const CURRENT_YEAR = new Date().getFullYear();

/** Exactly 9 digits: mirror of the backend `SIREN_REGEX`. */
const SIREN_PATTERN = /^[0-9]{9}$/;

/**
 * @return the association's identifier when it is a SIREN (trimmed, 9 digits), null for an RNA. Mirror of the backend
 *   `isSiren`: such an association may only record that SIREN (`AssociationSirenRules`, billing sprint F2 bis).
 */
const sirenOfIdentifier = (identifier: string | null | undefined): string | null => {
  const trimmed = identifier?.trim() ?? '';
  return SIREN_PATTERN.test(trimmed) ? trimmed : null;
};

const profileSchema = z.object({
  contactName: z
    .string()
    .optional()
    .refine((v) => !v || v.length >= 2, 'dashboard.association.profile.errors.contactNameMin'),
  siren: z
    .string()
    .optional()
    // Optional, exactly 9 digits — mirror of the backend `SIREN_REGEX` (billing sprint F2: the SIREN is the
    // Qonto client's identifier and e-invoicing address). Empty = no change: the API never erases a SIREN.
    .refine((v) => !v || SIREN_PATTERN.test(v), 'dashboard.association.profile.errors.sirenFormat'),
  creationYear: z
    .number()
    .int()
    .min(1800, 'dashboard.association.profile.errors.creationYearMin')
    .max(CURRENT_YEAR, 'dashboard.association.profile.errors.creationYearMax')
    .optional()
    .or(z.nan().transform(() => undefined)),
  contactEmail: z
    .string()
    .optional()
    .refine((v) => !v || z.string().email().safeParse(v).success, 'dashboard.association.profile.errors.contactEmailFormat'),
  phone: z
    .string()
    .optional()
    .refine((v) => !v || /^[0-9 +().\-]{6,20}$/.test(v), 'dashboard.association.profile.errors.phoneFormat'),
  // Qonto's billing address limits (street 250, city 50), mirrored by the backend @Size (rule 8).
  addressLine1: z.string().max(250, 'dashboard.association.profile.errors.addressMax').optional(),
  // Mirrors of the backend `UpdateAssociationProfileRequest` constraints (rule 8).
  postalCode: z
    .string()
    .optional()
    .refine((v) => !v || /^\d{5}$/.test(v), 'dashboard.association.profile.errors.postalCodeFormat'),
  city: z.string().max(50, 'dashboard.association.profile.errors.cityMax').optional(),
  legalObject: z.string().max(2000).optional(),
});

type ProfileFormData = z.infer<typeof profileSchema>;

/** Empty form — baseline before the profile arrives. */
const EMPTY_PROFILE_FORM: ProfileFormData = {
  contactName: '',
  siren: '',
  creationYear: undefined,
  contactEmail: '',
  phone: '',
  addressLine1: '',
  postalCode: '',
  city: '',
  legalObject: '',
};

/**
 * Maps the server profile onto the form fields. The SIREN of an association identified by its SIREN is that
 * identifier, the only value the API accepts for it.
 */
function toFormData(profile: AssociationProfileDto): ProfileFormData {
  return {
    contactName: profile.contactName ?? '',
    siren: sirenOfIdentifier(profile.identifier) ?? profile.siren ?? '',
    creationYear: profile.creationYear ?? undefined,
    contactEmail: profile.contactEmail ?? '',
    phone: profile.phone ?? '',
    addressLine1: profile.addressLine1 ?? '',
    postalCode: profile.postalCode ?? '',
    city: profile.city ?? '',
    legalObject: profile.legalObject ?? '',
  };
}

const SettingsTab = {
  INFOS: 'infos',
  VERIF: 'verif',
  BANK: 'bank',
  MANDATE: 'mandate',
  DEBIT_MANDATE: 'debitMandate',
  DIFFUSION: 'diffusion',
} as const;
type SettingsTab = typeof SettingsTab[keyof typeof SettingsTab];

const SETTINGS_TABS: readonly SettingsTab[] = Object.values(SettingsTab);

/** @return the tab named by `value`, or null when it is not a known tab. */
const parseSettingsTab = (value: string | null): SettingsTab | null =>
  SETTINGS_TABS.find((tab) => tab === value) ?? null;

const tabStorageKey = (associationId: string) => `cl.associationProfile.activeTab.${associationId}`;

/** sessionStorage flag: the "not required to draft campaigns" notice was closed in this session. */
const SETUP_NOTICE_DISMISSED_KEY = 'cl.associationProfile.setupNoticeDismissed';

/** Last visited tab of an association; storage may be unavailable, so any failure yields null. */
function readStoredTab(associationId: string | undefined): SettingsTab | null {
  if (!associationId) return null;
  try {
    return parseSettingsTab(window.localStorage.getItem(tabStorageKey(associationId)));
  } catch {
    return null;
  }
}

/** Remembers the last visited tab; a convenience only, failures are ignored. */
function storeTab(associationId: string | undefined, tab: SettingsTab): void {
  if (!associationId) return;
  try {
    window.localStorage.setItem(tabStorageKey(associationId), tab);
  } catch {
    // Persistence is a convenience only.
  }
}

const PROVIDER_KEYS = {
  GOOGLE: 'association.profile.security.google',
  EMAIL: 'association.profile.security.email',
  MAGIC_LINK: 'association.profile.security.magicLink',
} as const;

// ─── Page ─────────────────────────────────────────────────────────────────────

export default function AssociationProfilePage() {
  const t = useTranslations('dashboard');
  const user = useAuthStore((s) => s.user);
  const { profile, isLoading, updateProfile, refreshProfile } = useAssociationProfile();
  const { addToast } = useToastStore();
  const searchParams = useSearchParams();
  const [activeTab, setActiveTab] = useState<SettingsTab>('infos');
  const [verifStatus, setVerifStatus] = useState<VerificationStatus | null>(null);
  const [showPasswordModal, setShowPasswordModal] = useState(false);
  const [showMollieModal, setShowMollieModal] = useState(false);
  const [showMollieInfoModal, setShowMollieInfoModal] = useState(false);
  const [mollieInterrupted, setMollieInterrupted] = useState(false);
  const mollieKyc = useMollieKycStatus();
  // Provider-neutral status written dashboard-wide by AssociationStatusSync; null while it loads.
  const paymentProvider = useAccStatusStore((s) => s.paymentProvider);
  const helloAssoStatus = useAccStatusStore((s) => s.helloasso);
  // False until the payment status has been read once: the provider, hence the bank predicate, is unknown until then.
  const paymentResolved = useAccStatusStore((s) => s.bankResolved);
  const isHelloAsso = paymentProvider === PaymentProviderId.HELLOASSO;
  const helloAssoBadge = helloAssoTabBadge(helloAssoStatus);
  const {
    connected: mollieConnected,
    pending: molliePending,
    broken: mollieBroken,
    onboardingStatus,
    canReceivePayments,
    isLoading: mollieLoading,
    refresh: refreshMollie,
    forceRefresh: forceRefreshMollie,
  } = mollieKyc;
  const {
    state: mandateState,
    isLoading: mandateLoading,
    uploadDoc,
    deleteDoc,
    sign,
    revoke,
    downloadPdf,
    refresh: refreshMandate,
  } = useMandate();
  const directDebit = useDirectDebitMandate();
  // « Signer un nouveau mandat de prélèvement » of the Billing screen (`?tab=debitMandate&sign=1`): the signer form of
  // a revoked mandate, opened once; `sign` is then dropped from the URL so no re-read or reload reopens it.
  const [openSignerForm, setOpenSignerForm] = useState(false);
  const handleSignerFormOpened = useCallback(() => {
    setOpenSignerForm(false);
    const params = new URLSearchParams(window.location.search);
    if (!params.has('sign')) return;
    params.delete('sign');
    const query = params.toString();
    window.history.replaceState(null, '', `${window.location.pathname}${query ? `?${query}` : ''}`);
  }, []);
  const directDebitBadge = directDebitTabBadge(directDebit.state);

  // ─── Sequential tab locking ────────────────────────────────────────────────
  // Each tab unlocks once its DIRECT prerequisite is done (= the condition of the
  // prerequisite's "ok" badge, so that lock and badge never diverge).
  const verifDone = (verifStatus ?? profile?.verificationStatus) === VerificationStatus.VERIFIED;
  /** The association is identified by a SIREN: the SIREN field holds it and cannot change (`AssociationSirenRules`). */
  const identifierIsSiren = sirenOfIdentifier(profile?.identifier) !== null;
  /**
   * The SIREN is frozen when the identifier is a SIREN, or once set on a verified association (mirror of
   * `AssociationSirenRules`).
   */
  const sirenLocked = identifierIsSiren || (verifDone && !!profile?.siren);
  const mandateDone = mandateState?.signed === true;
  // Contact name and email are frozen as soon as the Mollie KYC is *started* — they are sent to Mollie
  // when the client-link is created, before the OAuth callback (which alone creates the MollieConnection). A
  // still-live OAuth state (`pending`) is therefore enough to lock. Mirror of `OnboardingGateService.isMollieKycStarted`.
  const contactLocked = mollieConnected === true || molliePending === true;
  // Same predicate as the backend gate (provider readiness READY = `BankSetupStatus.COMPLETED`): Mollie
  // `MollieConnection.canCollectDonations`, HelloAsso link ACTIVE and able to collect. A widget cannot work on an
  // unpublished campaign, so unlocking the widget must never be more permissive than publishing.
  const bankDone = isHelloAsso
    ? canCollectDonations(helloAssoStatus)
    : Boolean(
      mollieConnected && !mollieBroken && onboardingStatus === MollieOnboardingStatus.COMPLETED && canReceivePayments,
    );
  // Bank state not known yet: payment status unread, or (Mollie) its KYC status still loading.
  const bankLoading = !paymentResolved || (!isHelloAsso && mollieLoading);
  const tabUnlocked: Record<SettingsTab, boolean> = {
    infos: true,
    verif: true,
    mandate: verifDone || (verifStatus ?? profile?.verificationStatus) === VerificationStatus.PENDING,
    bank: mandateDone,
    // SEPA direct debit mandate: after "Encaissement des dons" (decision 11), the same predicate as the backend's
    // `OnboardingGateService.requireBankReady` on the signature request (rule 8).
    debitMandate: bankDone,
    // Widget, landing page and HTML page serve the same donation form on the same published
    // campaign: a more permissive gate would show codes answering 409. Not chained to the direct debit
    // mandate (S6.2 arbitrage 3): publication is gated by the server and PrePublishModal.
    diffusion: bankDone,
  };

  // "Not required to draft campaigns" notice: shown until the bank setup is COMPLETED (the last gate
  // before publishing), dismissable for the browser session. Read after mount — sessionStorage is
  // client-only — and hidden while the bank state loads so a done association never sees it flash.
  const [setupNoticeDismissed, setSetupNoticeDismissed] = useState(true);
  useEffect(() => {
    try {
      setSetupNoticeDismissed(sessionStorage.getItem(SETUP_NOTICE_DISMISSED_KEY) === '1');
    } catch {
      setSetupNoticeDismissed(false);
    }
  }, []);
  const dismissSetupNotice = () => {
    setSetupNoticeDismissed(true);
    try {
      sessionStorage.setItem(SETUP_NOTICE_DISMISSED_KEY, '1');
    } catch {
      // Storage blocked: the notice stays hidden until the next page load.
    }
  };
  const showSetupNotice = !setupNoticeDismissed && !bankLoading && !bankDone;

  // Deep-link ?tab=: activates the requested tab only if it is unlocked, and only once the data has
  // loaded (otherwise an already onboarded user would be sent back to "infos" on the first render,
  // while the flags are still false). Applied once per query string (decision R9): a lock flag that
  // changes later (e.g. bankDone flipping during the bank tab's background refresh) must not move the
  // user away from the tab they are on. A new query string (client navigation) is applied again.
  const appliedDeepLink = useRef<string | null>(null);
  // Remembers the active tab, but only once the restore above has run: persisting the initial
  // 'infos' would overwrite the stored tab before it is read.
  const tabRestored = useRef(false);
  useEffect(() => {
    if (tabRestored.current) storeTab(profile?.id, activeTab);
  }, [activeTab, profile?.id]);
  useEffect(() => {
    if (isLoading || mandateLoading || bankLoading) return;
    const query = searchParams.toString();
    if (appliedDeepLink.current === query) return;
    appliedDeepLink.current = query;
    // An explicit ?tab= wins; otherwise the last visited tab is restored (e.g. after a page reload).
    const tab = parseSettingsTab(searchParams.get('tab')) ?? readStoredTab(profile?.id);
    if (tab) setActiveTab(tabUnlocked[tab] ? tab : 'infos');
    if (tab === SettingsTab.DEBIT_MANDATE && tabUnlocked.debitMandate && searchParams.get('sign') === '1') {
      setOpenSignerForm(true);
    }
    tabRestored.current = true;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [searchParams, isLoading, mandateLoading, bankLoading, verifDone, mandateDone, bankDone]);

  // The OAuth popup closed (success, error or manual close): ask the server to re-read Mollie now.
  const handleMolliePopupClosed = useCallback(async () => {
    setMollieInterrupted(true);
    await forceRefreshMollie({ silent: true });
  }, [forceRefreshMollie]);

  // DEV/STAGING only — simulates a Mollie KYC validation (button gated by mollieCanForceComplete).
  const handleMollieForceComplete = useCallback(async () => {
    try {
      await forceCompleteMollieOnboarding();
    } finally {
      await refreshMollie();
    }
  }, [refreshMollie]);

  // First Mollie connection: contact name and email are sent to Mollie with the client link, so they
  // must be filled in (Infos tab) before the connection modal opens.
  const handleMollieConnect = useCallback(() => {
    if (!profile?.contactEmail) {
      addToast('error', 'mollieErrorMissingContactEmail');
      return;
    }
    if (!profile?.contactName) {
      addToast('error', 'mollieErrorMissingContactName');
      return;
    }
    setShowMollieModal(true);
  }, [profile?.contactEmail, profile?.contactName, addToast]);

  const { onSubmit: submitPassword, loading: passwordLoading } = useSetPassword();

  const {
    register,
    handleSubmit,
    reset,
    trigger,
    getValues,
    formState: { isDirty, isSubmitting, errors },
  } = useForm<ProfileFormData>({
    resolver: zodResolver(profileSchema),
    // `defaultValues` (not `values`): a reactive re-sync on `profile` would
    // overwrite the characters typed during an in-flight autosave. The form
    // is hydrated only once, on the first profile received.
    defaultValues: EMPTY_PROFILE_FORM,
  });

  const hydrated = useRef(false);
  useEffect(() => {
    if (!profile || hydrated.current) return;
    hydrated.current = true;
    reset(toFormData(profile));
  }, [profile, reset]);

  /**
   * Debounced autosave (800 ms) — same contract as `CampaignInfoTab`:
   * merged patches, confirmation toast, flush on unmount. The mandate state is re-read after each
   * save: its receipt prerequisites (legal object, head-office address) come from these fields.
   * `reset(getValues())` moves the `isDirty` baseline to the current values without touching
   * the input in progress — but only when the whole form is valid. Rebasing while another
   * field is invalid would clear its error message and install its invalid value as the
   * reference: `isDirty` would fall back to false, the Save button would turn off
   * and the faulty input would never be sent.
   */
  const errorsRef = useRef(errors);
  errorsRef.current = errors;

  const { schedule, cancel } = useDebouncedPatchSave<UpdateAssociationProfileRequest>(
    async (patch) => {
      const saved = await updateProfile(patch, true);
      // A refused save (e.g. a SIREN already registered) already shows its own error toast: the refused value must
      // neither become the clean baseline nor be announced as saved.
      if (saved && Object.keys(errorsRef.current).length === 0) reset(getValues());
      if (saved) addToast('success', 'profileUpdated');
      await refreshMandate();
    },
  );

  /**
   * Wraps `register` to schedule an autosave after each keystroke.
   * The patch is only scheduled if the field passes its zod validation: a half-typed
   * SIREN must not be sent as a PATCH (the backend would refuse it with a 422).
   */
  const autosave = <K extends Path<ProfileFormData>>(
    name: K,
    options?: RegisterOptions<ProfileFormData, K>,
  ) => {
    const registered = register(name, options);
    return {
      ...registered,
      onChange: async (event: Parameters<typeof registered.onChange>[0]) => {
        await registered.onChange(event);
        if (!(await trigger(name))) return;
        const value = getValues(name);
        const normalized =
          value === '' || (typeof value === 'number' && Number.isNaN(value)) ? undefined : value;
        schedule({ [name]: normalized } as Partial<UpdateAssociationProfileRequest>);
      },
    };
  };

  const onSubmit = handleSubmit(async (data) => {
    cancel();
    const saved = await updateProfile({
      contactName: data.contactName || undefined,
      siren: data.siren || undefined,
      creationYear: data.creationYear,
      contactEmail: data.contactEmail || undefined,
      phone: data.phone || undefined,
      addressLine1: data.addressLine1 || undefined,
      postalCode: data.postalCode || undefined,
      city: data.city || undefined,
      legalObject: data.legalObject || undefined,
    });
    // A refused save keeps the form dirty, so the Save button stays available.
    if (saved) reset(data);
    await refreshMandate();
  });

  const handlePasswordSubmit = async (password: string): Promise<void> => {
    await submitPassword(password);
    setShowPasswordModal(false);
  };

  if (!user) return null;

  return (
    <div>
      <Topbar title={t('association.profile.title')} />
      <div className="page">
        {/* ── Page header ──────────────────────────────────────────────────── */}
        <div className="page-head">
          <div>
            <h1>{t('association.profile.title')}</h1>
            <p>{t('association.profile.subtitle')}</p>
          </div>
          {/* None of these settings gates campaign drafting — only publishing and collecting funds. */}
          {showSetupNotice && (
            <div role="note" className="alert alert-info profile-setup-notice">
              <span className="alert-icon" aria-hidden="true">ℹ️</span>
              <div>
                <strong>{t('association.profile.setupNotice.title')}</strong>{' '}
                {t('association.profile.setupNotice.text')}
              </div>
              <button
                type="button"
                className="alert-close"
                aria-label={t('association.profile.setupNotice.close')}
                onClick={dismissSetupNotice}
              >
                ×
              </button>
            </div>
          )}
        </div>

        {/* ── Settings sub-tabs ────────────────────────────────────────────── */}
        <div className="set-tabs">
          <button
            className={`set-tab${activeTab === 'infos' ? ' active' : ''}`}
            onClick={() => setActiveTab('infos')}
          >
            📋 {t('association.profile.tabs.infos')}
          </button>
          <button
            className={`set-tab${activeTab === 'verif' ? ' active' : ''}`}
            onClick={() => setActiveTab('verif')}
          >
            ✓ {t('association.profile.tabs.verif')}{' '}
            <span className={`set-tab-badge${
              (verifStatus ?? profile?.verificationStatus) === VerificationStatus.VERIFIED ? ' ok' :
              (verifStatus ?? profile?.verificationStatus) === VerificationStatus.PENDING ? ' pending' : ''
            }`}>
              {(verifStatus ?? profile?.verificationStatus) === VerificationStatus.VERIFIED
                ? t('association.profile.tabs.verifBadge.ok')
                : (verifStatus ?? profile?.verificationStatus) === VerificationStatus.PENDING
                ? t('association.profile.tabs.verifBadge.pending')
                : (verifStatus ?? profile?.verificationStatus) === VerificationStatus.REJECTED
                ? t('association.profile.tabs.verifBadge.rejected')
                : t('association.profile.tabs.verifBadge.todo')}
            </span>
          </button>
          <button
            className={`set-tab${activeTab === 'mandate' ? ' active' : ''}${tabUnlocked.mandate ? '' : ' locked'}`}
            onClick={() => tabUnlocked.mandate && setActiveTab('mandate')}
            disabled={!tabUnlocked.mandate}
            title={tabUnlocked.mandate ? undefined : t('association.profile.tabs.locked')}
          >
            {tabUnlocked.mandate ? '🧾' : '🔒'} {t('association.profile.tabs.mandate')}{' '}
            <span
              className={`set-tab-badge${
                mandateState?.signed
                  ? ' ok'
                  : !mandateState?.blocked && mandateState?.mandateDocs.filter((d) => d.uploaded).length === 2
                  ? ' pending'
                  : ''
              }`}
            >
              {mandateState?.signed
                ? t('association.profile.tabs.mandateBadge.active')
                : !mandateState?.blocked && mandateState?.mandateDocs.filter((d) => d.uploaded).length === 2
                ? t('association.profile.tabs.mandateBadge.readyToSign')
                : t('association.profile.tabs.mandateBadge.notSigned')}
            </span>
          </button>
          <button
            className={`set-tab${activeTab === 'bank' ? ' active' : ''}${tabUnlocked.bank ? '' : ' locked'}`}
            onClick={() => tabUnlocked.bank && setActiveTab('bank')}
            disabled={!tabUnlocked.bank}
            title={tabUnlocked.bank ? undefined : t('association.profile.tabs.locked')}
          >
            {tabUnlocked.bank ? '💳' : '🔒'} {t('association.profile.tabs.bank')}{' '}
            {paymentProvider === PaymentProviderId.HELLOASSO ? (
              // HelloAsso: label and colour both follow the link state (brief §2.1).
              <span className={`set-tab-badge${helloAssoBadge.tone ? ` ${helloAssoBadge.tone}` : ''}`}>
                {t(`association.profile.tabs.helloAssoBadge.${helloAssoBadge.label}`)}
              </span>
            ) : (
              /* Only the label follows the onboarding state (Q7); the `ok` class stays strictly `bankDone`. */
              <span className={`set-tab-badge${bankDone ? ' ok' : ''}`}>
                {t(`association.profile.tabs.bankBadge.${bankTabBadge({
                  connected: mollieConnected,
                  broken: mollieBroken,
                  onboardingStatus,
                  canReceivePayments,
                  bankDone,
                })}`)}
              </span>
            )}
          </button>
          <button
            className={`set-tab${activeTab === 'debitMandate' ? ' active' : ''}${tabUnlocked.debitMandate ? '' : ' locked'}`}
            onClick={() => tabUnlocked.debitMandate && setActiveTab('debitMandate')}
            disabled={!tabUnlocked.debitMandate}
            title={tabUnlocked.debitMandate ? undefined : t('association.profile.tabs.locked')}
          >
            {tabUnlocked.debitMandate ? '🏦' : '🔒'} {t('association.profile.tabs.debitMandate')}
            {directDebitBadge && (
              <>
                {' '}
                <span className={`set-tab-badge${directDebitBadge.tone ? ` ${directDebitBadge.tone}` : ''}`}>
                  {t(`association.profile.tabs.debitMandateBadge.${directDebitBadge.label}`)}
                </span>
              </>
            )}
          </button>
          <button
            className={`set-tab${activeTab === 'diffusion' ? ' active' : ''}${tabUnlocked.diffusion ? '' : ' locked'}`}
            onClick={() => tabUnlocked.diffusion && setActiveTab('diffusion')}
            disabled={!tabUnlocked.diffusion}
            title={tabUnlocked.diffusion ? undefined : t('association.profile.tabs.locked')}
          >
            {tabUnlocked.diffusion ? '🌐' : '🔒'} {t('association.profile.tabs.diffusion')}
          </button>
        </div>

        {/* ══ Tab: Information ═════════════════════════════════════════════ */}
        {activeTab === 'infos' && (
          <div className="set-tab-content active">
            <div className="card no-hover">
              <div className="card-h">
                <h3>{t('association.profile.infos.title')}</h3>
              </div>
              <div className="card-b">
                {isLoading ? (
                  <p className="profile-loading">
                    {t('association.profile.loading')}
                  </p>
                ) : (
                  <form onSubmit={onSubmit} noValidate>
                    {/* Row 1: Name (read-only) | RNA number */}
                    <div className="frow">
                      <div className="fg">
                        <label className="fl">{t('association.profile.name')}</label>
                        <input className="fi" type="text" value={profile?.name ?? ''} disabled />
                        <p className="fhint">{t('association.profile.readOnly.permanent')}</p>
                      </div>
                      <div className="fg">
                        <label htmlFor="siren" className="fl">
                          {t('association.profile.siren')}
                        </label>
                        <input
                          id="siren"
                          type="text"
                          className="fi"
                          inputMode="numeric"
                          maxLength={9}
                          placeholder="123456789"
                          // Locked when the identifier is a SIREN (prefilled with it). Otherwise a verified association
                          // may add its SIREN while it has none; once set, it is locked.
                          disabled={sirenLocked}
                          {...autosave('siren')}
                        />
                        {identifierIsSiren && (
                          <p className="fhint">{t('association.profile.readOnly.sirenIsIdentifier')}</p>
                        )}
                        {sirenLocked && !identifierIsSiren && (
                          <p className="fhint">{t('association.profile.readOnly.verified')}</p>
                        )}
                        {verifDone && !sirenLocked && (
                          <p className="fhint">{t('association.profile.sirenFinalOnceSaved')}</p>
                        )}
                        {errors.siren && (
                          <p className="fhint error">{t(errors.siren.message as Parameters<typeof t>[0])}</p>
                        )}
                      </div>
                    </div>

                    {/* Row 2: SIRET (read-only) | Year of creation */}
                    <div className="frow">
                      <div className="fg">
                        <label className="fl">{t('association.profile.identifier')}</label>
                        <input className="fi" type="text" value={profile?.identifier ?? ''} disabled />
                        <p className="fhint">{t('association.profile.readOnly.permanent')}</p>
                      </div>
                      <div className="fg">
                        <label htmlFor="creationYear" className="fl">
                          {t('association.profile.creationYear')}
                        </label>
                        <input
                          id="creationYear"
                          type="number"
                          className="fi"
                          min={1800}
                          max={CURRENT_YEAR}
                          disabled={verifDone}
                          {...autosave('creationYear', { valueAsNumber: true })}
                        />
                        {verifDone && (
                          <p className="fhint">{t('association.profile.readOnly.verified')}</p>
                        )}
                        {errors.creationYear && (
                          <p className="fhint error">{t(errors.creationYear.message as Parameters<typeof t>[0])}</p>
                        )}
                      </div>
                    </div>

                    {/* Row 3: Contact name * | Contact email * */}
                    <div className="frow">
                      <div className="fg">
                        <label htmlFor="contactName" className="fl">
                          {t('association.profile.contactName')}<span className="text-red-500 ml-0.5">*</span>{' '}
                          <span className="tip" data-tip={t('association.profile.contactNameTip')}>?</span>
                        </label>
                        <input
                          id="contactName"
                          type="text"
                          className="fi"
                          placeholder={t('association.profile.contactNamePlaceholder')}
                          disabled={contactLocked}
                          {...autosave('contactName')}
                        />
                        {contactLocked && (
                          <p className="fhint">{t('association.profile.readOnly.mollieCompleted')}</p>
                        )}
                        {errors.contactName && (
                          <p className="fhint error">{t(errors.contactName.message as Parameters<typeof t>[0])}</p>
                        )}
                      </div>
                      <div className="fg">
                        <label htmlFor="contactEmail" className="fl">
                          {t('association.profile.contactEmail')}<span className="text-red-500 ml-0.5">*</span>{' '}
                          <span className="tip" data-tip={t('association.profile.contactEmailTip')}>?</span>
                        </label>
                        <input
                          id="contactEmail"
                          type="email"
                          className="fi"
                          disabled={contactLocked}
                          {...autosave('contactEmail')}
                        />
                        {contactLocked && (
                          <p className="fhint">{t('association.profile.readOnly.mollieCompleted')}</p>
                        )}
                        {errors.contactEmail && (
                          <p className="fhint error">{t(errors.contactEmail.message as Parameters<typeof t>[0])}</p>
                        )}
                      </div>
                    </div>

                    {/* Row 4: Phone */}
                    <div className="frow">
                      <div className="fg">
                        <label htmlFor="phone" className="fl">
                          {t('association.profile.phone')}
                        </label>
                        <input
                          id="phone"
                          type="tel"
                          className="fi"
                          {...autosave('phone')}
                        />
                        {errors.phone && (
                          <p className="fhint error">{t(errors.phone.message as Parameters<typeof t>[0])}</p>
                        )}
                      </div>
                    </div>

                    {/* Row 5: Head-office street address (full width) */}
                    <div className="frow">
                      <div className="fg" style={{ flex: '1 1 100%' }}>
                        <label htmlFor="addressLine1" className="fl">
                          {t('association.profile.addressLine1')}
                        </label>
                        <input
                          id="addressLine1"
                          type="text"
                          className="fi"
                          maxLength={250}
                          placeholder={t('association.profile.addressLine1Placeholder')}
                          {...autosave('addressLine1')}
                        />
                        {errors.addressLine1 && (
                          <p className="fhint error">{t(errors.addressLine1.message as Parameters<typeof t>[0])}</p>
                        )}
                      </div>
                    </div>

                    {/* Row 6: Head-office postal code | city */}
                    <div className="frow">
                      <div className="fg">
                        <label htmlFor="postalCode" className="fl">
                          {t('association.profile.postalCode')}
                        </label>
                        <input
                          id="postalCode"
                          type="text"
                          inputMode="numeric"
                          className="fi"
                          maxLength={5}
                          placeholder="75009"
                          {...autosave('postalCode')}
                        />
                        {errors.postalCode && (
                          <p className="fhint error">{t(errors.postalCode.message as Parameters<typeof t>[0])}</p>
                        )}
                      </div>
                      <div className="fg">
                        <label htmlFor="city" className="fl">
                          {t('association.profile.city')}
                        </label>
                        <input
                          id="city"
                          type="text"
                          className="fi"
                          maxLength={50}
                          placeholder="Paris"
                          {...autosave('city')}
                        />
                        {errors.city && (
                          <p className="fhint error">{t(errors.city.message as Parameters<typeof t>[0])}</p>
                        )}
                      </div>
                    </div>

                    {/* Row 7: Legal object (full width) */}
                    <div className="frow">
                      <div className="fg" style={{ flex: '1 1 100%' }}>
                        <label htmlFor="legalObject" className="fl">
                          {t('association.profile.legalObject')}
                        </label>
                        <input
                          id="legalObject"
                          type="text"
                          className="fi"
                          placeholder={t('association.profile.legalObjectPlaceholder')}
                          {...autosave('legalObject')}
                        />
                      </div>
                    </div>

                    <div className="frow-actions">
                      <button
                        type="button"
                        onClick={() => reset()}
                        disabled={!isDirty}
                        className="btn btn-secondary btn-sm"
                      >
                        {t('association.profile.cancel')}
                      </button>
                      <button
                        type="submit"
                        disabled={!isDirty || isSubmitting}
                        className="btn btn-primary btn-sm"
                      >
                        {t('association.profile.save')}
                      </button>
                    </div>
                  </form>
                )}
              </div>
            </div>

            {/* Security card */}
            <div className="card no-hover">
              <div className="card-h">
                <h3>{t('association.profile.security.title')}</h3>
              </div>
              <div className="card-b">
                <div className="security-row">
                  <div>
                    <p className="fl">{t('association.profile.security.loginMethod')}</p>
                    <p className="security-value">
                      {t(PROVIDER_KEYS[user.provider] as Parameters<typeof t>[0])}
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() => setShowPasswordModal(true)}
                    className="btn btn-secondary btn-sm"
                  >
                    {t('association.profile.security.changePassword')}
                  </button>
                </div>
              </div>
            </div>
          </div>
        )}

        {/* ══ Tab: Verification ════════════════════════════════════════════ */}
        {activeTab === 'verif' && (
          <div className="set-tab-content active">
            <VerificationTab
              onGoToVerif={() => setActiveTab('verif')}
              onVerificationSubmitted={() => {
                setVerifStatus(VerificationStatus.PENDING);
                setActiveTab('mandate');
              }}
            />
          </div>
        )}

        {/* ══ Tab: Donation collection ══════════════════════════════════════════ */}
        {/* HelloAsso journey (lot G); Mollie keeps its flow unchanged. Nothing renders until the provider is known, so
            a HelloAsso association never sees the Mollie flow flash; a failed status read falls back to Mollie. */}
        {activeTab === 'bank' && paymentProvider === PaymentProviderId.HELLOASSO && (
          <div className="set-tab-content active">
            <HelloAssoOnboardingFlow profile={profile} />
          </div>
        )}
        {activeTab === 'bank' && paymentResolved && paymentProvider !== PaymentProviderId.HELLOASSO && (
          <div className="set-tab-content active">
            <MollieOnboardingFlow
              kyc={mollieKyc}
              profile={profile}
              bankDone={bankDone}
              interrupted={mollieInterrupted}
              onConnect={handleMollieConnect}
              onReconnect={() => setShowMollieModal(true)}
              // The interrupted notice stays until a connection succeeds: cancelling the modal
              // must bring the retry button back instead of exposing the server-side pending state.
              onRetryConnect={() => setShowMollieModal(true)}
              onLearnMore={() => setShowMollieInfoModal(true)}
              onForceComplete={handleMollieForceComplete}
            />
          </div>
        )}

        {/* ══ Tab: Tax mandate ══════════════════════════════════════════════════ */}
        {activeTab === 'mandate' && (
          <div className="set-tab-content active">
            <MandateTab
              state={mandateState}
              isLoading={mandateLoading}
              onGoToVerif={() => setActiveTab('verif')}
              onUploadDoc={uploadDoc}
              onDeleteDoc={deleteDoc}
              onSign={async (request) => { if (await sign(request)) setActiveTab('bank'); }}
              onSignatorySaved={async () => { await Promise.all([refreshProfile(), refreshMandate()]); }}
              onGoToInfos={() => setActiveTab('infos')}
              onRevoke={revoke}
              onDownloadPdf={downloadPdf}
            />
          </div>
        )}

        {/* ══ Tab: SEPA direct debit mandate (SEPA mandate sprint S6.2, maquette 7) ════════════ */}
        {activeTab === 'debitMandate' && (
          <div className="set-tab-content active">
            <DirectDebitMandateTab
              state={directDebit.state}
              isLoading={directDebit.isLoading}
              loadFailed={directDebit.loadFailed}
              associationName={profile?.name ?? ''}
              headOfficeCity={profile?.city ?? ''}
              onSign={directDebit.sign}
              onResume={directDebit.resume}
              onCancelRequest={directDebit.cancelRequest}
              onRevoke={directDebit.revoke}
              onDownloadPdf={directDebit.downloadPdf}
              openSignerForm={openSignerForm}
              onSignerFormOpened={handleSignerFormOpened}
            />
          </div>
        )}

        {/* ══ Tab: Diffusion (campaign, campaign page, tracking, landing page, integration) ══ */}
        {activeTab === 'diffusion' && (
          <div className="set-tab-content active">
            <DiffusionTab profile={profile} onProfileChanged={refreshProfile} />
          </div>
        )}

        {/* ── SetPassword modal ────────────────────────────────────────────── */}
        {showPasswordModal && (
          <div className="ov on" onClick={() => setShowPasswordModal(false)}>
            <div className="mod" onClick={(e) => e.stopPropagation()}>
              <div className="mod-h">
                <h3>{t('association.profile.security.changePassword')}</h3>
                <button className="mod-x" onClick={() => setShowPasswordModal(false)}>✕</button>
              </div>
              <div className="mod-b">
                <SetPasswordForm
                  onSubmit={handlePasswordSubmit}
                  onSkip={() => setShowPasswordModal(false)}
                  loading={passwordLoading}
                />
              </div>
            </div>
          </div>
        )}

        <MollieOnboardModal
          isOpen={showMollieModal}
          onClose={() => setShowMollieModal(false)}
          // Q5: stay on the bank tab (screen 3) after a successful connection.
          onConnected={async () => {
            setMollieInterrupted(false);
            await forceRefreshMollie({ silent: true });
          }}
          onPopupClosed={handleMolliePopupClosed}
          contactEmail={profile?.contactEmail}
          contactName={profile?.contactName}
          siren={profile?.siren}
          name={profile?.name}
          addressLine1={profile?.addressLine1}
          postalCode={profile?.postalCode}
          city={profile?.city}
          legalObject={profile?.legalObject}
        />

        <MollieInfoModal isOpen={showMollieInfoModal} onClose={() => setShowMollieInfoModal(false)} />
      </div>
    </div>
  );
}
