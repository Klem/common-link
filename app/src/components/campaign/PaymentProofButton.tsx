'use client';

import { useTranslations } from 'next-intl';
import type { PayoutProofDto } from '@/types/payment';

/** Props of {@link PaymentProofButton}. */
export interface PaymentProofButtonProps {
  /** Proof of the payout, null when none. */
  proof: PayoutProofDto | null;
  /** Opens the proof dialog of the row. */
  onClick: () => void;
}

/**
 * Proof (« justificatif ») cell button of a payout, whatever its status (mock-up `rowHtml`): 📎 when a proof exists, titled with
 * its reference (or file name); otherwise a discreet « +📎 » that only shows on row hover or focus — a proof is
 * optional and never pushed forward. Shared by the Données tab of the accounting page and the payments journal.
 */
export function PaymentProofButton({ proof, onClick }: PaymentProofButtonProps) {
  const t = useTranslations('dashboard.association.accounting.proof.button');
  if (proof) {
    const name = proof.reference ?? proof.fileName;
    const title = name ? t('has', { name }) : t('hasNoName');
    return (
      <button type="button" className="acx-clip has" title={title} aria-label={title} onClick={onClick}>
        📎
      </button>
    );
  }
  return (
    <button type="button" className="acx-clip add" title={t('add')} aria-label={t('add')} onClick={onClick}>
      +📎
    </button>
  );
}
