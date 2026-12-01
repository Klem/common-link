import axios, { type AxiosResponse } from 'axios';
import api from '@/lib/api';
import { fileNameFromDisposition } from '@/lib/api/association-documents';
import type {
  AccountingCategoryDto,
  AccountingChartDto,
  AccountingChartQuery,
  AccountingEntriesDto,
  AccountingEntriesQuery,
  AccountingExportHistoryDto,
  AccountingExportPreviewDto,
  AccountingExportRequest,
  AccountingSummaryDto,
  DownloadedFile,
  ExportedFile,
  ExportProfileDto,
  ExportProfileRequest,
} from '@/types/accounting';
import { EXPORT_PROFILE_CONFLICT } from '@/types/accounting';

/**
 * Accounting page (« Comptabilité ») API — accounting-export sprint, endpoints delivered in EXP-3 to EXP-6.
 * Every call is scoped server-side to the caller's association (a campaign, format or export of another association
 * answers 404). 422 refusals carry a `code` property: read it with {@link problemCodeOf}.
 */
const BASE = '/api/association/accounting';
const PROFILES = `${BASE}/export-profiles`;
const EXPORTS = `${BASE}/exports`;

/** Header carrying the id of the export a `POST …/exports` just recorded. */
export const HEADER_EXPORT_ID = 'x-export-id';
/** Header carrying the number of operations of an export (total across every part). */
export const HEADER_OPERATION_COUNT = 'x-operation-count';

/** Drops null, undefined and blank-string values so that axios does not send them as query parameters. */
function compactParams(params: object): Record<string, string | number | boolean> {
  const out: Record<string, string | number | boolean> = {};
  for (const [key, value] of Object.entries(params)) {
    if (value === null || value === undefined) continue;
    if (typeof value === 'string' && value.trim() === '') continue;
    out[key] = value as string | number | boolean;
  }
  return out;
}

/**
 * Reads the `code` property of a Problem Detail refusal (422 of the export and format endpoints).
 *
 * @param error rejection of an API call of this module.
 * @return the code, or null when the error carries none (network error, 400, 404…).
 */
export function problemCodeOf(error: unknown): string | null {
  if (!axios.isAxiosError(error)) return null;
  const data = error.response?.data as { code?: unknown } | undefined;
  return typeof data?.code === 'string' ? data.code : null;
}

/**
 * Whether an API call of this module was refused with 404 (e.g. a custom format deleted meanwhile from another tab).
 *
 * @param error rejection of an API call of this module.
 */
export function isNotFoundError(error: unknown): boolean {
  return axios.isAxiosError(error) && error.response?.status === 404;
}

/**
 * Whether a `PUT …/export-profiles/{id}` was refused because the format was modified elsewhere since it was read
 * (409 with `code` {@link EXPORT_PROFILE_CONFLICT}).
 *
 * @param error rejection of {@link updateExportProfile}.
 */
export function isExportProfileConflict(error: unknown): boolean {
  return axios.isAxiosError(error) && error.response?.status === 409 && problemCodeOf(error) === EXPORT_PROFILE_CONFLICT;
}

/**
 * Error bodies of `responseType: 'blob'` requests arrive as a Blob: parses a JSON body back into an object so that
 * {@link problemCodeOf} reads its `code` like for any other call. Leaves any other error untouched.
 */
async function parseBlobErrorBody(error: unknown): Promise<never> {
  if (axios.isAxiosError(error) && error.response?.data instanceof Blob) {
    try {
      error.response.data = JSON.parse(await error.response.data.text());
    } catch {
      // Not a JSON body: keep the Blob; the caller only gets the status.
    }
  }
  throw error;
}

/** Builds the downloaded file of a blob response; `fallbackName` is used when `Content-Disposition` has no name. */
function toDownloadedFile(response: AxiosResponse<Blob>, fallbackName: string): DownloadedFile {
  const disposition = String(response.headers?.['content-disposition'] ?? '');
  return { blob: response.data, fileName: fileNameFromDisposition(disposition) ?? fallbackName };
}

/** Parses a numeric header, null when absent or not a number. */
function numberHeader(value: unknown): number | null {
  if (value === null || value === undefined || value === '') return null;
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : null;
}

/**
 * Saves a downloaded file in the browser (object URL + `<a download>`; no CSP change needed).
 *
 * @param file blob and file name returned by a download function of this module.
 */
export function saveDownloadedFile(file: DownloadedFile): void {
  const url = URL.createObjectURL(file.blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = file.fileName;
  anchor.click();
  URL.revokeObjectURL(url);
}

// ── Read side ────────────────────────────────────────────────────────────────

/**
 * Header of the accounting page: new operations since the last reference export, last reference export, whether
 * any export exists, total count, oldest day and BasiCompta rows per file.
 * Calls `GET /api/association/accounting/summary`.
 */
export const getAccountingSummary = (): Promise<AccountingSummaryDto> =>
  api.get<AccountingSummaryDto>(`${BASE}/summary`).then((r) => r.data);

/**
 * Every account of the reference table of accounting categories, sorted by code (a parent account precedes its
 * sub-accounts). Feeds the account suggestions of the campaign budget editor.
 * Calls `GET /api/association/accounting/categories`.
 */
export const getAccountingCategories = (): Promise<AccountingCategoryDto[]> =>
  api.get<AccountingCategoryDto[]>(`${BASE}/categories`).then((r) => r.data);

/**
 * One page of the operations table, filtered (campaign, period, type, search) and sorted on the whole set
 * server-side, then sliced by offset / limit. Query names follow the API-wide convention: `sort` + `direction`, the
 * receipts / expenses filter is `type`. 400 for an unknown type / sort / direction, offset < 0 or limit outside
 * 1..100; 422 when from is after to or q is longer than 200 characters; 404 for a campaign of another association.
 * Calls `GET /api/association/accounting/entries`.
 *
 * @param query filters, sort and slice; null / blank values are not sent.
 * @param options `silentErrors: true` skips the global error toast (the format editor's preview, which falls back to
 *   fixed samples); the Données tab keeps the default (toast + its own inline error).
 */
export const getAccountingEntries = (
  query: AccountingEntriesQuery,
  options: { silentErrors?: boolean } = {},
): Promise<AccountingEntriesDto> =>
  api
    .get<AccountingEntriesDto>(`${BASE}/entries`, {
      params: compactParams(query),
      ...(options.silentErrors ? { silentErrors: true } : {}),
    })
    .then((r) => r.data);

/**
 * Bars of the accounting chart, one per day (week / month scale) or per month (year scale) of [from, to], zero bars
 * included. 422 when from is after to or the window exceeds 366 days.
 * Calls `GET /api/association/accounting/chart`.
 *
 * @param query campaign (optional), scale and window.
 */
export const getAccountingChart = (query: AccountingChartQuery): Promise<AccountingChartDto> =>
  api.get<AccountingChartDto>(`${BASE}/chart`, { params: compactParams(query) }).then((r) => r.data);

// ── Custom export formats ────────────────────────────────────────────────────

/**
 * Custom export formats of the association, sorted by name (case-insensitive).
 * Calls `GET /api/association/accounting/export-profiles`.
 */
export const listExportProfiles = (): Promise<ExportProfileDto[]> =>
  api.get<ExportProfileDto[]>(PROFILES).then((r) => r.data);

/**
 * Creates a custom export format. 422 with an `ExportProfileErrorCode` when a rule fails (first failing rule).
 * Silent (no global error toast): the format editor explains every refusal itself.
 * Calls `POST /api/association/accounting/export-profiles` (201).
 *
 * @param request name, file type, separator (CSV only) and ordered columns.
 */
export const createExportProfile = (request: ExportProfileRequest): Promise<ExportProfileDto> =>
  api.post<ExportProfileDto>(PROFILES, request, { silentErrors: true }).then((r) => r.data);

/**
 * Replaces a custom export format (the name may stay the same: uniqueness excludes the format itself).
 * Silent, like {@link createExportProfile}. 404 when the format no longer exists ({@link isNotFoundError}); 409 when
 * it was modified elsewhere since `version` was read ({@link isExportProfileConflict}).
 * Calls `PUT /api/association/accounting/export-profiles/{id}`.
 *
 * @param profile the format as read: its id and its optimistic-locking `version`.
 * @param request the complete new definition.
 */
export const updateExportProfile = (
  profile: Pick<ExportProfileDto, 'id' | 'version'>,
  request: ExportProfileRequest,
): Promise<ExportProfileDto> =>
  api
    .put<ExportProfileDto>(`${PROFILES}/${profile.id}`, { ...request, version: profile.version }, { silentErrors: true })
    .then((r) => r.data);

/**
 * Deletes a custom export format; the export history keeps the format's name. Silent, like
 * {@link createExportProfile}. 404 when the format is already gone ({@link isNotFoundError}).
 * Calls `DELETE /api/association/accounting/export-profiles/{id}` (204).
 *
 * @param id format id.
 */
export const deleteExportProfile = (id: string): Promise<void> =>
  api.delete(`${PROFILES}/${id}`, { silentErrors: true }).then(() => undefined);

// ── Exports ──────────────────────────────────────────────────────────────────

/**
 * Counter of the export window: operations the settings select and files they produce. May answer 422 with any
 * `AccountingExportErrorCode` except `EXPORT_NO_OPERATIONS`. Silent (no global error toast): the export window shows
 * every refusal inline.
 * Calls `GET /api/association/accounting/exports/preview`.
 *
 * @param request export settings (from / to only matter for CUSTOM).
 */
export const previewExport = (request: AccountingExportRequest): Promise<AccountingExportPreviewDto> =>
  api
    .get<AccountingExportPreviewDto>(`${EXPORTS}/preview`, { params: compactParams(request), silentErrors: true })
    .then((r) => r.data);

/**
 * Generates an export, records it in the history and returns its file (xlsx, csv, tsv or zip) with the export id
 * and operation count read from the `X-Export-Id` / `X-Operation-Count` headers. A 422 body is parsed back from
 * the blob, so {@link problemCodeOf} returns its `AccountingExportErrorCode`. Silent: the caller explains every
 * failure (`exportErrorKey`).
 * Calls `POST /api/association/accounting/exports`.
 *
 * @param request export settings.
 */
export async function createExport(request: AccountingExportRequest): Promise<ExportedFile> {
  const response = await api
    .post<Blob>(EXPORTS, request, { responseType: 'blob', silentErrors: true })
    .catch(parseBlobErrorBody);
  return {
    ...toDownloadedFile(response, 'export'),
    exportId: (response.headers?.[HEADER_EXPORT_ID] as string | undefined) ?? null,
    operationCount: numberHeader(response.headers?.[HEADER_OPERATION_COUNT]),
  };
}

/**
 * Every past export of the association, newest first, not paginated (sort client-side on the whole list).
 * Calls `GET /api/association/accounting/exports`.
 */
export const listExports = (): Promise<AccountingExportHistoryDto[]> =>
  api.get<AccountingExportHistoryDto[]>(EXPORTS).then((r) => r.data);

/**
 * Downloads the stored file of a past export, byte-identical to the original. Silent: the caller explains a failure.
 * Calls `GET /api/association/accounting/exports/{id}/file`.
 *
 * @param id export id.
 * @param fallbackName file name used when the response carries none (e.g. the history row's `fileName`).
 */
export async function downloadExportFile(id: string, fallbackName: string): Promise<DownloadedFile> {
  const response = await api
    .get<Blob>(`${EXPORTS}/${id}/file`, { responseType: 'blob', silentErrors: true })
    .catch(parseBlobErrorBody);
  return toDownloadedFile(response, fallbackName);
}
