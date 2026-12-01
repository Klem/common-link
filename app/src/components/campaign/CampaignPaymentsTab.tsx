'use client';

import { useState, useMemo, useCallback } from 'react';
import { useTranslations } from 'next-intl';
import type { UsePaymentsReturn } from '@/hooks/campaign/usePayments';
import { Donut, DONUT_PALETTE } from '@/components/ui/Donut';
import { PaymentJournal } from '@/components/campaign/PaymentJournal';
import { CampaignFundsCard } from '@/components/campaign/CampaignFundsCard';
import { CashOutReceiptDialog } from '@/components/campaign/CashOutReceiptDialog';
import { useCampaignFunds } from '@/hooks/campaign/useCampaignFunds';
import type { CampaignCashOut } from '@/types/campaignFunds';
import { PayoutDetailPanel } from '@/components/campaign/PayoutDetailPanel';
import { IssuePaymentForm } from '@/components/campaign/IssuePaymentForm';
import { ConfirmDialog } from '@/components/ui/ConfirmDialog';
import { fmtDate, fmtEur } from '@/components/campaign/payoutDisplay';
import { useToastStore } from '@/stores/toastStore';
import { PayoutStatus, isPayoutInFlight, needsBankAuthorisation } from '@/types/payment';
import type { CampaignDto } from '@/types/campaign';
import type { PayoutDto } from '@/types/payment';

interface Props {
  campaign: CampaignDto;
  payments: UsePaymentsReturn;
}

/** Preset accounting codes. Each has a `typeCodes.*` label; anything else is free text. */
const PRESET_TYPE_CODES = new Set<string>([
  '606-mat', '604-svc', '613-loc', '615-ent', '624-tma', '625-dep', '623-pub', '641-rem', '645-soc', '628-ges',
]);

export function CampaignPaymentsTab({ campaign, payments }: Props) {
  const t = useTranslations('dashboard.campaigns.payments');
  const { payouts, summary, isLoading, isSaving, error, retry, cancel, awaitingReturnPayoutId } = payments;
  const addToast = useToastStore((s) => s.addToast);
  /** Where the campaign's donations stand, and what a payment can use ("Où en sont vos dons"). */
  const funds = useCampaignFunds(campaign.id, payments.refetch);
  /** HelloAsso payout whose receipt the association is confirming. */
  const [receiptCashOut, setReceiptCashOut] = useState<CampaignCashOut | null>(null);

  /** Expense line expanded in the breakdown. One at a time, so the list never runs long. */
  const [openBreakdownCode, setOpenBreakdownCode] = useState<string | null>(null);
  /** Payout whose detail panel is open, by id — not by object, so a poll refresh keeps it live. */
  const [detailPayoutId, setDetailPayoutId] = useState<string | null>(null);
  /** Payout the association asked to cancel, awaiting its confirmation. */
  const [cancelTarget, setCancelTarget] = useState<PayoutDto | null>(null);

  /** Human label of a payout type: the translated preset, or the free text of a custom code. */
  const typeLabel = useCallback(
    (code: string) => (PRESET_TYPE_CODES.has(code) ? t(`typeCodes.${code}`) : code),
    [t],
  );

  /**
   * The backend reports payouts as not issuable — production running Bridge in demo mode, where a
   * transfer would be simulated, never sent to a bank, yet shown as settled. Better an explicitly
   * disabled button than a payment that never happened. Local and staging stay enabled, so the
   * demo journey remains exercisable. Stays enabled while the summary loads, so no misleading
   * tooltip flashes on mount.
   */
  const paymentsDisabled = summary?.paymentsEnabled === false;

  /**
   * Issues an existing payout again — the previous attempt moved no money.
   *
   * Deliberately not `submit`: re-creating would duplicate the accounting row the association
   * already filled in. Only a fresh authorisation link is needed, and the backend mints one.
   */
  const handleRetry = useCallback(async (payoutId: string) => {
    try {
      const reissued = await retry(payoutId);
      if (needsBankAuthorisation(reissued) && reissued.bridgeCheckoutUrl) {
        addToast('success', 'paymentAwaitingBank');
        window.location.href = reissued.bridgeCheckoutUrl;
        return;
      }
      addToast('success', isPayoutInFlight(reissued) ? 'paymentSubmitted' : 'paymentSuccess');
    } catch {
      addToast('error', 'paymentError');
    }
  }, [retry, addToast]);

  /**
   * Cancels the payout the association just confirmed in the dialog.
   *
   * The backend re-checks the rule under the campaign lock: a confirmation that engaged the payout
   * in the meantime wins, and this answers 409 with nothing changed.
   */
  const handleCancelConfirmed = useCallback(async () => {
    if (!cancelTarget) return;
    const payoutId = cancelTarget.id;
    setCancelTarget(null);
    try {
      await cancel(payoutId);
      addToast('success', 'paymentCancelled');
      void funds.reload();
    } catch {
      addToast('error', 'paymentCancelError');
    }
  }, [cancelTarget, cancel, addToast, funds]);

  /**
   * Settled payouts grouped by expense line, largest first. Feeds both the donut and the list below
   * it; the colour is fixed here so each list entry matches its slice.
   */
  const breakdown = useMemo(() => {
    const groups = new Map<string, PayoutDto[]>();
    payouts
      .filter((p) => p.status === PayoutStatus.CONFIRMED)
      .forEach((p) => groups.set(p.typeCode, [...(groups.get(p.typeCode) ?? []), p]));
    return [...groups.entries()]
      .map(([code, items]) => ({ code, items, total: items.reduce((s, p) => s + p.amount, 0) }))
      .sort((a, b) => b.total - a.total)
      .map((g, i) => ({ ...g, label: typeLabel(g.code), color: DONUT_PALETTE[i % DONUT_PALETTE.length] }));
  }, [payouts, typeLabel]);

  const donutSlices = useMemo(
    () => breakdown.map((g) => ({ label: g.label, value: g.total, color: g.color })),
    [breakdown],
  );

  const detailPayout = useMemo(
    () => payouts.find((p) => p.id === detailPayoutId) ?? null,
    [payouts, detailPayoutId],
  );

  return (
    <div>
      {/* ── Stats ─────────────────────────────────────────────────── */}
      <div className="cm-stats">
        <div className="cm-stat">
          <div className="cm-stat-icon">💰</div>
          <div className="cm-stat-lbl">{t('stats.availableBalance')}</div>
          <div className="cm-stat-val val-dark">
            {funds.funds ? fmtEur(funds.funds.disbursable) : '—'}
          </div>
          <div className="cm-stat-sub">{t('stats.availableSub')}</div>
        </div>
        <div className="cm-stat">
          <div className="cm-stat-icon">📤</div>
          <div className="cm-stat-lbl">{t('stats.paid')}</div>
          <div className="cm-stat-val val-amber-color">
            {summary ? fmtEur(summary.confirmedAmount) : '—'}
          </div>
          {summary && (
            <div className="cm-stat-sub">
              {summary.confirmedCount} pmt{summary.confirmedCount !== 1 ? 's' : ''}
            </div>
          )}
        </div>
        <div className="cm-stat">
          <div className="cm-stat-icon">⏳</div>
          <div className="cm-stat-lbl">{t('stats.pending')}</div>
          <div className="cm-stat-val val-teal">
            {summary ? fmtEur(summary.pendingAmount) : '—'}
          </div>
        </div>
        <div className="cm-stat">
          <div className="cm-stat-icon">⚡</div>
          <div className="cm-stat-lbl">{t('stats.transactions')}</div>
          <div className="cm-stat-val val-teal">
            {summary?.txTotal ?? '—'}
          </div>
        </div>
        <div className="cm-stat">
          <div className="cm-stat-icon">💚</div>
          <div className="cm-stat-lbl">{t('stats.confirmed')}</div>
          <div className="cm-stat-val val-dark">
            {summary?.txConfirmed ?? '—'}
          </div>
        </div>
      </div>

      {/* ── Where the donations stand (HelloAsso payouts) ─────────────── */}
      <div className="mb-18">
        <CampaignFundsCard
          funds={funds.funds}
          isLoading={funds.isLoading}
          error={funds.error}
          refreshing={funds.refreshing}
          onRefresh={() => { void funds.refresh(); }}
          onOpenReceipt={setReceiptCashOut}
        />
      </div>

      {/* ── Two-column grid: issue on the left, what was spent on the right ─ */}
      <div className="pay-form-grid mb-18">
        <IssuePaymentForm
          campaignId={campaign.id}
          submit={payments.submit}
          isSaving={isSaving}
          paymentsDisabled={paymentsDisabled}
          funds={funds.funds}
          fundsLoading={funds.isLoading}
          onFundsChanged={() => {
            void funds.reload();
            // A refusal at the confirm step leaves a PENDING payout the journal must show.
            void payments.refetch(true);
          }}
        />

        <div className="cm-card">
          <div className="cm-card-title">{t('breakdown.title')}</div>
          {/* Chart on the left, its lines on the right — the list is the chart's legend, and each
              entry expands into the transactions behind its slice. */}
          <div className="breakdown-split">
            <div className="cm-donut-center">
              <Donut
                slices={donutSlices}
                emptyKey="campaigns.payments.breakdown.empty"
                legend={false}
                size={220}
              />
            </div>

            {breakdown.length > 0 && (
              <div className="breakdown-list">
                {breakdown.map((g) => (
                  <details
                    key={g.code}
                    className="breakdown-item"
                    open={openBreakdownCode === g.code}
                    onToggle={(e) => {
                      const { open } = e.currentTarget;
                      setOpenBreakdownCode((cur) => (open ? g.code : cur === g.code ? null : cur));
                    }}
                  >
                    <summary className="breakdown-summary">
                      <span className="breakdown-dot" style={{ background: g.color }} />
                      <span className="breakdown-label" title={g.label}>{g.label}</span>
                      <span className="breakdown-count">{t('breakdown.count', { count: g.items.length })}</span>
                      <span className="breakdown-total">{fmtEur(g.total)}</span>
                      <span className="breakdown-chev" aria-hidden="true">▾</span>
                    </summary>
                    <div className="breakdown-body">
                      {g.items.map((p) => (
                        <div key={p.id} className="pay-row">
                          <div className="pay-row-main">
                            <div className="pay-row-name">{p.payeeName}</div>
                            <div className="cm-hint-sm">{fmtDate(p.createdAt)}</div>
                          </div>
                          <span className="pay-row-amount">{fmtEur(p.amount)}</span>
                        </div>
                      ))}
                    </div>
                  </details>
                ))}
              </div>
            )}
          </div>
        </div>
      </div>

      {/* ── Journal ───────────────────────────────────────────────── */}
      <PaymentJournal
        campaignId={campaign.id}
        payouts={payouts}
        isLoading={isLoading}
        error={error}
        isSaving={isSaving}
        awaitingReturnPayoutId={awaitingReturnPayoutId}
        typeLabel={typeLabel}
        onRetry={handleRetry}
        onCancel={setCancelTarget}
        onOpen={(p) => setDetailPayoutId(p.id)}
        onProofSaved={() => void payments.refetch(true)}
      />

      <PayoutDetailPanel
        payout={detailPayout}
        reference={detailPayout?.bridgePaymentTransactionId ?? ''}
        typeLabel={detailPayout ? typeLabel(detailPayout.typeCode) : ''}
        awaitingReturnPayoutId={awaitingReturnPayoutId}
        isSaving={isSaving}
        onRetry={handleRetry}
        onCancel={setCancelTarget}
        onClose={() => setDetailPayoutId(null)}
      />

      <ConfirmDialog
        isOpen={cancelTarget !== null}
        title={t('history.cancelConfirm.title')}
        message={t('history.cancelConfirm.message', {
          amount: cancelTarget ? fmtEur(cancelTarget.amount) : '',
          payee: cancelTarget?.payeeName ?? '',
        })}
        confirmLabel={t('history.cancelConfirm.submit')}
        cancelLabel={t('history.cancelConfirm.keep')}
        onConfirm={handleCancelConfirmed}
        onCancel={() => setCancelTarget(null)}
      />

      <CashOutReceiptDialog
        cashOut={receiptCashOut}
        onClose={() => setReceiptCashOut(null)}
        onConfirm={funds.confirmReceipt}
      />
    </div>
  );
}
