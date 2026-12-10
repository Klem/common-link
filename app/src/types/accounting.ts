/**
 * Types of the accounting page (« Comptabilité ») and of its export, mirrored from the backend DTOs
 * (`api/.../dto/AccountingDtos.kt`, `AccountingExportProfileDtos.kt`, `AccountingExportDtos.kt`).
 * Dates (`LocalDate`) are ISO `yyyy-MM-dd` strings (Europe/Paris days), instants are ISO date-time strings,
 * amounts are euros as numbers (always positive: the sign is carried by the direction).
 */
import type { PayoutProofDto } from '@/types/payment';
import { SortDirection } from '@/types/donor-campaign';

export { SortDirection };

// ── Enums ────────────────────────────────────────────────────────────────────

/** Kind of an accounting operation: a confirmed donation or a confirmed payout. */
export const OperationKind = {
  DONATION: 'DONATION',
  PAYOUT: 'PAYOUT',
} as const;
export type OperationKind = (typeof OperationKind)[keyof typeof OperationKind];

/** Direction of an operation: receipt (donation) or expense (payout). */
export const OperationDirection = {
  IN: 'IN',
  OUT: 'OUT',
} as const;
export type OperationDirection = (typeof OperationDirection)[keyof typeof OperationDirection];

/**
 * Direction filter of the operations table (« Tout / Recettes / Dépenses »), `type` query parameter of `GET /entries`
 * (named like the export settings' `type`; `direction` is the sort direction, as on every sorted endpoint).
 */
export const DirectionFilter = {
  ALL: 'ALL',
  IN: 'IN',
  OUT: 'OUT',
} as const;
export type DirectionFilter = (typeof DirectionFilter)[keyof typeof DirectionFilter];

/** Sort column of the operations table, `sort` query parameter (lower case, as the API expects it). */
export const AccountingSortKey = {
  DATE: 'date',
  OP: 'op',
  TYPE: 'type',
  AMOUNT: 'amount',
} as const;
export type AccountingSortKey = (typeof AccountingSortKey)[keyof typeof AccountingSortKey];

/** Bar width of the accounting chart, `scale` query parameter: one bar per day (week, month) or per month (year). */
export const ChartScale = {
  WEEK: 'week',
  MONTH: 'month',
  YEAR: 'year',
} as const;
export type ChartScale = (typeof ChartScale)[keyof typeof ChartScale];

/** Directions exported (`type` of an export request). */
export const ExportOperationType = {
  BOTH: 'BOTH',
  IN: 'IN',
  OUT: 'OUT',
} as const;
export type ExportOperationType = (typeof ExportOperationType)[keyof typeof ExportOperationType];

/**
 * Period of an export. `SINCE` = operations never contained in a reference export (sprint §0.4);
 * `LAST_MONTH` and `YEAR` are calendar periods (Europe/Paris); `CUSTOM` requires `from` and `to`.
 */
export const ExportPeriod = {
  SINCE: 'SINCE',
  LAST_MONTH: 'LAST_MONTH',
  YEAR: 'YEAR',
  ALL: 'ALL',
  CUSTOM: 'CUSTOM',
} as const;
export type ExportPeriod = (typeof ExportPeriod)[keyof typeof ExportPeriod];

/** File type of a custom export format. */
export const ExportFileType = {
  XLSX: 'XLSX',
  CSV: 'CSV',
  TSV: 'TSV',
} as const;
export type ExportFileType = (typeof ExportFileType)[keyof typeof ExportFileType];

/** Separator of a CSV export format (required for CSV, `null` for XLSX and TSV). */
export const CsvSeparator = {
  SEMICOLON: ';',
  COMMA: ',',
} as const;
export type CsvSeparator = (typeof CsvSeparator)[keyof typeof CsvSeparator];

/**
 * Information a column of a custom export format renders (backend enum `ExportField`, exact case).
 * Declared in the backend order, which is also the order of {@link EXPORT_FIELDS}.
 */
export const ExportField = {
  DATE: 'date',
  PAYMENT_DATE: 'paymentDate',
  KIND: 'kind',
  AMOUNT: 'amount',
  IN_AMT: 'inAmt',
  OUT_AMT: 'outAmt',
  LABEL: 'label',
  WHO: 'who',
  RECEIPT: 'receipt',
  CAMP: 'camp',
  CAT: 'cat',
  CODE: 'code',
  ACCOUNT_LABEL: 'accountLabel',
  REF: 'ref',
  ID: 'id',
} as const;
export type ExportField = (typeof ExportField)[keyof typeof ExportField];

/** Every export field, in the backend declaration order (format editor's « + » menu). */
export const EXPORT_FIELDS: readonly ExportField[] = Object.values(ExportField);

/**
 * `code` property of a 422 refusing a custom export format (`POST`/`PUT …/export-profiles`); the first failing rule
 * wins, in this declaration order. Backend enum `ExportProfileErrorCode`.
 */
export const ExportProfileErrorCode = {
  NAME_REQUIRED: 'EXPORT_PROFILE_NAME_REQUIRED',
  NAME_TOO_LONG: 'EXPORT_PROFILE_NAME_TOO_LONG',
  NAME_TAKEN: 'EXPORT_PROFILE_NAME_TAKEN',
  COLUMNS_REQUIRED: 'EXPORT_PROFILE_COLUMNS_REQUIRED',
  HEADER_REQUIRED: 'EXPORT_PROFILE_HEADER_REQUIRED',
  HEADER_TOO_LONG: 'EXPORT_PROFILE_HEADER_TOO_LONG',
  HEADER_DUPLICATE: 'EXPORT_PROFILE_HEADER_DUPLICATE',
  FIELD_DUPLICATE: 'EXPORT_PROFILE_FIELD_DUPLICATE',
  SEPARATOR_REQUIRED: 'EXPORT_PROFILE_SEPARATOR_REQUIRED',
  SEPARATOR_INVALID: 'EXPORT_PROFILE_SEPARATOR_INVALID',
  SEPARATOR_NOT_ALLOWED: 'EXPORT_PROFILE_SEPARATOR_NOT_ALLOWED',
} as const;
export type ExportProfileErrorCode = (typeof ExportProfileErrorCode)[keyof typeof ExportProfileErrorCode];

/**
 * `code` property of a 422 refusing an export (`POST …/exports`, `GET …/exports/preview`; `NO_OPERATIONS` is only
 * returned by the POST). Backend enum `AccountingExportErrorCode`.
 */
export const AccountingExportErrorCode = {
  PERIOD_DATES_REQUIRED: 'EXPORT_PERIOD_DATES_REQUIRED',
  PERIOD_DATES_INVERTED: 'EXPORT_PERIOD_DATES_INVERTED',
  BASELINE_NOT_ALLOWED: 'EXPORT_BASELINE_NOT_ALLOWED',
  NO_OPERATIONS: 'EXPORT_NO_OPERATIONS',
  PROOFS_TOO_LARGE: 'EXPORT_PROOFS_TOO_LARGE',
} as const;
export type AccountingExportErrorCode = (typeof AccountingExportErrorCode)[keyof typeof AccountingExportErrorCode];

// ── Bounds mirrored from the backend (rule 8) ───────────────────────────────

/** Maximum length of the operations search text (`q`), 422 beyond. */
export const ENTRIES_SEARCH_MAX_LENGTH = 200;
/** Maximum page size of `GET …/entries` (`limit` 1..100). */
export const ENTRIES_MAX_LIMIT = 100;
/** Rows shown when the operations table opens or a filter / sort changes (mock-up l.1029). */
export const ENTRIES_INITIAL_LIMIT = 15;
/** Rows appended by « Afficher plus » (mock-up l.1040). */
export const ENTRIES_MORE_LIMIT = 20;
/** Maximum length of a custom format name, after trimming (JS `.length`). */
export const EXPORT_PROFILE_NAME_MAX_LENGTH = 100;
/** Maximum length of a custom format column header, after trimming (JS `.length`). */
export const EXPORT_PROFILE_HEADER_MAX_LENGTH = 100;
/** Maximum chart window, in days (`GET …/chart`, 422 beyond). */
export const CHART_MAX_WINDOW_DAYS = 366;

/** Value of the export `format` for the fixed BasiCompta format (the other values are custom format ids). */
export const BASICOMPTA_FORMAT = 'basicompta';

/**
 * Direction a column is sorted in on its first click, and when the request gives none: newest / largest first for
 * date and amount, A→Z for the text columns (backend `AccountingSortKey.descendingFirst`, mock-up l.1003-1007).
 */
export function defaultSortDirection(key: AccountingSortKey): SortDirection {
  return key === AccountingSortKey.DATE || key === AccountingSortKey.AMOUNT ? SortDirection.DESC : SortDirection.ASC;
}

// ── Read side (`/api/association/accounting`) ───────────────────────────────

/** Latest reference export (« dernier export ») of the summary. */
export interface AccountingExportRefDto {
  id: string;
  createdAt: string;
  operationCount: number;
  formatName: string;
  /** Name of the stored file, as a re-download delivers it. */
  fileName: string;
}

/**
 * `GET /categories`: one account of the hand-maintained reference table of accounting categories (PCG / ANC 2018-06),
 * offered as a suggestion when a section is added to a campaign budget.
 */
export interface AccountingCategoryDto {
  /** Account number, e.g. `606`, `7541`. */
  code: string;
  /** Label of the account in the official text. */
  officialLabel: string;
  /** Plain category: the category label when set, else the official label (« Catégorie » of the accounting page). */
  category: string;
}

/**
 * `GET /summary`. Page states: `empty` (totalCount 0), `first` (hasExports false), `new` (newCount > 0),
 * `uptodate` (newCount 0).
 */
export interface AccountingSummaryDto {
  /** Operations no reference export contained yet (every campaign, every date). */
  newCount: number;
  /** Receipts among `newCount`. */
  newIn: number;
  /** Expenses among `newCount`. */
  newOut: number;
  /** Latest reference export, null when none. */
  lastBaselineExport: AccountingExportRefDto | null;
  /** Whether the association ever exported. */
  hasExports: boolean;
  /** Every confirmed operation of the association. */
  totalCount: number;
  /** Day of the oldest operation, null when none (bounds the ‹ navigation of the card on « every campaign »). */
  firstOperationDate: string | null;
  /**
   * Day of the oldest operation of each campaign, keyed by campaign id; a campaign without operation is absent (bounds
   * the ‹ navigation of the card once a campaign is selected).
   */
  firstOperationDateByCampaign: Record<string, string>;
  /** Operations per BasiCompta file (898); never duplicate this constant on the front. */
  basicomptaRowsPerFile: number;
}

/** One row of the operations table (`GET /entries`). */
export interface AccountingEntryDto {
  kind: OperationKind;
  direction: OperationDirection;
  /** Internal id of the donation or payout (a payout's id is the one of the proof endpoints). */
  id: string;
  /** « N° d'opération », null when none. */
  publicRef: string | null;
  /** Europe/Paris day of the confirmation, the date to display. */
  date: string;
  /**
   * Europe/Paris day the money reached or left the association's account: HelloAsso's payout date for a HelloAsso
   * donation, `date` otherwise.
   */
  paymentDate: string;
  /** Confirmation instant. */
  confirmedAt: string;
  /** « Don » (hard-coded French) for a donation — translate from `kind` on screen; the payout's label otherwise. */
  label: string;
  /** Donor (« Anonyme » when anonymous) or payee name. */
  who: string;
  /** Tax receipt number of a donation, null when none (always null for a payout). */
  receipt: string | null;
  campaignId: string;
  campaignName: string;
  /** Ledger account, e.g. `606` or `7541`. */
  code: string;
  /** Official label of the account, null when unknown. */
  accountLabel: string | null;
  /** Plain category (« Non classé » when the account is unknown). */
  category: string;
  /** Amount in euros, positive. */
  amount: number;
  /** Proof of a payout, null when none (always null for a donation). */
  proof: PayoutProofDto | null;
  /** True while no reference export contained the operation (true everywhere before the first export). */
  isNew: boolean;
}

/** Counters of the direction pills, on the campaign + period filter only. Keys are upper case. */
export interface AccountingCountsDto {
  ALL: number;
  IN: number;
  OUT: number;
}

/** `GET /entries`: one page of the operations table, sorted on the whole filtered set. */
export interface AccountingEntriesDto {
  items: AccountingEntryDto[];
  /** Operations matching every filter, before offset / limit. */
  total: number;
  counts: AccountingCountsDto;
}

/**
 * Query of `GET /entries`. The Données tab always sends `from` and `to` (the card's window); the format editor's
 * sample rows omit them to read the latest operations of every date.
 */
export interface AccountingEntriesQuery {
  /** One campaign of the association; every campaign when null / absent. */
  campaignId?: string | null;
  /** First day, inclusive (ISO `yyyy-MM-dd`); no lower bound when absent. */
  from?: string;
  /** Last day, inclusive (ISO `yyyy-MM-dd`); no upper bound when absent. */
  to?: string;
  /** Receipts, expenses or both ({@link DirectionFilter}); every operation when absent. */
  type?: DirectionFilter;
  /** Search text, at most {@link ENTRIES_SEARCH_MAX_LENGTH} characters; blank → no search. */
  q?: string;
  sort?: AccountingSortKey;
  /** Sort direction; {@link defaultSortDirection} when absent. Same name as on every sorted endpoint. */
  direction?: SortDirection;
  /** ≥ 0. */
  offset?: number;
  /** 1..{@link ENTRIES_MAX_LIMIT}. */
  limit?: number;
}

/** One bar of the chart: a day (week / month scale) or a month (year scale, `start` = 1st of the month). */
export interface AccountingChartBarDto {
  start: string;
  in: number;
  out: number;
}

/** `GET /chart`: one bar per day or month of the window, zero bars included. */
export interface AccountingChartDto {
  bars: AccountingChartBarDto[];
}

/** Query of `GET /chart` (window of at most {@link CHART_MAX_WINDOW_DAYS} days). */
export interface AccountingChartQuery {
  campaignId?: string | null;
  scale: ChartScale;
  from: string;
  to: string;
}

// ── Custom export formats (`/api/association/accounting/export-profiles`) ───

/** Column of a custom export format. */
export interface ExportProfileColumn {
  field: ExportField;
  header: string;
}

/** A custom export format of the association. */
export interface ExportProfileDto {
  id: string;
  name: string;
  fileType: ExportFileType;
  /** `;` or `,` for CSV, null otherwise. */
  separator: CsvSeparator | null;
  columns: ExportProfileColumn[];
  createdAt: string;
  updatedAt: string;
  /** Optimistic-locking version: sent back with the next `PUT` of this format ({@link EXPORT_PROFILE_CONFLICT}). */
  version: number;
}

/**
 * `code` property of the 409 refusing a `PUT …/export-profiles/{id}` whose `version` is no longer the stored one: the
 * format was modified elsewhere (another tab or user) since it was read. Backend `ExportProfileConflictException.CODE`.
 */
export const EXPORT_PROFILE_CONFLICT = 'EXPORT_PROFILE_CONFLICT';

/**
 * Body of `POST` / `PUT …/export-profiles`. `separator` is required for CSV and must be null for XLSX / TSV;
 * name and headers are trimmed server-side.
 */
export interface ExportProfileRequest {
  name: string;
  fileType: ExportFileType;
  separator: CsvSeparator | null;
  columns: ExportProfileColumn[];
  /** Version of the format as read; required by the `PUT` (set by `updateExportProfile`), ignored by the `POST`. */
  version?: number;
}

// ── Exports (`/api/association/accounting/exports`) ─────────────────────────

/**
 * Settings of an export (`POST …/exports` body, `GET …/exports/preview` query). `format` is
 * {@link BASICOMPTA_FORMAT} or a custom format id (bare UUID, not the `p:` key of the stored preference).
 */
export interface AccountingExportRequest {
  format: string;
  type: ExportOperationType;
  /** One campaign; every campaign when null / absent. */
  campaignId?: string | null;
  period: ExportPeriod;
  /** Required for CUSTOM, ignored otherwise (ISO `yyyy-MM-dd`). */
  from?: string | null;
  /** Required for CUSTOM, ignored otherwise (ISO `yyyy-MM-dd`). */
  to?: string | null;
  /** Join the payouts' proof files: the file is then a .zip. */
  withProofs: boolean;
  /** Reference export (sprint §0.4): only with SINCE + BOTH + every campaign once an export exists. */
  baseline: boolean;
}

/** `GET …/exports/preview`: counter of the export window. */
export interface AccountingExportPreviewDto {
  /** Operations the settings select. */
  count: number;
  /** Files produced: 0 without operation, 1 for a custom format, ceil(count / 898) for BasiCompta. */
  fileCount: number;
}

/** One past export (`GET …/exports`, newest first, not paginated). */
export interface AccountingExportHistoryDto {
  id: string;
  createdAt: string;
  /** Name of the format at export time. */
  formatName: string;
  /** File type of the format: stays XLSX for a BasiCompta export delivered as .zip — use `fileName` for the extension. */
  fileType: ExportFileType;
  operationType: ExportOperationType;
  /** Null for every campaign, or once the campaign is deleted. */
  campaignId: string | null;
  /** Campaign name at export time; null for every campaign. */
  campaignName: string | null;
  period: ExportPeriod;
  /** First day covered (LAST_MONTH, YEAR, CUSTOM); null for SINCE and ALL. */
  from: string | null;
  /** Last day covered (LAST_MONTH, YEAR, CUSTOM); null for SINCE and ALL. */
  to: string | null;
  withProofs: boolean;
  baseline: boolean;
  /** Total across every part of a split export. */
  operationCount: number;
  fileName: string;
  sizeBytes: number;
}

/** A file downloaded from the API, with the name the server gave it. */
export interface DownloadedFile {
  blob: Blob;
  fileName: string;
}

/** File returned by `POST …/exports`, with the export id and operation count read from its headers. */
export interface ExportedFile extends DownloadedFile {
  /** `X-Export-Id` header, null when unreadable. */
  exportId: string | null;
  /** `X-Operation-Count` header (total across every part), null when unreadable. */
  operationCount: number | null;
}
