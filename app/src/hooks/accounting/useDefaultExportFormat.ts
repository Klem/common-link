'use client';

import { useCallback, useMemo, useState } from 'react';
import {
  readStoredDefaultFormat,
  resolveDefaultFormat,
  writeDefaultFormat,
} from '@/lib/accountingPreferences';

/** Default export format of the association (sprint §0.7) and its setters. */
export interface DefaultExportFormat {
  /**
   * Resolved default format key (`basicompta` or `p:<profileId>`), null until the association and its formats are
   * loaded: a custom default must never be shown or exported as BasiCompta while the formats load.
   */
  formatKey: string | null;
  /** Stores a new default format (browser storage; kept for this page view when the storage is unavailable). */
  setFormatKey: (key: string) => void;
  /** Re-reads the stored preference (after the format editor deleted the default format and fell back to BasiCompta). */
  reload: () => void;
}

/**
 * Default export format of the association, read from the browser preference once the association and its custom
 * formats are loaded, and validated against them (a deleted format falls back to BasiCompta).
 *
 * @param associationId `useAssociationProfile().profile.id`, null while loading.
 * @param profiles `useExportProfiles().data`, null while loading.
 */
export function useDefaultExportFormat(
  associationId: string | null,
  profiles: readonly { id: string }[] | null,
): DefaultExportFormat {
  const [readCount, setReadCount] = useState(0);
  // In-memory choice of this page view: survives an unavailable storage.
  const [override, setOverride] = useState<{ associationId: string; key: string } | null>(null);

  const stored = useMemo(
    () => (associationId ? readStoredDefaultFormat(associationId) : null),
    [associationId, readCount], // eslint-disable-line react-hooks/exhaustive-deps
  );

  const setFormatKey = useCallback((key: string) => {
    if (!associationId) return;
    writeDefaultFormat(associationId, key);
    setOverride({ associationId, key });
  }, [associationId]);

  const reload = useCallback(() => {
    setOverride(null);
    setReadCount((c) => c + 1);
  }, []);

  const raw = override && override.associationId === associationId ? override.key : stored;
  const formatKey = associationId && profiles ? resolveDefaultFormat(raw, profiles) : null;
  return { formatKey, setFormatKey, reload };
}
