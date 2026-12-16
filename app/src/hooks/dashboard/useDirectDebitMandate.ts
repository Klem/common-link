'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  cancelDirectDebitMandateRequest,
  directDebitMandateFailureOf,
  downloadDirectDebitMandatePdf,
  getDirectDebitMandateState,
  requestDirectDebitMandateSignature,
  resumeDirectDebitMandateSignature,
  revokeDirectDebitMandate,
} from '@/lib/api/directDebitMandate';
import { useToastStore } from '@/stores/toastStore';
import {
  DirectDebitMandateTabState,
  type DirectDebitMandateFailure,
  type DirectDebitMandateSignatureKind,
  type DirectDebitMandateSignatureRequest,
  type DirectDebitMandateSignatureResponse,
  type DirectDebitMandateStateDto,
} from '@/types/directDebitMandate';

/**
 * Re-read period while a signature awaits Qonto's confirmation: only the webhook (then the re-read at Qonto) or the
 * hourly reconciler move the state on the server, and the tab reads the database only.
 */
export const DIRECT_DEBIT_MANDATE_POLL_MS = 10_000;

/** Outcome of an action of the tab: done, or the refusal the tab explains. */
export type DirectDebitMandateActionResult = { ok: true } | { ok: false; failure: DirectDebitMandateFailure };

interface UseDirectDebitMandateReturn {
  /** Last state read; null until the first read succeeds. */
  state: DirectDebitMandateStateDto | null;
  /** True until the first read ends. */
  isLoading: boolean;
  /** The last read failed (the tab then keeps the previous state, or shows nothing on the first read). */
  loadFailed: boolean;
  /** Re-reads the state silently. */
  refresh: () => Promise<void>;
  /**
   * Records the signer declaration and opens Qonto's signing page in a new tab. Must be called synchronously from the
   * click: the tab is opened before the request, a tab opened after a wait is blocked by the browser.
   */
  sign: (kind: DirectDebitMandateSignatureKind, request: DirectDebitMandateSignatureRequest) => Promise<DirectDebitMandateActionResult>;
  /** "Reprendre la signature": reopens the pending signing page, same rule as {@link sign} for the tab. */
  resume: () => Promise<DirectDebitMandateActionResult>;
  /** « Annuler cette demande » (Q6): cancels the request awaiting its signature; the new state is applied on success. */
  cancelRequest: () => Promise<DirectDebitMandateActionResult>;
  /** Revokes the mandate at Qonto; the new state is applied on success, with a neutral notification (Q4). */
  revoke: () => Promise<DirectDebitMandateActionResult>;
  /** Downloads the PDF of the mandate shown; a failure is toasted. */
  downloadPdf: () => Promise<void>;
}

/** Whether the association awaits Qonto's confirmation of a signature (first one, after a revocation, or a replacement). */
export function isAwaitingSignature(state: DirectDebitMandateStateDto | null): boolean {
  return state !== null && (state.state === DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS || state.replacementInProgress);
}

/** Opens an empty tab for Qonto's page, cut from this window (`noopener` would make `window.open` return null). */
function openSigningTab(): Window | null {
  const tab = window.open('about:blank', '_blank');
  if (tab) tab.opener = null;
  return tab;
}

/** Sends the opened tab to Qonto's page; when the browser blocked the tab, this window goes there instead. */
function showSigningPage(tab: Window | null, signUrl: string): void {
  if (tab && !tab.closed) tab.location.href = signUrl;
  else window.location.assign(signUrl);
}

/**
 * Loads the SEPA direct debit mandate of the authenticated association and exposes its actions. The state is re-read
 * every {@link DIRECT_DEBIT_MANDATE_POLL_MS} while a signature awaits Qonto's confirmation, and whenever the window
 * gets the focus back (the signature happens in another tab); the signature confirmed is toasted once.
 */
export function useDirectDebitMandate(): UseDirectDebitMandateReturn {
  const [state, setState] = useState<DirectDebitMandateStateDto | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);
  const { addToast } = useToastStore();
  const previous = useRef<DirectDebitMandateStateDto | null>(null);

  const apply = useCallback((next: DirectDebitMandateStateDto) => {
    const before = previous.current;
    const signedNow = before !== null && isAwaitingSignature(before)
      && next.state === DirectDebitMandateTabState.ACTIVE && !next.replacementInProgress;
    if (signedNow) {
      addToast('success', before.replacementInProgress ? 'directDebitMandateReplaced' : 'directDebitMandateSigned');
    }
    previous.current = next;
    setState(next);
  }, [addToast]);

  const refresh = useCallback(async () => {
    try {
      apply(await getDirectDebitMandateState());
      setLoadFailed(false);
    } catch {
      setLoadFailed(true);
    } finally {
      setIsLoading(false);
    }
  }, [apply]);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const awaiting = isAwaitingSignature(state);
  useEffect(() => {
    if (!awaiting) return undefined;
    const id = window.setInterval(() => { void refresh(); }, DIRECT_DEBIT_MANDATE_POLL_MS);
    return () => window.clearInterval(id);
  }, [awaiting, refresh]);

  useEffect(() => {
    const onFocus = () => { void refresh(); };
    window.addEventListener('focus', onFocus);
    return () => window.removeEventListener('focus', onFocus);
  }, [refresh]);

  /** Opens the tab, asks for the signing page, then re-reads; a 409 means the state moved: re-read it too. */
  const openSigning = useCallback(
    async (call: () => Promise<DirectDebitMandateSignatureResponse>): Promise<DirectDebitMandateActionResult> => {
      const tab = openSigningTab();
      try {
        const { signUrl } = await call();
        showSigningPage(tab, signUrl);
        await refresh();
        return { ok: true };
      } catch (error) {
        tab?.close();
        const failure = directDebitMandateFailureOf(error);
        if (failure.status === 409) await refresh();
        return { ok: false, failure };
      }
    },
    [refresh],
  );

  const sign = useCallback(
    (kind: DirectDebitMandateSignatureKind, request: DirectDebitMandateSignatureRequest) =>
      openSigning(() => requestDirectDebitMandateSignature(kind, request)),
    [openSigning],
  );

  const resume = useCallback(() => openSigning(resumeDirectDebitMandateSignature), [openSigning]);

  const cancelRequest = useCallback(async (): Promise<DirectDebitMandateActionResult> => {
    try {
      apply(await cancelDirectDebitMandateRequest());
      return { ok: true };
    } catch (error) {
      const failure = directDebitMandateFailureOf(error);
      if (failure.status === 409) await refresh();
      return { ok: false, failure };
    }
  }, [apply, refresh]);

  // Q4 (15/12): the button is offered only when nothing is published nor due, so nothing is suspended in practice:
  // a neutral notification, « Mandat de prélèvement révoqué. ».
  const revoke = useCallback(async (): Promise<DirectDebitMandateActionResult> => {
    try {
      apply(await revokeDirectDebitMandate());
      addToast('info', 'directDebitMandateRevoked');
      return { ok: true };
    } catch (error) {
      const failure = directDebitMandateFailureOf(error);
      if (failure.status === 409) await refresh();
      return { ok: false, failure };
    }
  }, [apply, addToast, refresh]);

  const downloadPdf = useCallback(async () => {
    try {
      await downloadDirectDebitMandatePdf();
    } catch {
      addToast('error', 'errors.serverError');
    }
  }, [addToast]);

  return { state, isLoading, loadFailed, refresh, sign, resume, cancelRequest, revoke, downloadPdf };
}
