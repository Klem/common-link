import api from '@/lib/api';
import { fileNameFromDisposition } from '@/lib/api/association-documents';
import { DonorSort, SortDirection } from '@/types/donor-campaign';
import type { CampaignDonorsPage, DonationDto, Page } from '@/types/donor-campaign';
import type { DownloadedFile } from '@/types/accounting';

const base = (campaignId: string) => `/api/campaigns/${campaignId}`;

/**
 * Returns a paginated list of donor aggregates for a campaign, sorted server-side by [sort]/[direction], with the
 * campaign-wide average per donor (`averageAmount`, independent of page, sort and search).
 * Anonymous donors appear as "Anonyme" (masked by the API) and sort as such on [DonorSort.NAME].
 * Calls `GET /api/campaigns/{campaignId}/donors`.
 */
export const listDonors = (
  campaignId: string,
  page = 0,
  size = 12,
  search?: string,
  sort: DonorSort = DonorSort.AMOUNT,
  direction: SortDirection = SortDirection.DESC,
): Promise<CampaignDonorsPage> =>
  api
    .get<CampaignDonorsPage>(`${base(campaignId)}/donors`, {
      params: { page, size, ...(search ? { search } : {}), sort, direction },
    })
    .then((r) => r.data);

/**
 * Downloads the CSV of every donor of a campaign (all pages, no name search), sorted like the list by
 * [sort]/[direction]. The server builds the file (UTF-8 with BOM, `;` separator, « Anonyme » masking) and names it in
 * `Content-Disposition`; `donateurs.csv` is used when that header carries no name. Silent (no global 409 / 429 /
 * 5xx toast): the caller reports every failure itself, network errors and 404 included, with a single message.
 * Calls `GET /api/campaigns/{campaignId}/donors/export`.
 */
export async function downloadDonorsCsv(
  campaignId: string,
  sort: DonorSort = DonorSort.AMOUNT,
  direction: SortDirection = SortDirection.DESC,
): Promise<DownloadedFile> {
  const response = await api.get<Blob>(`${base(campaignId)}/donors/export`, {
    params: { sort, direction },
    responseType: 'blob',
    silentErrors: true,
  });
  const disposition = String(response.headers?.['content-disposition'] ?? '');
  return { blob: response.data, fileName: fileNameFromDisposition(disposition) ?? 'donateurs.csv' };
}

/**
 * Returns a paginated list of donations made by a donor on a campaign.
 * Calls `GET /api/campaigns/{campaignId}/donors/{donorId}/donations`.
 */
export const getDonorDonations = (
  campaignId: string,
  donorId: string,
  page = 0,
  size = 20,
): Promise<Page<DonationDto>> =>
  api
    .get<Page<DonationDto>>(`${base(campaignId)}/donors/${donorId}/donations`, {
      params: { page, size },
    })
    .then((r) => r.data);

/**
 * Returns a single donation scoped to a campaign.
 * Calls `GET /api/campaigns/{campaignId}/donations/{donationId}`.
 */
export const getDonation = (campaignId: string, donationId: string): Promise<DonationDto> =>
  api.get<DonationDto>(`${base(campaignId)}/donations/${donationId}`).then((r) => r.data);
