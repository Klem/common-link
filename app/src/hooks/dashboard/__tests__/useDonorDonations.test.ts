import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { useDonorDonations } from '@/hooks/dashboard/useDonorDonations';
import { getDonorDonations } from '@/lib/api/donor';
import { DonorDonationSort } from '@/types/donor';
import { SortDirection } from '@/types/donor-campaign';

vi.mock('@/lib/api/donor', () => ({
  getDonorDonations: vi.fn(),
}));

const emptyPage = {
  content: [],
  totalElements: 0,
  totalPages: 0,
  number: 0,
  size: 20,
  first: true,
  last: true,
};

beforeEach(() => {
  vi.mocked(getDonorDonations).mockReset().mockResolvedValue(emptyPage);
});

describe('useDonorDonations', () => {
  it('sends no sort until a column is chosen (server default: newest first)', async () => {
    const { result } = renderHook(() => useDonorDonations());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getDonorDonations).toHaveBeenLastCalledWith({
      page: 0,
      size: 20,
      associationId: undefined,
      year: undefined,
      sort: undefined,
      direction: undefined,
    });
    expect(result.current.sort).toBeNull();
  });

  it('toggleSort asks the server: new column in its own first direction, same column flips', async () => {
    const { result } = renderHook(() => useDonorDonations());
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    // Amount: largest first on the first click.
    act(() => result.current.toggleSort(DonorDonationSort.AMOUNT));
    await waitFor(() =>
      expect(getDonorDonations).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort: DonorDonationSort.AMOUNT, direction: SortDirection.DESC, page: 0 }),
      ),
    );

    act(() => result.current.toggleSort(DonorDonationSort.AMOUNT));
    await waitFor(() =>
      expect(getDonorDonations).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort: DonorDonationSort.AMOUNT, direction: SortDirection.ASC }),
      ),
    );

    act(() => result.current.toggleSort(DonorDonationSort.PROJECT));
    await waitFor(() =>
      expect(getDonorDonations).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort: DonorDonationSort.PROJECT, direction: SortDirection.ASC }),
      ),
    );
    expect(result.current.sort).toBe(DonorDonationSort.PROJECT);
  });

  it('setSortOrder asks the server for the given column and direction, back to page 0', async () => {
    const { result } = renderHook(() => useDonorDonations());
    act(() => result.current.setPage(2));
    await waitFor(() => expect(getDonorDonations).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 })));

    act(() => result.current.setSortOrder(DonorDonationSort.DATE, SortDirection.ASC));

    expect(result.current.page).toBe(0);
    expect(result.current.sort).toBe(DonorDonationSort.DATE);
    expect(result.current.direction).toBe(SortDirection.ASC);
    await waitFor(() =>
      expect(getDonorDonations).toHaveBeenLastCalledWith(
        expect.objectContaining({ page: 0, sort: DonorDonationSort.DATE, direction: SortDirection.ASC }),
      ),
    );
  });

  it('a sort change goes back to page 0, keeping the filters', async () => {
    const { result } = renderHook(() => useDonorDonations());
    act(() => result.current.setYear(2025));
    act(() => result.current.setPage(2));
    await waitFor(() => expect(getDonorDonations).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 })));

    act(() => result.current.toggleSort(DonorDonationSort.DATE));

    expect(result.current.page).toBe(0);
    await waitFor(() =>
      expect(getDonorDonations).toHaveBeenLastCalledWith(
        // Date: newest first on the first click (same order as the server default, header now active).
        expect.objectContaining({ page: 0, year: 2025, sort: DonorDonationSort.DATE, direction: SortDirection.DESC }),
      ),
    );
  });
});
