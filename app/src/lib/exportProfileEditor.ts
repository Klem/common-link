import {
  CsvSeparator,
  EXPORT_FIELDS,
  EXPORT_PROFILE_HEADER_MAX_LENGTH,
  EXPORT_PROFILE_NAME_MAX_LENGTH,
  ExportField,
  ExportFileType,
  ExportProfileErrorCode,
  OperationDirection,
  type AccountingEntryDto,
  type ExportProfileColumn,
  type ExportProfileRequest,
} from '@/types/accounting';

/**
 * Pure logic of the format editor « Créer mon format » (`ExportProfileEditor`, mock-up l.1130-1284): starting models,
 * validation mirrored from the backend (`AccountingExportProfileService`, rule 8), request building, column moves
 * (keyboard ‹ › and drag & drop), file name preview. No React, no DOM: unit-tested on its own.
 */

/** Starting model of a new format (« Partir de », creation only; mock-up `MODELS`, l.721-724). */
export const ExportProfileModel = {
  ACCOUNTANT: 'compta',
  SIMPLE: 'simple',
  FULL: 'full',
} as const;
export type ExportProfileModel = (typeof ExportProfileModel)[keyof typeof ExportProfileModel];

/** Model tiles, in display order. */
export const EXPORT_PROFILE_MODELS: readonly ExportProfileModel[] = Object.values(ExportProfileModel);

/** A column of a model: the field, and the i18n key (under `editor.headers`) of its header. */
export interface ModelColumn {
  field: ExportField;
  headerKey: string;
}

/**
 * Columns of each model, null for « Complet » (every field, headed by its label). « Expert-comptable » is the Q14
 * version (sprint §0.6): Date, Compte, Libellé du compte, Catégorie, Libellé, Analytique, Débit, Crédit.
 */
const MODEL_COLUMNS: Record<ExportProfileModel, readonly ModelColumn[] | null> = {
  [ExportProfileModel.ACCOUNTANT]: [
    { field: ExportField.DATE, headerKey: 'date' },
    { field: ExportField.CODE, headerKey: 'account' },
    { field: ExportField.ACCOUNT_LABEL, headerKey: 'accountLabel' },
    { field: ExportField.CAT, headerKey: 'category' },
    { field: ExportField.LABEL, headerKey: 'label' },
    { field: ExportField.CAMP, headerKey: 'analytics' },
    { field: ExportField.OUT_AMT, headerKey: 'debit' },
    { field: ExportField.IN_AMT, headerKey: 'credit' },
  ],
  [ExportProfileModel.SIMPLE]: [
    { field: ExportField.DATE, headerKey: 'date' },
    { field: ExportField.LABEL, headerKey: 'label' },
    { field: ExportField.WHO, headerKey: 'who' },
    { field: ExportField.AMOUNT, headerKey: 'amount' },
  ],
  [ExportProfileModel.FULL]: null,
};

/**
 * Columns a model starts with (mock-up `modelCols`).
 *
 * @param model the picked model.
 * @param headerOf translation of a model header key (`editor.headers.*`).
 * @param fieldLabel translated label of a field (header of every « Complet » column, and of an added column).
 */
export function modelColumns(
  model: ExportProfileModel,
  headerOf: (headerKey: string) => string,
  fieldLabel: (field: ExportField) => string,
): ExportProfileColumn[] {
  const columns = MODEL_COLUMNS[model];
  if (columns === null) return EXPORT_FIELDS.map((field) => ({ field, header: fieldLabel(field) }));
  return columns.map((c) => ({ field: c.field, header: headerOf(c.headerKey) }));
}

/** Number of columns of a model (stripes of its tile). */
export function modelColumnCount(model: ExportProfileModel): number {
  return MODEL_COLUMNS[model]?.length ?? EXPORT_FIELDS.length;
}

/** What the editor submits: the raw (untrimmed) values being edited. */
export interface ExportProfileDraft {
  name: string;
  fileType: ExportFileType;
  /** Last separator picked; only sent for CSV. */
  separator: CsvSeparator | null;
  columns: readonly ExportProfileColumn[];
}

/**
 * First rule the draft breaks, in the backend order of {@link ExportProfileErrorCode} (same trimming, same lengths
 * in UTF-16 code units, same case-insensitive comparisons), or null when it is valid. The separator rules apply to
 * the request the draft produces ({@link toProfileRequest}): the editor sends one for CSV only.
 *
 * @param draft the edited format.
 * @param otherNames names of the association's other formats (the edited one excluded).
 */
export function validateProfile(draft: ExportProfileDraft, otherNames: readonly string[]): ExportProfileErrorCode | null {
  const name = draft.name.trim();
  if (name === '') return ExportProfileErrorCode.NAME_REQUIRED;
  if (name.length > EXPORT_PROFILE_NAME_MAX_LENGTH) return ExportProfileErrorCode.NAME_TOO_LONG;
  const lowerName = name.toLowerCase();
  if (otherNames.some((other) => other.trim().toLowerCase() === lowerName)) return ExportProfileErrorCode.NAME_TAKEN;

  if (draft.columns.length === 0) return ExportProfileErrorCode.COLUMNS_REQUIRED;
  const headers = draft.columns.map((c) => c.header.trim());
  if (headers.some((h) => h === '')) return ExportProfileErrorCode.HEADER_REQUIRED;
  if (headers.some((h) => h.length > EXPORT_PROFILE_HEADER_MAX_LENGTH)) return ExportProfileErrorCode.HEADER_TOO_LONG;
  if (new Set(headers.map((h) => h.toLowerCase())).size !== headers.length) return ExportProfileErrorCode.HEADER_DUPLICATE;
  if (new Set(draft.columns.map((c) => c.field)).size !== draft.columns.length) return ExportProfileErrorCode.FIELD_DUPLICATE;

  const separator = separatorToSend(draft);
  if (draft.fileType === ExportFileType.CSV) {
    if (separator === null) return ExportProfileErrorCode.SEPARATOR_REQUIRED;
    if (separator !== CsvSeparator.SEMICOLON && separator !== CsvSeparator.COMMA) return ExportProfileErrorCode.SEPARATOR_INVALID;
  } else if (separator !== null) {
    return ExportProfileErrorCode.SEPARATOR_NOT_ALLOWED;
  }
  return null;
}

/** Separator rule of the API: the picked one for CSV, null for XLSX and TSV. */
function separatorToSend(draft: ExportProfileDraft): CsvSeparator | null {
  return draft.fileType === ExportFileType.CSV ? draft.separator : null;
}

/**
 * Body of `POST` / `PUT …/export-profiles` for a draft: trimmed name and headers, upper-case file type (already the
 * enum value), separator only for CSV (null for XLSX and TSV).
 */
export function toProfileRequest(draft: ExportProfileDraft): ExportProfileRequest {
  return {
    name: draft.name.trim(),
    fileType: draft.fileType,
    separator: separatorToSend(draft),
    columns: draft.columns.map((c) => ({ field: c.field, header: c.header.trim() })),
  };
}

/**
 * Columns with the one at `from` moved to index `to` (the others keep their order). Used by the ‹ › buttons and by
 * drag & drop. Out-of-range indexes return the columns unchanged (copied).
 */
export function reorderColumns<T>(columns: readonly T[], from: number, to: number): T[] {
  const next = [...columns];
  if (from < 0 || from >= next.length || to < 0 || to >= next.length || from === to) return next;
  const [moved] = next.splice(from, 1);
  next.splice(to, 0, moved);
  return next;
}

/** Horizontal box of a header cell (its `getBoundingClientRect()` left and width). */
export interface ColumnBox {
  left: number;
  width: number;
}

/**
 * Index the dragged column moves to while the pointer is at `pointerX` (mock-up l.1229-1235): over a column on its
 * left, once the pointer is before 60 % of its width (the leftmost such column wins); over a column on its right,
 * once the pointer is past 40 % of its width (the rightmost such column wins). `from` when nothing is crossed.
 *
 * @param from current index of the dragged column.
 * @param pointerX pointer abscissa (client coordinates).
 * @param boxes header cells, in column order.
 */
export function dragTargetIndex(from: number, pointerX: number, boxes: readonly ColumnBox[]): number {
  let to = from;
  boxes.forEach((box, j) => {
    if (j < from && pointerX < box.left + box.width * 0.6) to = Math.min(to, j);
    if (j > from && pointerX > box.left + box.width * 0.4) to = j;
  });
  return to;
}

/** Fields no column uses yet, in the backend order (items of the « + » menu). */
export function unusedFields(columns: readonly ExportProfileColumn[]): ExportField[] {
  return EXPORT_FIELDS.filter((field) => !columns.some((c) => c.field === field));
}

/** Width of a header input in the column editing mode (`--w`, mock-up l.1187): 8 px per character, at least 60 px. */
export function headerInputWidth(header: string): number {
  return Math.max(60, header.length * 8 + 18);
}

/** Longest slug of a file name (backend `ExportFileNames.MAX_SLUG_LENGTH`). */
export const MAX_SLUG_LENGTH = 80;
/** Slug of a name without any usable character (backend `ExportFileNames.FALLBACK_SLUG`). */
export const FALLBACK_SLUG = 'export';

/**
 * ASCII lower-case slug of a format name, mirrored from the backend `ExportFileNames.slug` so that the preview shows
 * the name of the file the server will produce: accents stripped (NFD), « œ » → `oe`, « æ » → `ae`, every run of
 * other characters → one `-`, no leading / trailing `-`, at most {@link MAX_SLUG_LENGTH} characters,
 * {@link FALLBACK_SLUG} when nothing is left.
 */
export function slugOfFormatName(name: string): string {
  const slug = name
    .normalize('NFD')
    .replace(/\p{M}+/gu, '')
    .toLowerCase()
    .replace(/œ/g, 'oe')
    .replace(/æ/g, 'ae')
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, MAX_SLUG_LENGTH)
    .replace(/-+$/, '');
  return slug === '' ? FALLBACK_SLUG : slug;
}

/** File extension of a file type. */
export function extensionOf(fileType: ExportFileType): string {
  return fileType.toLowerCase();
}

/**
 * File name an export with this format would get this month (sprint §0.6, mock-up l.1169-1170):
 * `{slug}-{AAAA-MM}.{ext}`.
 *
 * @param name format name.
 * @param fileType file type of the format.
 * @param today Europe/Paris day (ISO `yyyy-MM-dd`, see `parisToday`).
 */
export function exportFileName(name: string, fileType: ExportFileType, today: string): string {
  return `${slugOfFormatName(name)}-${today.slice(0, 7)}.${extensionOf(fileType)}`;
}

// ── Spreadsheet preview ──────────────────────────────────────────────────────

/** An operation shown in the 3 sample rows of the preview (real one from `/entries`, or a fixed translated sample). */
export interface SampleOperation {
  direction: OperationDirection;
  /** ISO `yyyy-MM-dd`. */
  date: string;
  /** ISO `yyyy-MM-dd`: day the money reached or left the association's account. */
  paymentDate: string;
  /** As written in the file (« Don » for a donation). */
  label: string;
  who: string;
  receipt: string | null;
  campaignName: string;
  code: string;
  accountLabel: string | null;
  category: string;
  /** Euros, positive. */
  amount: number;
  proofReference: string | null;
  publicRef: string | null;
}

/** Sample row of a real operation. */
export function sampleOfEntry(entry: AccountingEntryDto): SampleOperation {
  return {
    direction: entry.direction,
    date: entry.date,
    paymentDate: entry.paymentDate,
    label: entry.label,
    who: entry.who,
    receipt: entry.receipt,
    campaignName: entry.campaignName,
    code: entry.code,
    accountLabel: entry.accountLabel,
    category: entry.category,
    amount: entry.amount,
    proofReference: entry.proof?.reference ?? null,
    publicRef: entry.publicRef,
  };
}

/** `dd/mm/yyyy` of an ISO day, as the CSV / TSV writer prints it (backend `CsvExportWriter`). */
function fileDay(day: string): string {
  const [y, m, d] = day.split('-');
  return `${d}/${m}/${y}`;
}

/** Amount as the CSV / TSV writer prints it: two decimals, decimal comma, no thousands separator. */
function fileAmount(amount: number): string {
  return amount.toFixed(2).replace('.', ',');
}

/**
 * Text of one preview cell, as the CSV / TSV file writes it (backend `ExportFieldRenderer` + `CsvExportWriter`;
 * mock-up `FIELDS[f].get`): `dd/mm/yyyy` date, signed `amount`, empty receipt / expense amount on the other side…
 *
 * @param field column field.
 * @param op sample operation.
 * @param kindText text of the `kind` field for a direction (the file's « Recette » / « Dépense »).
 */
export function sampleCell(field: ExportField, op: SampleOperation, kindText: (direction: OperationDirection) => string): string {
  const isIn = op.direction === OperationDirection.IN;
  switch (field) {
    case ExportField.DATE: return fileDay(op.date);
    case ExportField.PAYMENT_DATE: return fileDay(op.paymentDate);
    case ExportField.KIND: return kindText(op.direction);
    case ExportField.AMOUNT: return (isIn ? '' : '-') + fileAmount(op.amount);
    case ExportField.IN_AMT: return isIn ? fileAmount(op.amount) : '';
    case ExportField.OUT_AMT: return isIn ? '' : fileAmount(op.amount);
    case ExportField.LABEL: return op.label;
    case ExportField.WHO: return op.who;
    case ExportField.RECEIPT: return op.receipt ?? '';
    case ExportField.CAMP: return op.campaignName;
    case ExportField.CAT: return op.category;
    case ExportField.CODE: return op.code;
    case ExportField.ACCOUNT_LABEL: return op.accountLabel ?? '';
    case ExportField.REF: return op.proofReference ?? '';
    case ExportField.ID: return op.publicRef ?? '';
  }
}

/**
 * The 3 sample rows of the preview (mock-up l.1176: a donation, an expense, another donation): the two latest real
 * donations and the latest real expense, each missing one replaced by the fixed sample at the same place.
 *
 * @param donations latest real donations (at most the first two are used).
 * @param expenses latest real expenses (the first one is used).
 * @param fixed fixed samples `[donation, expense, donation]`.
 */
export function composeSamples(
  donations: readonly SampleOperation[],
  expenses: readonly SampleOperation[],
  fixed: readonly [SampleOperation, SampleOperation, SampleOperation],
): SampleOperation[] {
  return [donations[0] ?? fixed[0], expenses[0] ?? fixed[1], donations[1] ?? fixed[2]];
}

/**
 * i18n key (under `dashboard.association.accounting.editor.errors`) of a refusal, live or from a server 422: the
 * mock-up messages (l.1144-1149) plus the two « trop long » ones. The field-duplicate and separator rules cannot be
 * broken from the editor (no message in the mock-up): they map to the generic error, like any unknown code.
 *
 * @param code an {@link ExportProfileErrorCode}, another code, or null (no code: network error, 5xx…).
 */
export function profileErrorKey(code: string | null): string {
  switch (code) {
    case ExportProfileErrorCode.NAME_REQUIRED: return 'nameRequired';
    case ExportProfileErrorCode.NAME_TOO_LONG: return 'nameTooLong';
    case ExportProfileErrorCode.NAME_TAKEN: return 'nameTaken';
    case ExportProfileErrorCode.COLUMNS_REQUIRED: return 'columnsRequired';
    case ExportProfileErrorCode.HEADER_REQUIRED: return 'headerRequired';
    case ExportProfileErrorCode.HEADER_TOO_LONG: return 'headerTooLong';
    case ExportProfileErrorCode.HEADER_DUPLICATE: return 'headerDuplicate';
    default: return 'generic';
  }
}
