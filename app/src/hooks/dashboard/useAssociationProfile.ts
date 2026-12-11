'use client';

import { useState, useEffect } from 'react';
import { isAxiosError } from 'axios';
import { getAssociationProfile, updateAssociationProfile } from '@/lib/api/association';
import { useToastStore } from '@/stores/toastStore';
import type { AssociationProfileDto, UpdateAssociationProfileRequest } from '@/types/association';

/** Return type of {@link useAssociationProfile}. */
interface UseAssociationProfileReturn {
  /** The loaded profile, or null while loading or on error. */
  profile: AssociationProfileDto | null;
  /** True while the initial `GET /api/association/me` fetch is in-flight. */
  isLoading: boolean;
  /**
   * i18n error key set when the last fetch failed (the initial one or a {@link refreshProfile}), or null; reset when
   * a {@link refreshProfile} starts. A loaded `profile` is kept when a refresh fails.
   */
  error: string | null;
  /** True for one render cycle after a successful `updateProfile` call. */
  isSuccess: boolean;
  /**
   * Sends a `PATCH /api/association/me` request and updates local state on success.
   * Enqueues a success or error toast via `useToastStore`; the SIREN refusals get their own message
   * (see {@link PROFILE_ERROR_TOASTS}). Never rejects.
   *
   * @param data - Partial profile update payload.
   * @param silent - If true, suppresses the success toast (used for autosave).
   * @returns True when the profile was saved, false when the server refused it or failed.
   */
  updateProfile: (data: UpdateAssociationProfileRequest, silent?: boolean) => Promise<boolean>;
  /**
   * Re-fetches the profile from the server and updates local state: clears `error` when it starts (a « Réessayer »
   * shows its loading state, not the previous error), sets it again when the fetch fails. Never rejects.
   */
  refreshProfile: () => Promise<void>;
}

/**
 * Toast keys (namespace `common`) of the coded refusals of `PATCH /api/association/me`, by Problem Detail `code`
 * (billing sprint F2, « SIREN, si votre association en a un »). Any other failure → `errors.serverError`.
 */
const PROFILE_ERROR_TOASTS: Record<string, string> = {
  SIREN_ALREADY_REGISTERED: 'errors.sirenAlreadyRegistered',
  SIREN_RNA_MISMATCH: 'errors.sirenRnaMismatch',
};

/**
 * Hook that loads and manages the authenticated association's profile.
 *
 * Fetches the profile once on mount. The `cancelled` flag inside the effect
 * prevents state updates if the component unmounts before the fetch resolves
 * (avoids React "update on unmounted component" warnings).
 *
 * @returns Profile data, loading/error/success state, and an `updateProfile` action.
 */
export function useAssociationProfile(): UseAssociationProfileReturn {
  const [profile, setProfile] = useState<AssociationProfileDto | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [isSuccess, setIsSuccess] = useState(false);
  const { addToast } = useToastStore();

  useEffect(() => {
    let cancelled = false;
    getAssociationProfile()
      .then((data) => {
        if (!cancelled) setProfile(data);
      })
      .catch(() => {
        if (!cancelled) setError('errors.serverError');
      })
      .finally(() => {
        if (!cancelled) setIsLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const updateProfile = async (
    data: UpdateAssociationProfileRequest,
    silent = false,
  ): Promise<boolean> => {
    setIsSuccess(false);
    try {
      const updated = await updateAssociationProfile(data);
      setProfile(updated);
      setIsSuccess(true);
      if (!silent) addToast('success', 'profileUpdated');
      return true;
    } catch (err) {
      const code = isAxiosError(err)
        ? (err.response?.data as { code?: string } | undefined)?.code
        : undefined;
      addToast('error', (code && PROFILE_ERROR_TOASTS[code]) || 'errors.serverError');
      return false;
    }
  };

  const refreshProfile = async (): Promise<void> => {
    setError(null);
    try {
      const data = await getAssociationProfile();
      setProfile(data);
    } catch {
      setError('errors.serverError');
    }
  };

  return { profile, isLoading, error, isSuccess, updateProfile, refreshProfile };
}
