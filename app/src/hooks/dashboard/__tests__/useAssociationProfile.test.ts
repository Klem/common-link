import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { useAssociationProfile } from '@/hooks/dashboard/useAssociationProfile';
import { getAssociationProfile } from '@/lib/api/association';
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
