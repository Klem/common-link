'use client';

import { useCallback, useEffect, useState } from 'react';
import Link from 'next/link';
import { useLocale, useTranslations } from 'next-intl';
import type { CampaignDto, BudgetSectionDto } from '@/types/campaign';
import { BudgetSide } from '@/types/campaign';
import { VerificationStatus } from '@/types/association';
import {
  ASSOCIATION_LEGAL_DOCUMENTS,
  LegalDocumentType,
  type PublishTermsAcceptances,
} from '@/types/legal';
import { BankSetupStatus } from '@/lib/bankSetupStatus';
import { PaymentProviderId } from '@/types/paymentProvider';
import { getLegalAcceptanceState, isLegalVersionOutdated } from '@/lib/api/legal';
import { getMandateState } from '@/lib/api/mandate';
import { getDirectDebitMandateState } from '@/lib/api/directDebitMandate';
import { DirectDebitMandateTabState } from '@/types/directDebitMandate';
import { ROUTES } from '@/lib/routes';
import type { ReceiptPrerequisite } from '@/types/mandate';
import { LegalDocumentModal } from '@/components/legal/LegalDocumentModal';
import { LegalLinkButton } from '@/components/legal/LegalLinkButton';

/** Visual variant of an account-status row, mapped to the `.pp-row.*` CSS modifiers. */
interface StatusRowSpec {
  /** `missing` blocks publication, `boost` is informational, `ok` is satisfied. */
  cls: 'missing' | 'boost' | 'ok';
  icon: string;
}

/**
 * One row per Mollie-derived bank status. Only `COMPLETED` allows publishing, but the other four
 * must stay distinguishable: an association in review is not an association that never connected.
 */
const BANK_ROWS: Record<BankSetupStatus, StatusRowSpec> = {
  [BankSetupStatus.NOT_CONNECTED]: { cls: 'missing', icon: '!' },
  [BankSetupStatus.NEEDS_DATA]: { cls: 'missing', icon: '!' },
  [BankSetupStatus.IN_REVIEW]: { cls: 'missing', icon: '⏳' },
  [BankSetupStatus.COMPLETED]: { cls: 'ok', icon: '✓' },
  [BankSetupStatus.BROKEN]: { cls: 'missing', icon: '!' },
};

/**
 * One row per KYC status. Only `VERIFIED` allows publishing: LCB-FT forbids a campaign from
 * collecting donations before the association's KYB dossier is validated, and the backend
 * enforces the same rule in `CampaignService.preparePublish` (rule 8 — every click is replayable).
 */
const VERIF_ROWS: Record<VerificationStatus, StatusRowSpec> = {
  [VerificationStatus.UNVERIFIED]: { cls: 'missing', icon: '!' },
  [VerificationStatus.PENDING]: { cls: 'missing', icon: '⏳' },
  [VerificationStatus.REJECTED]: { cls: 'missing', icon: '!' },
  [VerificationStatus.VERIFIED]: { cls: 'ok', icon: '✓' },
};

interface PrePublishModalProps {
  campaign: CampaignDto;
  /** KYC lifecycle state of the association profile (`association_profiles.verification_status`). */
  verificationStatus: VerificationStatus;
  /** Bank-setup state derived from the Mollie KYC DTO. */
  bankStatus: BankSetupStatus;
  /**
   * False while the payment-status request is still in flight. `bankStatus` then defaults to
   * `NOT_CONNECTED`, so the modal shows a neutral loading row instead of claiming a fully
   * onboarded association has no bank account.
   */
  bankResolved: boolean;
  /**
   * Payment-provider action link (Mollie hosted onboarding, HelloAsso verification page), used by the `NEEDS_DATA`
   * call-to-action.
   */
  bankActionUrl: string | null;
  /** Association's payment provider: picks the provider's own account labels. Absent or null = Mollie labels. */
  paymentProvider?: PaymentProviderId | null;
  onClose: () => void;
  /**
   * @param terms For each association document (association terms, privacy policy): whether it is accepted, and
   *   the version this dialog displayed, sent back as the accepted version.
   */
  onConfirm: (terms: PublishTermsAcceptances) => Promise<void>;
}

/** i18n key (`dashboard.campaigns.publish.<key>`) and checkbox id suffix of each association document. */
const TERMS_KEYS: Partial<Record<LegalDocumentType, string>> = {
  [LegalDocumentType.CGV]: 'cgu',
  [LegalDocumentType.PRIVACY]: 'privacy',
};

interface TermsState {
  accepted: boolean;
  version: string;
}

function sumSide(sections: BudgetSectionDto[], side: BudgetSide): number {
  return sections
    .filter((s) => s.side === side)
    .flatMap((s) => s.items)
    .reduce((acc, item) => acc + item.amount, 0);
}

export function PrePublishModal({
  campaign,
  verificationStatus,
  bankStatus,
  bankResolved,
  bankActionUrl,
  paymentProvider,
  onClose,
  onConfirm,
}: PrePublishModalProps) {
  const t = useTranslations('dashboard.campaigns.publish');
  const bankLabels = paymentProvider === PaymentProviderId.HELLOASSO ? 'account.helloAssoBank' : 'account.bank';
  const tNav = useTranslations('dashboard.campaigns.editor.tabs');
  const tLegal = useTranslations('legal');
  const locale = useLocale();

  // Art. 1740 A CGI proof of acceptance, for each association document (terms, privacy policy).
  // `termsState === null` while loading; once loaded, `termsState[type].accepted` means this association already
  // has a standing acceptance of that document's current version — its checkbox then renders pre-checked and
  // disabled instead of blocking.
  const [attempted, setAttempted] = useState(false);
  const [publishError, setPublishError] = useState<string | null>(null);
  const [termsState, setTermsState] = useState<Partial<Record<LegalDocumentType, TermsState>> | null>(null);
  const [termsChecked, setTermsChecked] = useState<Partial<Record<LegalDocumentType, boolean>>>({});
  const loadTermsState = useCallback(() => {
    void (async () => {
      const next: Partial<Record<LegalDocumentType, TermsState>> = {};
      // One request after the other: the API client is never used in parallel.
      for (const type of ASSOCIATION_LEGAL_DOCUMENTS) {
        try {
          const state = await getLegalAcceptanceState(type);
          next[type] = { accepted: state.accepted, version: state.currentVersion };
        } catch {
          next[type] = { accepted: false, version: '' };
        }
      }
      setTermsState(next);
    })();
  }, []);
  useEffect(loadTermsState, [loadTermsState]);
  const isTermAccepted = (type: LegalDocumentType) =>
    termsState?.[type]?.accepted === true || termsChecked[type] === true;

  // Active fiscal mandate and fiscal receipt prerequisites (signature, legal object, head-office address):
  // publishing is refused without either (`CampaignService.preparePublish`: FISCAL_MANDATE_MISSING,
  // RECEIPT_PREREQUISITES_MISSING — rule 8). Null while loading or when the read failed — the rows then
  // stay neutral instead of claiming something is missing.
  const [mandateSigned, setMandateSigned] = useState<boolean | null>(null);
  const [receiptMissing, setReceiptMissing] = useState<ReceiptPrerequisite[] | null>(null);
  // SEPA direct debit mandate: publishing needs a signed mandate, not lapsed (`CampaignService.preparePublish`:
  // DIRECT_DEBIT_MANDATE_MISSING, the server's `canPublish` = tab state ACTIVE — rule 8). Null while loading or when
  // the read failed: the row then stays neutral. Read after the fiscal mandate, never in parallel with it.
  const [directDebitState, setDirectDebitState] = useState<DirectDebitMandateTabState | null>(null);
  // Suspension for non-payment (billing sprint part 2, point 4): publishing is refused while it lasts, whatever the
  // mandate (`CampaignService.preparePublish`: BILLING_SUSPENDED — rule 8). Read with the mandate state.
  const [nonPaymentSuspended, setNonPaymentSuspended] = useState(false);
  useEffect(() => {
    let cancelled = false;
    getMandateState()
      .then((state) => {
        if (cancelled) return;
        setMandateSigned(state.signed);
        setReceiptMissing(state.receiptPrerequisitesMissing);
      })
      .catch(() => undefined)
      .then(() => (cancelled ? undefined : getDirectDebitMandateState()))
      .then((state) => {
        if (!cancelled && state) {
          setDirectDebitState(state.state);
          setNonPaymentSuspended(state.nonPaymentSuspendedOn !== null);
        }
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, []);
  const [shownDocument, setShownDocument] = useState<LegalDocumentType | null>(null);

  const expenses = sumSide(campaign.budgetSections, BudgetSide.EXPENSE);
  const revenues = sumSide(campaign.budgetSections, BudgetSide.REVENUE);
  const budgetBalanced = expenses > 0 && revenues > 0 && Math.abs(revenues - expenses) < 1;

  /**
   * Publication blockers. Each predicate is mirrored exactly — tolerance included — by
   * `CampaignService.preparePublish` (rule 8): loosening one side only makes the button enable
   * and the PUT answer 422.
   *
   * `budget` and `impactGoals` used to be mere recommendations. They now block: a campaign is
   * published with a balanced prévisionnel and a stated expected outcome, or it is not published.
   */
  const blockers = [
    { ok: campaign.name.trim().length > 0, labelKey: 'required.name', tab: 'info' },
    { ok: (campaign.description?.trim().length ?? 0) >= 10, labelKey: 'required.description', tab: 'info' },
    { ok: campaign.startDate !== null && campaign.endDate !== null, labelKey: 'required.dates', tab: 'info' },
    { ok: campaign.goal > 0, labelKey: 'required.goal', tab: 'info' },
    { ok: budgetBalanced, labelKey: 'required.budget', tab: 'budget' },
    { ok: (campaign.impactGoals?.trim().length ?? 0) >= 20, labelKey: 'required.impactGoals', tab: 'info' },
  ];

  const boosters = [
    {
      ok: campaign.milestones.length >= 1,
      warn: false,
      labelKey: 'recommended.milestones',
      tab: 'milestones',
    },
    {
      ok: (campaign.reason?.trim().length ?? 0) >= 20,
      warn: false,
      labelKey: 'recommended.reason',
      tab: 'info',
    },
    {
      ok: campaign.actionPlace !== null,
      warn: false,
      labelKey: 'recommended.actionPlace',
      tab: 'info',
    },
  ];

  const bankReady = bankResolved && bankStatus === BankSetupStatus.COMPLETED;
  const kybReady = verificationStatus === VerificationStatus.VERIFIED;
  const receiptsReady = mandateSigned === true && receiptMissing !== null && receiptMissing.length === 0;
  const directDebitReady = directDebitState === DirectDebitMandateTabState.ACTIVE && !nonPaymentSuspended;
  const accountComplete = bankReady && kybReady && receiptsReady && directDebitReady;

  const handlePublish = async () => {
    setAttempted(true);
    try {
      await onConfirm(
        Object.fromEntries(
          ASSOCIATION_LEGAL_DOCUMENTS.map((type) => [
            type,
            { accepted: isTermAccepted(type), version: termsState?.[type]?.version || null },
          ]),
        ),
      );
    } catch (err) {
      if (isLegalVersionOutdated(err)) {
        // A new version was published while this dialog was open: show it, and ask again.
        setTermsChecked({});
        setTermsState(null);
        loadTermsState();
        setAttempted(false);
        setPublishError(tLegal('outdated'));
        return;
      }
      setPublishError(t('publishRefused'));
    }
  };

  return (
    <div className="ov on" onClick={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="mod mod-md">
        <div className="mod-h">
          <h3>{t('title')}</h3>
          <button className="mod-x" onClick={onClose}>✕</button>
        </div>

        <div className="mod-b">
          {/* — Required — */}
          <div className="pp-section">
            <div className="pp-section-title">{t('required.section')}</div>
            {blockers.map(({ ok, labelKey, tab }) => (
              <div key={labelKey} className={`pp-row ${ok ? 'ok' : 'missing'}`}>
                <div className="pp-row-ic">{ok ? '✓' : '!'}</div>
                <div className="pp-row-lbl">{t(labelKey as Parameters<typeof t>[0])}</div>
                {!ok && (
                  <button
                    className="pp-row-link"
                    onClick={() => { onClose(); }}
                    data-tab={tab}
                  >
                    {t('fill')}
                  </button>
                )}
              </div>
            ))}
          </div>

          {/* — Recommended — */}
          <div className="pp-section">
            <div className="pp-section-title">{t('recommended.section')}</div>
            {boosters.map(({ ok, warn, labelKey, tab }) => {
              const cls = ok ? 'ok' : 'boost';
              const ic = ok ? '✓' : warn ? '⚠' : '★';
              return (
                <div key={labelKey} className={`pp-row ${cls}`}>
                  <div className="pp-row-ic">{ic}</div>
                  <div className="pp-row-lbl">{t(labelKey as Parameters<typeof t>[0])}</div>
                  {!ok && (
                    <button
                      className="pp-row-link"
                      onClick={() => { onClose(); }}
                      data-tab={tab}
                    >
                      {t('add')}
                    </button>
                  )}
                </div>
              );
            })}
          </div>

          {/* — Association terms and privacy policy (art. 1740 A CGI) — */}
          <div className="pp-section">
            <div className="pp-section-title">{t('cgu.section')}</div>
            {ASSOCIATION_LEGAL_DOCUMENTS.map((type) => {
              const key = TERMS_KEYS[type] ?? type.toLowerCase();
              const accepted = isTermAccepted(type);
              return (
                <div key={type} className={`pp-row ${accepted ? 'ok' : 'missing'}`}>
                  <input
                    type="checkbox"
                    id={`pp-${key}-checkbox`}
                    checked={accepted}
                    disabled={termsState === null || termsState[type]?.accepted === true}
                    onChange={(e) => setTermsChecked((prev) => ({ ...prev, [type]: e.target.checked }))}
                  />
                  <label htmlFor={`pp-${key}-checkbox`} className="pp-row-lbl">
                    {t(`${key}.label`)}{' '}
                    <LegalLinkButton className="pp-row-link" onClick={() => setShownDocument(type)}>
                      {t(`${key}.link`)}
                    </LegalLinkButton>
                  </label>
                </div>
              );
            })}
          </div>

          {/* — Account status — */}
          <div className="pp-section">
            <div className="pp-section-title">{t('account.section')}</div>
            {accountComplete ? (
              <div className="pp-row ok">
                <div className="pp-row-ic">🚀</div>
                <div className="pp-row-lbl">{t('account.complete')}</div>
              </div>
            ) : (
              <>
                {!bankResolved ? (
                  <div className="pp-row boost">
                    <div className="pp-row-ic">⏳</div>
                    <div className="pp-row-lbl">{t('account.loading')}</div>
                  </div>
                ) : (
                  <div className={`pp-row ${BANK_ROWS[bankStatus].cls}`}>
                    <div className="pp-row-ic">{BANK_ROWS[bankStatus].icon}</div>
                    <div className="pp-row-lbl">{t(`${bankLabels}.${bankStatus}`)}</div>
                    {bankStatus === BankSetupStatus.NEEDS_DATA && bankActionUrl !== null && (
                      <a
                        className="pp-row-link"
                        href={bankActionUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                      >
                        {t('account.completeBank')}
                      </a>
                    )}
                  </div>
                )}
                <div className={`pp-row ${VERIF_ROWS[verificationStatus].cls}`}>
                  <div className="pp-row-ic">{VERIF_ROWS[verificationStatus].icon}</div>
                  <div className="pp-row-lbl">{t(`account.verif.${verificationStatus}`)}</div>
                </div>
                {mandateSigned === false && (
                  <div className="pp-row missing">
                    <div className="pp-row-ic">!</div>
                    <div className="pp-row-lbl">{t('account.mandateMissing')}</div>
                    <Link className="pp-row-link" href={`/${locale}${ROUTES.ASSOCIATION_PROFILE}?tab=mandate`}>
                      {t('account.completeReceipts')}
                    </Link>
                  </div>
                )}
                {receiptMissing !== null && receiptMissing.length > 0 && (
                  <div className="pp-row missing">
                    <div className="pp-row-ic">!</div>
                    <div className="pp-row-lbl">{t('account.receiptsMissing')}</div>
                    <Link className="pp-row-link" href={`/${locale}${ROUTES.ASSOCIATION_PROFILE}?tab=mandate`}>
                      {t('account.completeReceipts')}
                    </Link>
                  </div>
                )}
                {nonPaymentSuspended && (
                  <div className="pp-row missing">
                    <div className="pp-row-ic">!</div>
                    <div className="pp-row-lbl">{t('account.billingSuspended')}</div>
                    <Link className="pp-row-link" href={`/${locale}${ROUTES.ASSOCIATION_BILLING}`}>
                      {t('account.viewBilling')}
                    </Link>
                  </div>
                )}
                {directDebitState !== null && directDebitState !== DirectDebitMandateTabState.ACTIVE && (
                  <div className="pp-row missing">
                    <div className="pp-row-ic">!</div>
                    <div className="pp-row-lbl">
                      {t(directDebitState === DirectDebitMandateTabState.LAPSED
                        ? 'account.directDebitLapsed'
                        : 'account.directDebitMissing')}
                    </div>
                    <Link className="pp-row-link" href={`/${locale}${ROUTES.ASSOCIATION_PROFILE}?tab=debitMandate`}>
                      {t('account.signDirectDebit')}
                    </Link>
                  </div>
                )}
              </>
            )}
          </div>
        </div>

        {publishError && (
          <div className="pp-row missing">
            <div className="pp-row-ic">!</div>
            <div className="pp-row-lbl">{publishError}</div>
          </div>
        )}

        <div className="mod-f">
          <button className="btn btn-secondary" onClick={onClose}>
            {t('continueEditing')}
          </button>
          <button
            className="btn btn-primary"
            onClick={handlePublish}
            disabled={attempted}
          >
            {t('confirm')}
          </button>
        </div>
      </div>

      {shownDocument && (
        <LegalDocumentModal documentType={shownDocument} onClose={() => setShownDocument(null)} />
      )}
    </div>
  );
}
