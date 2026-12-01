import { describe, it, expect, vi, afterEach, beforeEach } from 'vitest';
import {
  apiFormatOfKey,
  formatKeyOfProfile,
  profileIdOfFormatKey,
  readDefaultFormat,
  readDuplicateWarningDismissed,
  resolveDefaultFormat,
  writeDefaultFormat,
  writeDuplicateWarningDismissed,
} from '../accountingPreferences';

const ASSO = 'asso-1';
const profiles = [{ id: 'prof-1' }, { id: 'prof-2' }];

describe('accountingPreferences', () => {
  beforeEach(() => window.localStorage.clear());
  afterEach(() => vi.restoreAllMocks());

  it('defaults to BasiCompta and to a visible duplicates warning when nothing is stored', () => {
    expect(readDefaultFormat(ASSO, profiles)).toBe('basicompta');
    expect(readDuplicateWarningDismissed(ASSO)).toBe(false);
  });

  it('round-trips the default format and the dismissal, per association', () => {
    writeDefaultFormat(ASSO, formatKeyOfProfile('prof-2'));
    writeDuplicateWarningDismissed(ASSO);

    expect(readDefaultFormat(ASSO, profiles)).toBe('p:prof-2');
    expect(readDuplicateWarningDismissed(ASSO)).toBe(true);
    expect(readDefaultFormat('asso-2', profiles)).toBe('basicompta');
    expect(readDuplicateWarningDismissed('asso-2')).toBe(false);
  });

  it('falls back to BasiCompta when the default custom format was deleted', () => {
    writeDefaultFormat(ASSO, 'p:deleted-profile');
    expect(readDefaultFormat(ASSO, profiles)).toBe('basicompta');
    // Pure: the stored value is not rewritten by a read.
    expect(window.localStorage.getItem('commonlink.accounting.defaultFormat.asso-1')).toBe('p:deleted-profile');
  });

  it('falls back to BasiCompta for a malformed stored key', () => {
    expect(resolveDefaultFormat('xlsx', profiles)).toBe('basicompta');
    expect(resolveDefaultFormat('p:', profiles)).toBe('basicompta');
    expect(resolveDefaultFormat('basicompta', profiles)).toBe('basicompta');
  });

  it('returns defaults when the storage throws (private mode, blocked site data)', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('SecurityError');
    });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('QuotaExceededError');
    });

    expect(() => writeDefaultFormat(ASSO, 'p:prof-1')).not.toThrow();
    expect(() => writeDuplicateWarningDismissed(ASSO)).not.toThrow();
    expect(readDefaultFormat(ASSO, profiles)).toBe('basicompta');
    expect(readDuplicateWarningDismissed(ASSO)).toBe(false);
  });

  it('converts a format key to the export API value', () => {
    expect(apiFormatOfKey('basicompta')).toBe('basicompta');
    expect(apiFormatOfKey('p:3f1c')).toBe('3f1c');
    expect(profileIdOfFormatKey('basicompta')).toBeNull();
    expect(profileIdOfFormatKey('p:3f1c')).toBe('3f1c');
  });
});
