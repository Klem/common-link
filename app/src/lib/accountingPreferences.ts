import { BASICOMPTA_FORMAT } from '@/types/accounting';

/**
 * Browser preferences of the accounting page (sprint §0.7), kept in `localStorage` only (no server): the default
 * export format and the « Ne plus afficher » of the bank-duplicates warning. Keys are suffixed with the association
 * id; every read / write survives an unavailable storage (private mode, quota, SSR) and falls back to defaults.
 *
 * The default format is stored as a format key: {@link BASICOMPTA_FORMAT} or `p:<profileId>`. The export API
 * expects the bare profile id instead: convert with {@link apiFormatOfKey}.
 */

const DEFAULT_FORMAT_PREFIX = 'commonlink.accounting.defaultFormat.';
const DUPLICATE_WARNING_PREFIX = 'commonlink.accounting.duplicateWarningDismissed.';
const PROFILE_KEY_PREFIX = 'p:';

/** Format key of a custom format (`p:<profileId>`). */
export function formatKeyOfProfile(profileId: string): string {
  return `${PROFILE_KEY_PREFIX}${profileId}`;
}

/** Custom format id of a format key, or null for BasiCompta / an unknown key. */
export function profileIdOfFormatKey(key: string): string | null {
  return key.startsWith(PROFILE_KEY_PREFIX) && key.length > PROFILE_KEY_PREFIX.length
    ? key.slice(PROFILE_KEY_PREFIX.length)
    : null;
}

/**
 * Value of the export API's `format` for a format key: `basicompta`, or the bare profile id.
 *
 * @param key {@link BASICOMPTA_FORMAT} or `p:<profileId>`; anything else maps to BasiCompta.
 */
export function apiFormatOfKey(key: string): string {
  return profileIdOfFormatKey(key) ?? BASICOMPTA_FORMAT;
}

function storageGet(key: string): string | null {
  if (typeof window === 'undefined') return null;
  try {
    return window.localStorage.getItem(key);
  } catch {
    return null;
  }
}

function storageSet(key: string, value: string): void {
  if (typeof window === 'undefined') return;
  try {
    window.localStorage.setItem(key, value);
  } catch {
    // Storage unavailable: the preference only lasts for this page view.
  }
}

/**
 * Raw default format key stored for an association, null when none or when the storage is unavailable.
 * Prefer {@link readDefaultFormat}, which validates it against the existing formats.
 */
export function readStoredDefaultFormat(associationId: string): string | null {
  return storageGet(DEFAULT_FORMAT_PREFIX + associationId);
}

/**
 * Resolves a stored default format key against the association's custom formats (pure, never writes): a missing
 * or malformed key, or a `p:` key whose format was deleted, falls back to {@link BASICOMPTA_FORMAT}.
 *
 * Call it once the formats are loaded: an empty list while loading would discard a valid custom default.
 *
 * @param stored stored key (or null).
 * @param profiles the association's custom formats, as loaded.
 */
export function resolveDefaultFormat(stored: string | null, profiles: readonly { id: string }[]): string {
  if (stored === null) return BASICOMPTA_FORMAT;
  const profileId = profileIdOfFormatKey(stored);
  if (profileId !== null) {
    return profiles.some((p) => p.id === profileId) ? stored : BASICOMPTA_FORMAT;
  }
  return BASICOMPTA_FORMAT;
}

/**
 * Default export format key of an association, validated against its custom formats (see
 * {@link resolveDefaultFormat}): {@link BASICOMPTA_FORMAT} or `p:<profileId>`.
 *
 * @param associationId suffix of the storage key.
 * @param profiles the association's custom formats, once loaded.
 */
export function readDefaultFormat(associationId: string, profiles: readonly { id: string }[]): string {
  return resolveDefaultFormat(readStoredDefaultFormat(associationId), profiles);
}

/**
 * Stores the default export format key of an association (silently ignored when the storage is unavailable).
 *
 * @param key {@link BASICOMPTA_FORMAT} or `p:<profileId>` (see {@link formatKeyOfProfile}).
 */
export function writeDefaultFormat(associationId: string, key: string): void {
  storageSet(DEFAULT_FORMAT_PREFIX + associationId, key);
}

/** Whether the association dismissed the bank-duplicates warning; false when unknown or storage unavailable. */
export function readDuplicateWarningDismissed(associationId: string): boolean {
  return storageGet(DUPLICATE_WARNING_PREFIX + associationId) === 'true';
}

/** Remembers that the association dismissed the bank-duplicates warning (« Ne plus afficher »). */
export function writeDuplicateWarningDismissed(associationId: string): void {
  storageSet(DUPLICATE_WARNING_PREFIX + associationId, 'true');
}
