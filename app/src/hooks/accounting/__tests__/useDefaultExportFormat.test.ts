import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { useDefaultExportFormat } from '../useDefaultExportFormat';
import { readStoredDefaultFormat, writeDefaultFormat } from '@/lib/accountingPreferences';

const ASSOCIATION = 'asso-1';
const PROFILES = [{ id: 'p-morel' }];

describe('useDefaultExportFormat', () => {
  beforeEach(() => window.localStorage.clear());
  afterEach(() => vi.restoreAllMocks());

  it('stays unresolved until the association and the formats are loaded', () => {
    writeDefaultFormat(ASSOCIATION, 'p:p-morel');
    const { result, rerender } = renderHook(
      ({ id, profiles }: { id: string | null; profiles: { id: string }[] | null }) => useDefaultExportFormat(id, profiles),
      { initialProps: { id: null as string | null, profiles: null as { id: string }[] | null } },
    );
    expect(result.current.formatKey).toBeNull();

    rerender({ id: ASSOCIATION, profiles: null });
    expect(result.current.formatKey).toBeNull();

    rerender({ id: ASSOCIATION, profiles: PROFILES });
    expect(result.current.formatKey).toBe('p:p-morel');
  });

  it('falls back to BasiCompta for a deleted format', () => {
    writeDefaultFormat(ASSOCIATION, 'p:gone');
    const { result } = renderHook(() => useDefaultExportFormat(ASSOCIATION, PROFILES));
    expect(result.current.formatKey).toBe('basicompta');
  });

  it('stores a new default, kept for the page view when the storage is unavailable', () => {
    const { result } = renderHook(() => useDefaultExportFormat(ASSOCIATION, PROFILES));
    act(() => result.current.setFormatKey('p:p-morel'));
    expect(result.current.formatKey).toBe('p:p-morel');
    expect(readStoredDefaultFormat(ASSOCIATION)).toBe('p:p-morel');

    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('quota'); });
    act(() => result.current.setFormatKey('basicompta'));
    expect(result.current.formatKey).toBe('basicompta');
  });

  it('re-reads the stored preference on reload (the editor reset it after a delete)', () => {
    writeDefaultFormat(ASSOCIATION, 'p:p-morel');
    const { result } = renderHook(() => useDefaultExportFormat(ASSOCIATION, PROFILES));
    expect(result.current.formatKey).toBe('p:p-morel');

    writeDefaultFormat(ASSOCIATION, 'basicompta');
    act(() => result.current.reload());
    expect(result.current.formatKey).toBe('basicompta');
  });
});
