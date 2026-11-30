import { describe, it, expect, vi, beforeEach } from 'vitest';
import { downloadDonorsCsv } from '../donor-campaign';
import { DonorSort, SortDirection } from '@/types/donor-campaign';

const { mockGet } = vi.hoisted(() => ({ mockGet: vi.fn() }));
vi.mock('@/lib/api', () => ({ default: { get: mockGet } }));

describe('downloadDonorsCsv', () => {
  beforeEach(() => {
    mockGet.mockReset();
  });

  it('asks the server CSV in the given sort and keeps the Content-Disposition name', async () => {
    const blob = new Blob(['x'], { type: 'text/csv' });
    mockGet.mockResolvedValue({
      data: blob,
      headers: { 'content-disposition': "attachment; filename=\"donateurs-ecole.csv\"; filename*=UTF-8''donateurs-%C3%A9cole.csv" },
    });

    const file = await downloadDonorsCsv('camp-1', DonorSort.NAME, SortDirection.ASC);

    expect(mockGet).toHaveBeenCalledWith('/api/campaigns/camp-1/donors/export', {
      params: { sort: 'name', direction: 'asc' },
      responseType: 'blob',
      // Silent: the Donors tab reports every failure itself (no double toast on 5xx).
      silentErrors: true,
    });
    expect(file).toEqual({ blob, fileName: 'donateurs-école.csv' });
  });

  it('falls back to donateurs.csv when the header carries no name', async () => {
    mockGet.mockResolvedValue({ data: new Blob(['x']), headers: {} });

    const file = await downloadDonorsCsv('camp-1');

    expect(mockGet).toHaveBeenCalledWith('/api/campaigns/camp-1/donors/export', {
      params: { sort: 'amount', direction: 'desc' },
      responseType: 'blob',
      silentErrors: true,
    });
    expect(file.fileName).toBe('donateurs.csv');
  });
});
