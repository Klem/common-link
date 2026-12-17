import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import {
  DIRECT_DEBIT_MANDATE_POLL_MS,
  isAwaitingSignature,
  useDirectDebitMandate,
} from '@/hooks/dashboard/useDirectDebitMandate';
import {
  cancelDirectDebitMandateRequest,
  directDebitMandateFailureOf,
  downloadDirectDebitMandatePdf,
  getDirectDebitMandateState,
  requestDirectDebitMandateSignature,
  resumeDirectDebitMandateSignature,
  revokeDirectDebitMandate,
} from '@/lib/api/directDebitMandate';
import {
  DirectDebitMandateSignatureKind,
  DirectDebitMandateTabState,
  type DirectDebitMandateStateDto,
} from '@/types/directDebitMandate';

vi.mock('@/lib/api/directDebitMandate', () => ({
  getDirectDebitMandateState: vi.fn(),
  requestDirectDebitMandateSignature: vi.fn(),
  resumeDirectDebitMandateSignature: vi.fn(),
  revokeDirectDebitMandate: vi.fn(),
  cancelDirectDebitMandateRequest: vi.fn(),
  downloadDirectDebitMandatePdf: vi.fn(),
  directDebitMandateFailureOf: vi.fn(),
}));

const { mockAddToast } = vi.hoisted(() => ({ mockAddToast: vi.fn() }));
vi.mock('@/stores/toastStore', () => ({
  useToastStore: () => ({ addToast: mockAddToast }),
}));

const dto = (state: DirectDebitMandateTabState, extra: Partial<DirectDebitMandateStateDto> = {}): DirectDebitMandateStateDto => ({
  state,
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
  ...extra,
});

const declaration = { signerName: 'Marie Galante', signerRole: 'Trésorière', signaturePlace: 'Paris', authorised: true as const };

/** The tab `window.open` returns; `closed` and `location.href` are what the hook touches. */
function fakeTab() {
  return { opener: {} as unknown, closed: false, location: { href: 'about:blank' }, close: vi.fn() };
}

let tab: ReturnType<typeof fakeTab>;
let openSpy: ReturnType<typeof vi.spyOn>;

beforeEach(() => {
  vi.mocked(getDirectDebitMandateState).mockReset();
  vi.mocked(requestDirectDebitMandateSignature).mockReset();
  vi.mocked(resumeDirectDebitMandateSignature).mockReset();
  vi.mocked(revokeDirectDebitMandate).mockReset();
  vi.mocked(downloadDirectDebitMandatePdf).mockReset();
  vi.mocked(directDebitMandateFailureOf).mockReset();
  mockAddToast.mockReset();
  tab = fakeTab();
  openSpy = vi.spyOn(window, 'open').mockReturnValue(tab as unknown as Window);
});

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe('isAwaitingSignature', () => {
  it('is true while a signature or a replacement awaits Qonto', () => {
    expect(isAwaitingSignature(null)).toBe(false);
    expect(isAwaitingSignature(dto(DirectDebitMandateTabState.NONE))).toBe(false);
    expect(isAwaitingSignature(dto(DirectDebitMandateTabState.ACTIVE))).toBe(false);
    expect(isAwaitingSignature(dto(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS))).toBe(true);
    expect(isAwaitingSignature(dto(DirectDebitMandateTabState.LAPSED, { replacementInProgress: true }))).toBe(true);
  });
});

describe('useDirectDebitMandate — reads', () => {
  it('loads the state once, then flags a failed read without dropping it', async () => {
    vi.mocked(getDirectDebitMandateState).mockResolvedValueOnce(dto(DirectDebitMandateTabState.NONE));
    const { result } = renderHook(() => useDirectDebitMandate());

    await waitFor(() => expect(result.current.isLoading).toBe(false));
    expect(result.current.state?.state).toBe(DirectDebitMandateTabState.NONE);
    expect(result.current.loadFailed).toBe(false);

    vi.mocked(getDirectDebitMandateState).mockRejectedValueOnce(new Error('down'));
    await act(async () => { await result.current.refresh(); });
    expect(result.current.loadFailed).toBe(true);
    expect(result.current.state?.state).toBe(DirectDebitMandateTabState.NONE);
  });

  it('re-reads every poll period only while a signature awaits Qonto, and toasts the signature once', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    vi.mocked(getDirectDebitMandateState)
      .mockResolvedValueOnce(dto(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS))
      .mockResolvedValueOnce(dto(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS))
      .mockResolvedValue(dto(DirectDebitMandateTabState.ACTIVE));
    const { result } = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(result.current.state?.state).toBe(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS));

    await act(async () => { await vi.advanceTimersByTimeAsync(DIRECT_DEBIT_MANDATE_POLL_MS); });
    expect(getDirectDebitMandateState).toHaveBeenCalledTimes(2);
    await act(async () => { await vi.advanceTimersByTimeAsync(DIRECT_DEBIT_MANDATE_POLL_MS); });
    expect(result.current.state?.state).toBe(DirectDebitMandateTabState.ACTIVE);
    expect(mockAddToast).toHaveBeenCalledWith('success', 'directDebitMandateSigned');

    await act(async () => { await vi.advanceTimersByTimeAsync(DIRECT_DEBIT_MANDATE_POLL_MS * 3); });
    expect(getDirectDebitMandateState).toHaveBeenCalledTimes(3);
    expect(mockAddToast).toHaveBeenCalledTimes(1);
  });

  it('does not poll a mandate at rest', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    vi.mocked(getDirectDebitMandateState).mockResolvedValue(dto(DirectDebitMandateTabState.ACTIVE));
    const { result } = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => { await vi.advanceTimersByTimeAsync(DIRECT_DEBIT_MANDATE_POLL_MS * 3); });

    expect(getDirectDebitMandateState).toHaveBeenCalledTimes(1);
    expect(mockAddToast).not.toHaveBeenCalled();
  });

  it('toasts a replacement confirmed, not a first signature', async () => {
    vi.mocked(getDirectDebitMandateState)
      .mockResolvedValueOnce(dto(DirectDebitMandateTabState.ACTIVE, { replacementInProgress: true }))
      .mockResolvedValue(dto(DirectDebitMandateTabState.ACTIVE));
    const { result } = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(result.current.state?.replacementInProgress).toBe(true));

    await act(async () => { window.dispatchEvent(new Event('focus')); });

    await waitFor(() => expect(mockAddToast).toHaveBeenCalledWith('success', 'directDebitMandateReplaced'));
    expect(mockAddToast).toHaveBeenCalledTimes(1);
  });

  it('re-reads when the window gets the focus back', async () => {
    vi.mocked(getDirectDebitMandateState).mockResolvedValue(dto(DirectDebitMandateTabState.NONE));
    const { result } = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => { window.dispatchEvent(new Event('focus')); });

    await waitFor(() => expect(getDirectDebitMandateState).toHaveBeenCalledTimes(2));
  });
});

describe('useDirectDebitMandate — signature', () => {
  async function loaded(state = dto(DirectDebitMandateTabState.NONE)) {
    vi.mocked(getDirectDebitMandateState).mockResolvedValue(state);
    const hook = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(hook.result.current.isLoading).toBe(false));
    return hook;
  }

  it('opens the tab before the request, cut from this window, then sends it to Qonto and re-reads', async () => {
    const { result } = await loaded();
    let openedBeforeRequest = false;
    vi.mocked(requestDirectDebitMandateSignature).mockImplementation(async () => {
      openedBeforeRequest = openSpy.mock.calls.length === 1;
      return { signUrl: 'https://qonto/sign/abc' };
    });

    let outcome: unknown;
    await act(async () => { outcome = await result.current.sign(DirectDebitMandateSignatureKind.REPLACEMENT, declaration); });

    expect(outcome).toEqual({ ok: true });
    expect(openedBeforeRequest).toBe(true);
    expect(openSpy).toHaveBeenCalledWith('about:blank', '_blank');
    expect(tab.opener).toBeNull();
    expect(tab.location.href).toBe('https://qonto/sign/abc');
    expect(requestDirectDebitMandateSignature).toHaveBeenCalledWith(DirectDebitMandateSignatureKind.REPLACEMENT, declaration);
    expect(getDirectDebitMandateState).toHaveBeenCalledTimes(2);
  });

  it('goes to Qonto in this window when the browser blocked the tab', async () => {
    const { result } = await loaded();
    openSpy.mockReturnValue(null);
    const assign = vi.fn();
    vi.spyOn(window, 'location', 'get').mockReturnValue({ ...window.location, assign } as Location);
    vi.mocked(resumeDirectDebitMandateSignature).mockResolvedValue({ signUrl: 'https://qonto/sign/abc' });

    await act(async () => { await result.current.resume(); });

    expect(assign).toHaveBeenCalledWith('https://qonto/sign/abc');
  });

  it('closes the tab on a refusal and returns it, without re-reading outside a 409', async () => {
    const { result } = await loaded();
    vi.mocked(requestDirectDebitMandateSignature).mockRejectedValue(new Error('502'));
    vi.mocked(directDebitMandateFailureOf).mockReturnValue({ status: 502, code: 'QONTO_UNAVAILABLE' });

    let outcome: unknown;
    await act(async () => { outcome = await result.current.sign(DirectDebitMandateSignatureKind.SIGNATURE, declaration); });

    expect(outcome).toEqual({ ok: false, failure: { status: 502, code: 'QONTO_UNAVAILABLE' } });
    expect(tab.close).toHaveBeenCalled();
    expect(getDirectDebitMandateState).toHaveBeenCalledTimes(1);
  });

  it('re-reads the state on a 409 (it moved elsewhere)', async () => {
    const { result } = await loaded(dto(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS));
    vi.mocked(resumeDirectDebitMandateSignature).mockRejectedValue(new Error('409'));
    vi.mocked(directDebitMandateFailureOf).mockReturnValue({ status: 409, code: 'SIGNATURE_LINK_EXPIRED' });

    let outcome: unknown;
    await act(async () => { outcome = await result.current.resume(); });

    expect(outcome).toEqual({ ok: false, failure: { status: 409, code: 'SIGNATURE_LINK_EXPIRED' } });
    expect(tab.close).toHaveBeenCalled();
    expect(getDirectDebitMandateState).toHaveBeenCalledTimes(2);
  });
});

describe('useDirectDebitMandate — revocation and PDF', () => {
  it('applies the revoked state with a neutral notification (Q4)', async () => {
    vi.mocked(getDirectDebitMandateState).mockResolvedValue(dto(DirectDebitMandateTabState.ACTIVE));
    vi.mocked(revokeDirectDebitMandate).mockResolvedValue(dto(DirectDebitMandateTabState.REVOKED, { collectSuspended: true }));
    const { result } = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => { await result.current.revoke(); });

    expect(result.current.state?.state).toBe(DirectDebitMandateTabState.REVOKED);
    expect(mockAddToast).toHaveBeenCalledWith('info', 'directDebitMandateRevoked');
  });

  it('« Annuler cette demande » applies the new state without a notification', async () => {
    vi.mocked(getDirectDebitMandateState).mockResolvedValue(dto(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS));
    vi.mocked(cancelDirectDebitMandateRequest).mockResolvedValue(dto(DirectDebitMandateTabState.NONE));
    const { result } = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    let outcome: unknown;
    await act(async () => { outcome = await result.current.cancelRequest(); });

    expect(outcome).toEqual({ ok: true });
    expect(result.current.state?.state).toBe(DirectDebitMandateTabState.NONE);
    expect(mockAddToast).not.toHaveBeenCalled();
  });

  it('« Annuler cette demande » refused with 409 re-reads the state', async () => {
    vi.mocked(getDirectDebitMandateState)
      .mockResolvedValueOnce(dto(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS))
      .mockResolvedValueOnce(dto(DirectDebitMandateTabState.ACTIVE));
    vi.mocked(cancelDirectDebitMandateRequest).mockRejectedValue(new Error('409'));
    vi.mocked(directDebitMandateFailureOf).mockReturnValue({ status: 409, code: 'NO_PENDING_REQUEST' });
    const { result } = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    let outcome: unknown;
    await act(async () => { outcome = await result.current.cancelRequest(); });

    expect(outcome).toEqual({ ok: false, failure: { status: 409, code: 'NO_PENDING_REQUEST' } });
    expect(result.current.state?.state).toBe(DirectDebitMandateTabState.ACTIVE);
  });

  it('returns a refused revocation without toasting', async () => {
    vi.mocked(getDirectDebitMandateState).mockResolvedValue(dto(DirectDebitMandateTabState.ACTIVE));
    vi.mocked(revokeDirectDebitMandate).mockRejectedValue(new Error('422'));
    vi.mocked(directDebitMandateFailureOf).mockReturnValue({ status: 422, code: 'MANDATE_NOT_CANCELABLE' });
    const { result } = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    let outcome: unknown;
    await act(async () => { outcome = await result.current.revoke(); });

    expect(outcome).toEqual({ ok: false, failure: { status: 422, code: 'MANDATE_NOT_CANCELABLE' } });
    expect(result.current.state?.state).toBe(DirectDebitMandateTabState.ACTIVE);
    expect(mockAddToast).not.toHaveBeenCalled();
  });

  it('toasts a failed download', async () => {
    vi.mocked(getDirectDebitMandateState).mockResolvedValue(dto(DirectDebitMandateTabState.ACTIVE));
    vi.mocked(downloadDirectDebitMandatePdf).mockRejectedValue(new Error('404'));
    const { result } = renderHook(() => useDirectDebitMandate());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => { await result.current.downloadPdf(); });

    expect(mockAddToast).toHaveBeenCalledWith('error', 'errors.serverError');
  });
});
