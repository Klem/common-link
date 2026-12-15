'use client';

import { useState } from 'react';
import { useLocale, useTranslations } from 'next-intl';
import type { DirectDebitMandateActionResult } from '@/hooks/dashboard/useDirectDebitMandate';
import {
  DirectDebitMandateErrorCode,
  DirectDebitMandateSignatureKind,
  DirectDebitMandateTabState,
  SIGNATURE_PLACE_MAX,
  SIGNER_NAME_MAX,
  SIGNER_ROLE_MAX,
  type DirectDebitMandateFailure,
  type DirectDebitMandateSignatureRequest,
  type DirectDebitMandateStateDto,
} from '@/types/directDebitMandate';

/** The fields of the signer card, in the order of the form (and of the API rules). */
const SignerField = {
  NAME: 'name',
  ROLE: 'role',
  PLACE: 'place',
} as const;
type SignerField = typeof SignerField[keyof typeof SignerField];

const FIELD_MAX: Record<SignerField, number> = {
  name: SIGNER_NAME_MAX,
  role: SIGNER_ROLE_MAX,
  place: SIGNATURE_PLACE_MAX,
};

const FIELD_AUTOCOMPLETE: Record<SignerField, string> = {
  name: 'name',
  role: 'organization-title',
  place: 'address-level2',
};

/** Field-level refusals of the API (rule 8 mirror), shown under their field. */
const FIELD_ERRORS: Partial<Record<string, { field: SignerField | 'authorised'; key: string }>> = {
  [DirectDebitMandateErrorCode.SIGNER_NAME_REQUIRED]: { field: 'name', key: 'required' },
  [DirectDebitMandateErrorCode.SIGNER_NAME_TOO_LONG]: { field: 'name', key: 'tooLong' },
  [DirectDebitMandateErrorCode.SIGNER_ROLE_REQUIRED]: { field: 'role', key: 'required' },
  [DirectDebitMandateErrorCode.SIGNER_ROLE_TOO_LONG]: { field: 'role', key: 'tooLong' },
  [DirectDebitMandateErrorCode.SIGNATURE_PLACE_REQUIRED]: { field: 'place', key: 'required' },
  [DirectDebitMandateErrorCode.SIGNATURE_PLACE_TOO_LONG]: { field: 'place', key: 'tooLong' },
  [DirectDebitMandateErrorCode.AUTHORISATION_REQUIRED]: { field: 'authorised', key: 'required' },
};

/** Codes saying the mandate changed meanwhile: the hook has re-read the state, the tab says so. */
const STATE_CHANGED_CODES: ReadonlySet<string> = new Set([
  DirectDebitMandateErrorCode.MANDATE_ALREADY_ACTIVE,
  DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS,
  DirectDebitMandateErrorCode.NO_ACTIVE_MANDATE,
]);

interface Draft {
  name: string;
  role: string;
  place: string;
  authorised: boolean;
  touched: Partial<Record<SignerField, boolean>>;
}

interface DirectDebitMandateTabProps {
  /** Last state read; null until the first read succeeds. */
  state: DirectDebitMandateStateDto | null;
  isLoading: boolean;
  /** The last read failed. */
  loadFailed: boolean;
  /** Name of the association, in the "Je suis habilité(e)…" box. */
  associationName: string;
  /** City of the head office, prefilled as the place of signature (decision 19). */
  headOfficeCity: string;
  /** Called synchronously from the click: opens Qonto's signing page (see `useDirectDebitMandate.sign`). */
  onSign: (kind: DirectDebitMandateSignatureKind, request: DirectDebitMandateSignatureRequest) => Promise<DirectDebitMandateActionResult>;
  /** "Reprendre la signature", called synchronously from the click. */
  onResume: () => Promise<DirectDebitMandateActionResult>;
  onRevoke: () => Promise<DirectDebitMandateActionResult>;
  onDownloadPdf: () => void;
}

/** Label of the settings tab badge: i18n key under `tabs.debitMandateBadge`. */
export const DirectDebitTabBadgeLabel = {
  NOT_SIGNED: 'notSigned',
  SIGNING: 'signing',
  ACTIVE: 'active',
  LAPSED: 'lapsed',
  REVOKED: 'revoked',
} as const;
export type DirectDebitTabBadgeLabel = typeof DirectDebitTabBadgeLabel[keyof typeof DirectDebitTabBadgeLabel];

/** Tone of the settings tab badge: `set-tab-badge` modifier class, empty for the neutral badge. */
export const DirectDebitTabBadgeTone = {
  NEUTRAL: '',
  PENDING: 'pending',
  OK: 'ok',
  ERR: 'err',
} as const;
export type DirectDebitTabBadgeTone = typeof DirectDebitTabBadgeTone[keyof typeof DirectDebitTabBadgeTone];

/** Badge of the settings tab (maquette 7: Non signé / Signature en cours / Actif / À renouveler / Révoqué). */
export interface DirectDebitTabBadge {
  label: DirectDebitTabBadgeLabel;
  tone: DirectDebitTabBadgeTone;
}

const TAB_BADGES: Record<DirectDebitMandateTabState, DirectDebitTabBadge> = {
  NONE: { label: DirectDebitTabBadgeLabel.NOT_SIGNED, tone: DirectDebitTabBadgeTone.NEUTRAL },
  SIGNATURE_IN_PROGRESS: { label: DirectDebitTabBadgeLabel.SIGNING, tone: DirectDebitTabBadgeTone.PENDING },
  ACTIVE: { label: DirectDebitTabBadgeLabel.ACTIVE, tone: DirectDebitTabBadgeTone.OK },
  LAPSED: { label: DirectDebitTabBadgeLabel.LAPSED, tone: DirectDebitTabBadgeTone.PENDING },
  REVOKED: { label: DirectDebitTabBadgeLabel.REVOKED, tone: DirectDebitTabBadgeTone.ERR },
};

/** The badge of the "Mandat de prélèvement" tab (maquette 7), or null while the state is unknown. */
export function directDebitTabBadge(state: DirectDebitMandateStateDto | null): DirectDebitTabBadge | null {
  return state ? TAB_BADGES[state.state] : null;
}

/** An amount including VAT as the tab shows it ("12,40 €" in French). */
function formatAmount(amount: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'currency', currency: 'EUR' }).format(amount);
}

/** Days the message « Mandat de prélèvement signé. La collecte de vos campagnes reprend. » stays without invoices due. */
const RESUMED_MESSAGE_DAYS = 7;

/** Whether `yyyy-MM-dd` day [day] is at most [days] days before today (local date). */
function withinDays(day: string | null, days: number): boolean {
  if (!day) return false;
  const [y, m, d] = day.split('-').map(Number);
  const now = new Date();
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const elapsed = Math.round((today.getTime() - new Date(y, m - 1, d).getTime()) / 86_400_000);
  return elapsed >= 0 && elapsed <= days;
}

/** A `yyyy-MM-dd` date as the tab shows it ("04/12/2026" in French), or an em dash. */
function formatDay(day: string | null, locale: string): string {
  if (!day) return '—';
  const [y, m, d] = day.split('-').map(Number);
  return new Date(y, m - 1, d).toLocaleDateString(locale, { day: '2-digit', month: '2-digit', year: 'numeric' });
}

/**
 * Settings tab "Mandat de prélèvement" (SEPA mandate sprint S6.2, maquette 7 validated by Julian on 03/12): the signer
 * declaration before Qonto's page, the signature in progress, the active mandate, the account change, the lapsed and
 * revoked mandates, and the revocation window. Presentational: data and actions come from `useDirectDebitMandate`.
 *
 * Deviations from the mockup, documented: the signature date only (Qonto returns midnight UTC), no "à confirmer en
 * sandbox" marks (the place is settled, V110), the creditor read from the API.
 *
 * Billing sprint F6 bis: the "Révoquer" button only when the API accepts the revocation (`revocable`: nothing due, no
 * campaign published or paused), so its window no longer warns of a suspension or of invoices to pay. After a signature:
 * Julian's text when it follows a revocation (`signedAfterRevocation`: « … La collecte de vos campagnes reprend. »,
 * with the invoices due announced on it while they wait for their debit, else for [RESUMED_MESSAGE_DAYS] days after the
 * signature); after an account change, only the sentence on the invoices due, the collection never having been
 * suspended. The "Pour arrêter" text and the closure message are not shown: the association cannot close a campaign on
 * screen yet (Klem, 15/12).
 */
export function DirectDebitMandateTab({
  state,
  isLoading,
  loadFailed,
  associationName,
  headOfficeCity,
  onSign,
  onResume,
  onRevoke,
  onDownloadPdf,
}: DirectDebitMandateTabProps) {
  const t = useTranslations('dashboard.association.profile.directDebit');
  const locale = useLocale();
  const [formOpen, setFormOpen] = useState(false);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [opening, setOpening] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const [formNotice, setFormNotice] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Partial<Record<SignerField | 'authorised', string>>>({});
  const [resumeError, setResumeError] = useState<string | null>(null);
  const [revokeOpen, setRevokeOpen] = useState(false);
  const [revokeError, setRevokeError] = useState<string | null>(null);
  const [revoking, setRevoking] = useState(false);

  if (isLoading || !state) {
    return (
      <div className="profile-loading">
        {loadFailed ? t('loadError') : t('loading')}
      </div>
    );
  }

  /** Empty for a first signature; prefilled with the last signer declared afterwards. The place starts at the head office's city. */
  const freshDraft = (): Draft => ({
    name: state.lastSignerName ?? '',
    role: state.lastSignerRole ?? '',
    place: headOfficeCity,
    authorised: false,
    touched: {},
  });
  const current = draft ?? freshDraft();

  /** Message of a refusal that is not a field rule. */
  const failureMessage = (failure: DirectDebitMandateFailure): string => {
    if (failure.code === DirectDebitMandateErrorCode.QONTO_UNAVAILABLE) return t('errors.qontoDown');
    if (failure.code === DirectDebitMandateErrorCode.QONTO_NOT_CONFIGURED) return t('errors.notAvailable');
    if (failure.code === DirectDebitMandateErrorCode.MANDATE_NOT_CANCELABLE) return t('errors.notCancelable');
    if (failure.code === DirectDebitMandateErrorCode.REVOCATION_BLOCKED_BY_CAMPAIGN) return t('errors.blockedByCampaign');
    if (failure.code === DirectDebitMandateErrorCode.REVOCATION_BLOCKED_BY_INVOICE) return t('errors.blockedByInvoice');
    if (failure.code !== null && STATE_CHANGED_CODES.has(failure.code)) return t('errors.stateChanged');
    if (failure.status === 409 && failure.code === null) return t('errors.bankFirst');
    return t('errors.generic');
  };

  const isActive = state.state === DirectDebitMandateTabState.ACTIVE;
  const isLapsed = state.state === DirectDebitMandateTabState.LAPSED;
  // A signed mandate (active or lapsed) is replaced; otherwise a first signature, or a new one after a revocation.
  const signatureKind = isActive || isLapsed
    ? DirectDebitMandateSignatureKind.REPLACEMENT
    : DirectDebitMandateSignatureKind.SIGNATURE;

  const fieldError = (field: SignerField): string | null => {
    if (fieldErrors[field]) return fieldErrors[field] ?? null;
    if (current.touched[field] && !current[field].trim()) return t(`signer.${field}.required`);
    return null;
  };
  const canSign = !opening
    && (Object.values(SignerField) as SignerField[]).every(
      (f) => current[f].trim().length > 0 && current[f].trim().length <= FIELD_MAX[f],
    )
    && current.authorised;

  const update = (patch: Partial<Draft>, cleared?: SignerField | 'authorised') => {
    setDraft({ ...current, ...patch });
    if (cleared && fieldErrors[cleared]) setFieldErrors({ ...fieldErrors, [cleared]: undefined });
  };

  const openForm = (notice: string | null = null) => {
    setDraft(freshDraft());
    setFieldErrors({});
    setFormError(null);
    setFormNotice(notice);
    setFormOpen(true);
  };
  const closeForm = () => {
    setFormOpen(false);
    setDraft(null);
    setFormError(null);
    setFormNotice(null);
    setFieldErrors({});
  };

  const submit = async () => {
    if (!canSign) return;
    setOpening(true);
    setFormError(null);
    const result = await onSign(signatureKind, {
      signerName: current.name.trim(),
      signerRole: current.role.trim(),
      signaturePlace: current.place.trim(),
      authorised: current.authorised,
    });
    setOpening(false);
    if (result.ok) {
      closeForm();
      return;
    }
    const fieldRule = result.failure.code ? FIELD_ERRORS[result.failure.code] : undefined;
    if (fieldRule) {
      const message = fieldRule.field === 'authorised'
        ? t('signer.authorisedRequired')
        : t(`signer.${fieldRule.key === 'tooLong' ? 'tooLong' : `${fieldRule.field}.required`}`, { max: FIELD_MAX[fieldRule.field] });
      setFieldErrors({ ...fieldErrors, [fieldRule.field]: message });
    } else {
      setFormError(failureMessage(result.failure));
    }
  };

  const resume = async () => {
    setResumeError(null);
    const result = await onResume();
    if (result.ok) return;
    if (result.failure.code === DirectDebitMandateErrorCode.SIGNATURE_LINK_EXPIRED) {
      openForm(t('signer.linkExpired'));
    } else {
      setResumeError(failureMessage(result.failure));
    }
  };

  const confirmRevoke = async () => {
    setRevoking(true);
    setRevokeError(null);
    const result = await onRevoke();
    setRevoking(false);
    if (result.ok) {
      setRevokeOpen(false);
      closeForm();
    } else {
      setRevokeError(failureMessage(result.failure));
    }
  };

  // ─── Blocks ──────────────────────────────────────────────────────────────────

  const introCard = (
    <div className="acc-card">
      <div className="acc-card-head"><div>
        <div className="acc-card-title">🏦 {t('intro.title')}</div>
        <div className="acc-card-sub">{t('intro.text')}</div>
      </div></div>
    </div>
  );

  const field = (key: SignerField) => {
    const error = fieldError(key);
    const id = `sdd-${key}`;
    return (
      <div className="fg">
        <label htmlFor={id} className="fl">{t(`signer.${key}.label`)}<span className="req">*</span></label>
        <input
          id={id}
          className={`fi${error ? ' invalid' : ''}`}
          type="text"
          value={current[key]}
          maxLength={FIELD_MAX[key]}
          autoComplete={FIELD_AUTOCOMPLETE[key]}
          aria-invalid={error ? true : undefined}
          onChange={(e) => update({ [key]: e.target.value }, key)}
          onBlur={() => update({ touched: { ...current.touched, [key]: true } })}
        />
        <p className={`fhint${error ? ' error' : ''}`}>{error ?? t(`signer.${key}.hint`)}</p>
      </div>
    );
  };

  // "Changer de compte" when an active mandate is replaced; "Signataire" otherwise (lapsed included, as in the mockup).
  const signerCard = (cancellable: boolean) => (
    <div className="card no-hover">
      <div className="card-h"><h3>{isActive ? t('signer.changeTitle') : t('signer.title')}</h3></div>
      <div className="card-b sdd-form">
        {isActive && (
          <div className="alert alert-info"><span className="alert-icon" aria-hidden="true">ℹ️</span><div>{t('signer.changeInfo')}</div></div>
        )}
        {formNotice && (
          <div className="alert alert-info"><span className="alert-icon" aria-hidden="true">ℹ️</span><div>{formNotice}</div></div>
        )}
        {formError && (
          <div className="alert alert-warning" role="alert"><span className="alert-icon" aria-hidden="true">⚠️</span><div>{formError}</div></div>
        )}
        <div className="frow">
          {field(SignerField.NAME)}
          {field(SignerField.ROLE)}
        </div>
        {field(SignerField.PLACE)}
        <label className="sdd-check">
          <input
            type="checkbox"
            checked={current.authorised}
            onChange={(e) => update({ authorised: e.target.checked }, 'authorised')}
          />
          <span>{t('signer.authorised', { name: associationName })}</span>
        </label>
        {fieldErrors.authorised && <p className="fhint error" role="alert">{fieldErrors.authorised}</p>}
        <div className="sdd-actions">
          <button type="button" className="btn btn-primary" disabled={!canSign} onClick={submit}>
            {opening ? t('signer.opening') : t('signer.submit')}
          </button>
          <span className="sdd-note">{t('signer.note')}</span>
          {cancellable && (
            <button type="button" className="btn btn-ghost push" onClick={closeForm}>{t('signer.cancel')}</button>
          )}
        </div>
      </div>
    </div>
  );

  const pending = state.pendingRequest;
  const signingCard = (replacing: boolean) => (
    <div className="acc-card partial">
      <div className="acc-card-head"><div>
        <div className="acc-card-title">⏳ {replacing ? t('signing.replacingTitle') : t('signing.title')}</div>
        <div className="acc-card-sub">
          {replacing ? t('signing.replacingText') : t('signing.text')} {t('signing.update')}
        </div>
      </div></div>
      {pending && (
        <p className="sdd-req">
          {t('signing.requested', {
            date: new Date(pending.requestedAt).toLocaleDateString(locale, { day: '2-digit', month: '2-digit', year: 'numeric' }),
            time: new Date(pending.requestedAt).toLocaleTimeString(locale, { hour: '2-digit', minute: '2-digit' }),
            name: pending.signerName,
            role: pending.signerRole,
          })}
        </p>
      )}
      {!replacing && state.collectSuspended && <p className="sdd-req">{t('signing.suspended')}</p>}
      {resumeError && (
        <div className="alert alert-warning" role="alert"><span className="alert-icon" aria-hidden="true">⚠️</span><div>{resumeError}</div></div>
      )}
      <div className="sdd-actions">
        <button type="button" className="btn btn-primary btn-sm" onClick={resume}>{t('signing.resume')}</button>
        <span className="sdd-note">{t('signing.resumeNote')}</span>
      </div>
    </div>
  );

  const rows = (items: Array<{ label: string; value: string; mono?: boolean }>) =>
    items.map((r) => (
      <div className="sdd-row" key={r.label}>
        <span className="sdd-row-l">{r.label}</span>
        <span className={`sdd-row-v${r.mono ? ' mono' : ''}`}>{r.value}</span>
      </div>
    ));

  const signedValue = t('rows.signedValue', {
    date: formatDay(state.signedOn, locale),
    name: state.signerName ?? '',
    role: state.signerRole ?? '',
  });

  const pdfButton = state.pdfAvailable && (
    <button type="button" className="btn btn-secondary btn-sm" onClick={onDownloadPdf}>📥 {t('pdf')}</button>
  );

  // Julian's text after a new signature: the collection resumes only after a revocation; the invoices due once the
  // e-mail announcing them on the signed mandate has left.
  const due = state.dueOnSignature && {
    amount: formatAmount(state.dueOnSignature.totalAmount, locale),
    date: formatDay(state.dueOnSignature.collectionDate, locale),
  };
  const signatureText = state.signedAfterRevocation
    ? (due ? t('signedDue', due) : withinDays(state.signedOn, RESUMED_MESSAGE_DAYS) ? t('signedResumed') : null)
    : (due ? t('dueOnNewMandate', due) : null);
  const dueOnSignature = signatureText && (
    <div className="alert alert-success" role="status">
      <span className="alert-icon" aria-hidden="true">✓</span>
      <div>{signatureText}</div>
    </div>
  );

  const activeView = (
    <>
      {dueOnSignature}
      <div className="acc-card ok">
        <div className="acc-card-head"><div>
          <div className="acc-card-title">✓ {t('active.title')}</div>
          <div className="acc-card-sub">{t('active.text')}</div>
        </div></div>
      </div>
      <div className="card no-hover">
        <div className="card-h"><h3>{t('details.title')}</h3></div>
        <div className="card-b flush">
          {rows([
            { label: t('rows.rum'), value: state.uniqueMandateReference ?? '—', mono: true },
            { label: t('rows.account'), value: state.maskedIban ?? '—', mono: true },
            { label: t('rows.paymentType'), value: t('rows.recurring') },
            { label: t('rows.signed'), value: signedValue },
            { label: t('rows.place'), value: state.signaturePlace ?? '—' },
            { label: t('rows.creditor'), value: t('rows.creditorValue', { name: state.creditorName, ics: state.creditorIdentifier }) },
          ])}
        </div>
      </div>
      <div className="sdd-actions">
        {pdfButton}
        {!state.replacementInProgress && (
          <button type="button" className="btn btn-secondary btn-sm" onClick={() => openForm()}>{t('change')}</button>
        )}
        {state.revocable && (
          <button
            type="button"
            className="btn btn-secondary btn-sm btn-danger-ghost push"
            onClick={() => { setRevokeError(null); setRevokeOpen(true); }}
          >
            {t('revoke')}
          </button>
        )}
      </div>
    </>
  );

  const lapsedView = (
    <>
      <div className="card no-hover warn">
        <div className="card-b">
          <div className="pp-row missing"><div className="pp-row-ic">!</div><div className="pp-row-lbl">{t('lapsed.warning')}</div></div>
          <p className="sdd-req">{t('lapsed.text')}</p>
        </div>
      </div>
      <div className="card no-hover">
        <div className="card-h"><h3>{t('lapsed.title')}</h3></div>
        <div className="card-b flush">
          {rows([
            { label: t('rows.rum'), value: state.uniqueMandateReference ?? '—', mono: true },
            { label: t('rows.accountShort'), value: state.maskedIban ?? '—', mono: true },
            { label: t('rows.signed'), value: signedValue },
            ...(state.lastDebitOn ? [{ label: t('rows.lastDebit'), value: formatDay(state.lastDebitOn, locale) }] : []),
            { label: t('rows.lapsedSince'), value: formatDay(state.lapsesOn, locale) },
          ])}
        </div>
      </div>
      {pdfButton && <div className="sdd-actions">{pdfButton}</div>}
      {/* A replacement already awaits its signature: its card instead of the form (S6.2 arbitrage 4). */}
      {state.replacementInProgress && !formOpen ? signingCard(true) : signerCard(formOpen && state.replacementInProgress)}
    </>
  );

  const revokedView = (
    <>
      <div className="card no-hover warn">
        <div className="card-b">
          <div className="pp-row missing">
            <div className="pp-row-ic">!</div>
            <div className="pp-row-lbl">{t('revoked.warning', { date: formatDay(state.revokedOn, locale) })}</div>
          </div>
          <p className="sdd-req">{t('revoked.invoices')}</p>
          {!formOpen && (
            <button type="button" className="btn btn-primary btn-sm" onClick={() => openForm()}>{t('revoked.signNew')}</button>
          )}
        </div>
      </div>
      {formOpen && signerCard(true)}
      {state.uniqueMandateReference && (
        <div className="card no-hover">
          <div className="card-h"><h3>{t('revoked.title')}</h3></div>
          <div className="card-b flush">
            {rows([
              { label: t('rows.rum'), value: state.uniqueMandateReference, mono: true },
              { label: t('rows.accountShort'), value: state.maskedIban ?? '—', mono: true },
              { label: t('rows.signed'), value: signedValue },
              { label: t('rows.revokedOn'), value: formatDay(state.revokedOn, locale) },
            ])}
          </div>
        </div>
      )}
      {pdfButton && <div className="sdd-actions">{pdfButton}</div>}
    </>
  );

  let body;
  switch (state.state) {
    case DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS:
      body = formOpen ? signerCard(true) : signingCard(false);
      break;
    case DirectDebitMandateTabState.ACTIVE:
      body = formOpen
        ? signerCard(true)
        : <>{state.replacementInProgress && signingCard(true)}{activeView}</>;
      break;
    case DirectDebitMandateTabState.LAPSED:
      body = lapsedView;
      break;
    case DirectDebitMandateTabState.REVOKED:
      body = revokedView;
      break;
    default:
      body = <>{introCard}{signerCard(false)}</>;
  }

  return (
    <>
      {body}
      {revokeOpen && (
        <div className="ov on" onClick={() => setRevokeOpen(false)}>
          <div
            className="mod"
            role="dialog"
            aria-modal="true"
            aria-labelledby="sdd-revoke-title"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="mod-h">
              <h3 id="sdd-revoke-title">{t('revokeModal.title')}</h3>
              <button type="button" className="mod-x" aria-label={t('revokeModal.close')} onClick={() => setRevokeOpen(false)}>✕</button>
            </div>
            <div className="mod-b">
              {revokeError && (
                <div className="alert alert-warning" role="alert"><span className="alert-icon" aria-hidden="true">⚠️</span><div>{revokeError}</div></div>
              )}
              <div className="sdd-mod-actions">
                <button type="button" className="btn btn-secondary btn-sm" onClick={() => setRevokeOpen(false)}>{t('revokeModal.cancel')}</button>
                <button type="button" className="btn btn-primary btn-sm btn-coral-solid" disabled={revoking} onClick={confirmRevoke}>
                  {t('revokeModal.confirm')}
                </button>
              </div>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
