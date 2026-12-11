import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { useAssociationProfile } from '@/hooks/dashboard/useAssociationProfile';
import { getAssociationProfile, updateAssociationProfile } from '@/lib/api/association';
import { useToastStore } from '@/stores/toastStore';
import { AxiosError, type AxiosResponse } from 'axios';
import type { AssociationProfileDto } from '@/types/association';

vi.mock('@/lib/api/association', () => ({
  getAssociationProfile: vi.fn(),
  updateAssociationProfile: vi.fn(),
}));

const profile = { id: 'asso-1', name: 'Les Amis du Jardin' } as unknown as AssociationProfileDto;

beforeEach(() => {
  vi.mocked(getAssociationProfile).mockReset();
});

describe('useAssociationProfile.refreshProfile', () => {
  it('clears the error of a failed initial load as soon as the retry starts, then holds the profile', async () => {
    vi.mocked(getAssociationProfile).mockRejectedValueOnce(new Error('down'));
    const { result } = renderHook(() => useAssociationProfile());
    await waitFor(() => expect(result.current.error).toBe('errors.serverError'));

    let resolve!: (p: AssociationProfileDto) => void;
    vi.mocked(getAssociationProfile).mockReturnValueOnce(new Promise((r) => { resolve = r; }));
    let pending!: Promise<void>;
    act(() => { pending = result.current.refreshProfile(); });

    // During the retry: no stale error (the export window shows its loading state, not the previous failure).
    expect(result.current.error).toBeNull();
    expect(result.current.profile).toBeNull();

    await act(async () => { resolve(profile); await pending; });
    expect(result.current.profile).toEqual(profile);
    expect(result.current.error).toBeNull();
  });

  it('sets the error again when the retry fails too', async () => {
    vi.mocked(getAssociationProfile).mockRejectedValue(new Error('down'));
    const { result } = renderHook(() => useAssociationProfile());
    await waitFor(() => expect(result.current.error).toBe('errors.serverError'));

    await act(async () => { await result.current.refreshProfile(); });

    expect(result.current.error).toBe('errors.serverError');
    expect(result.current.profile).toBeNull();
  });

  it('keeps a loaded profile when a refresh fails', async () => {
    vi.mocked(getAssociationProfile).mockResolvedValueOnce(profile).mockRejectedValueOnce(new Error('down'));
    const { result } = renderHook(() => useAssociationProfile());
    await waitFor(() => expect(result.current.profile).toEqual(profile));

    await act(async () => { await result.current.refreshProfile(); });

    expect(result.current.profile).toEqual(profile);
    expect(result.current.error).toBe('errors.serverError');
  });
});

/** An Axios error carrying a Problem Detail body, as the API's coded refusals. */
function refusal(status: number, data: Record<string, unknown>): AxiosError {
  const err = new AxiosError('refused');
  err.response = { status, data } as AxiosResponse;
  return err;
}

describe('useAssociationProfile.updateProfile', () => {
  beforeEach(() => {
    vi.mocked(updateAssociationProfile).mockReset();
    vi.mocked(getAssociationProfile).mockResolvedValue(profile);
    useToastStore.setState({ toasts: [] });
  });

  const lastToast = () => useToastStore.getState().toasts.at(-1);

  it('returns true and stores the saved profile', async () => {
    const saved = { ...profile, siren: '404833048' } as AssociationProfileDto;
    vi.mocked(updateAssociationProfile).mockResolvedValueOnce(saved);
    const { result } = renderHook(() => useAssociationProfile());

    let ok = false;
    await act(async () => { ok = await result.current.updateProfile({ siren: '404833048' }, true); });

    expect(ok).toBe(true);
    expect(result.current.profile).toEqual(saved);
  });

  it.each([
    ['SIREN_ALREADY_REGISTERED', 409, 'errors.sirenAlreadyRegistered'],
    ['SIREN_RNA_MISMATCH', 422, 'errors.sirenRnaMismatch'],
  ])('a %s refusal returns false with its own error toast', async (code, status, key) => {
    vi.mocked(updateAssociationProfile).mockRejectedValueOnce(refusal(status, { code }));
    const { result } = renderHook(() => useAssociationProfile());

    let ok = true;
    await act(async () => { ok = await result.current.updateProfile({ siren: '404833048' }, true); });

    expect(ok).toBe(false);
    expect(lastToast()).toMatchObject({ type: 'error', messageKey: key });
  });

  it('any other failure returns false with the generic error toast', async () => {
    vi.mocked(updateAssociationProfile).mockRejectedValueOnce(refusal(500, {}));
    const { result } = renderHook(() => useAssociationProfile());

    let ok = true;
    await act(async () => { ok = await result.current.updateProfile({ phone: '0102030405' }); });

    expect(ok).toBe(false);
    expect(lastToast()).toMatchObject({ type: 'error', messageKey: 'errors.serverError' });
  });
});
