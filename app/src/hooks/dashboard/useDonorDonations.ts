'use client';

import { useState, useEffect, useCallback } from 'react';
import { getDonorDonations } from '@/lib/api/donor';
import { defaultDonorDonationSortDirection, type DonorDonationSort, type DonorDonationsPage } from '@/types/donor';
import { SortDirection } from '@/types/donor-campaign';

interface UseDonorDonationsReturn {
  /** Current page of the donor's confirmed donations, or null while loading. */
  donationsPage: DonorDonationsPage | null;
  page: number;
  associationId: string | null;
  year: number | null;
  /** Column sorted server-side, or null for the server default (date, newest first). */
  sort: DonorDonationSort | null;
  /** Direction of [sort]; meaningless while [sort] is null. */
  direction: SortDirection;
  isLoading: boolean;
  error: string | null;
  setPage: (page: number) => void;
  setAssociationId: (associationId: string | null) => void;
  setYear: (year: number | null) => void;
  /**
   * Same column → flip the direction; other column → its own first direction (date / amount newest / largest first,
   * text A→Z: {@link defaultDonorDonationSortDirection}). Always back to page 0.
   */
  toggleSort: (sort: DonorDonationSort) => void;
  /**
   * Sorts on [sort] in [direction] directly (mobile sort select, which offers every column in both directions).
   * Always back to page 0.
   */
  setSortOrder: (sort: DonorDonationSort, direction: SortDirection) => void;
}

/**
 * Manages the paginated donation history of the authenticated donor.
 * Sorting is server-side over the whole filtered history (the API sorts before paging); until a column is chosen no
 * sort is sent and the server returns newest first. Resets to page 0 whenever a filter (association or year) or the
 * sort changes.
 */
export function useDonorDonations(size = 20): UseDonorDonationsReturn {
  const [donationsPage, setDonationsPage] = useState<DonorDonationsPage | null>(null);
  const [page, setPage] = useState(0);
  const [associationId, setAssociationIdRaw] = useState<string | null>(null);
  const [year, setYearRaw] = useState<number | null>(null);
  const [sort, setSort] = useState<DonorDonationSort | null>(null);
  const [direction, setDirection] = useState<SortDirection>(SortDirection.ASC);
  const [isLoading, setIsLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const setAssociationId = useCallback((value: string | null) => {
    setAssociationIdRaw(value);
    setPage(0);
  }, []);

  const setYear = useCallback((value: number | null) => {
    setYearRaw(value);
    setPage(0);
  }, []);

  const toggleSort = useCallback(
    (key: DonorDonationSort) => {
      if (key === sort) {
        setDirection((d) => (d === SortDirection.ASC ? SortDirection.DESC : SortDirection.ASC));
      } else {
        setSort(key);
        setDirection(defaultDonorDonationSortDirection(key));
      }
      setPage(0);
    },
    [sort],
  );

  const setSortOrder = useCallback((key: DonorDonationSort, value: SortDirection) => {
    setSort(key);
    setDirection(value);
    setPage(0);
  }, []);

  useEffect(() => {
    let cancelled = false;
    setIsLoading(true);
    setError(null);
    getDonorDonations({
      page,
      size,
      associationId: associationId ?? undefined,
      year: year ?? undefined,
      sort: sort ?? undefined,
      direction: sort ? direction : undefined,
    })
      .then((data) => {
        if (!cancelled) setDonationsPage(data);
      })
      .catch(() => {
        if (!cancelled) setError('common.errors.serverError');
      })
      .finally(() => {
        if (!cancelled) setIsLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [page, size, associationId, year, sort, direction]);

  return {
    donationsPage,
    page,
    associationId,
    year,
    sort,
    direction,
    isLoading,
    error,
    setPage,
    setAssociationId,
    setYear,
    toggleSort,
    setSortOrder,
  };
}
