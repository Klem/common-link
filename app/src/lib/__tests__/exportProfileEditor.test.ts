import { describe, expect, it } from 'vitest';
import {
  ExportProfileModel,
  composeSamples,
  dragTargetIndex,
  exportFileName,
  headerInputWidth,
  modelColumnCount,
  modelColumns,
  profileErrorKey,
  reorderColumns,
  sampleCell,
  sampleOfEntry,
  slugOfFormatName,
  toProfileRequest,
  unusedFields,
  validateProfile,
  type ExportProfileDraft,
  type SampleOperation,
} from '../exportProfileEditor';
import {
  CsvSeparator,
  EXPORT_FIELDS,
  ExportField,
  ExportFileType,
  ExportProfileErrorCode,
  OperationDirection,
  OperationKind,
  type AccountingEntryDto,
} from '@/types/accounting';

const headerOf = (key: string) => `h:${key}`;
const labelOf = (field: ExportField) => `l:${field}`;

const draft = (patch: Partial<ExportProfileDraft> = {}): ExportProfileDraft => ({
  name: 'Cabinet Morel',
  fileType: ExportFileType.XLSX,
  separator: CsvSeparator.SEMICOLON,
  columns: [
    { field: ExportField.DATE, header: 'Date' },
    { field: ExportField.AMOUNT, header: 'Montant' },
  ],
  ...patch,
});

describe('modelColumns', () => {
  it('« Expert-comptable » is the Q14 model: 8 columns, account label and category included', () => {
    expect(modelColumns(ExportProfileModel.ACCOUNTANT, headerOf, labelOf)).toEqual([
      { field: 'date', header: 'h:date' },
      { field: 'code', header: 'h:account' },
      { field: 'accountLabel', header: 'h:accountLabel' },
      { field: 'cat', header: 'h:category' },
      { field: 'label', header: 'h:label' },
      { field: 'camp', header: 'h:analytics' },
      { field: 'outAmt', header: 'h:debit' },
      { field: 'inAmt', header: 'h:credit' },
    ]);
  });

  it('« Simple » has date, label, donor or payee and the signed amount', () => {
    expect(modelColumns(ExportProfileModel.SIMPLE, headerOf, labelOf).map((c) => c.field))
      .toEqual(['date', 'label', 'who', 'amount']);
  });

  it('« Complet » has every field in the backend order, headed by its label (receipt after who, account label after code)', () => {
    const full = modelColumns(ExportProfileModel.FULL, headerOf, labelOf);
    expect(full.map((c) => c.field)).toEqual([...EXPORT_FIELDS]);
    expect(full.map((c) => c.field)).toEqual([
      'date', 'paymentDate', 'kind', 'amount', 'inAmt', 'outAmt', 'label', 'who', 'receipt', 'camp', 'cat', 'code',
      'accountLabel', 'ref', 'id',
    ]);
    expect(full[0]).toEqual({ field: 'date', header: 'l:date' });
  });

  it('counts the columns of each model (tile stripes)', () => {
    expect(modelColumnCount(ExportProfileModel.ACCOUNTANT)).toBe(8);
    expect(modelColumnCount(ExportProfileModel.SIMPLE)).toBe(4);
    expect(modelColumnCount(ExportProfileModel.FULL)).toBe(15);
  });
});

describe('validateProfile — backend rules, backend order', () => {
  it('accepts a valid draft', () => {
    expect(validateProfile(draft(), [])).toBeNull();
  });

  it('name: required after trimming', () => {
    expect(validateProfile(draft({ name: '   ' }), [])).toBe(ExportProfileErrorCode.NAME_REQUIRED);
  });

  it('name: at most 100 characters after trimming', () => {
    expect(validateProfile(draft({ name: ` ${'a'.repeat(100)} ` }), [])).toBeNull();
    expect(validateProfile(draft({ name: 'a'.repeat(101) }), [])).toBe(ExportProfileErrorCode.NAME_TOO_LONG);
  });

  it('name: unique among the other formats, case-insensitively and trimmed', () => {
    expect(validateProfile(draft({ name: ' cabinet MOREL ' }), ['Cabinet Morel'])).toBe(ExportProfileErrorCode.NAME_TAKEN);
    expect(validateProfile(draft(), ['Autre'])).toBeNull();
  });

  it('columns: at least one', () => {
    expect(validateProfile(draft({ columns: [] }), [])).toBe(ExportProfileErrorCode.COLUMNS_REQUIRED);
  });

  it('headers: required, at most 100 characters, unique case-insensitively', () => {
    const cols = (a: string, b: string) => [
      { field: ExportField.DATE, header: a },
      { field: ExportField.AMOUNT, header: b },
    ];
    expect(validateProfile(draft({ columns: cols('Date', '  ') }), [])).toBe(ExportProfileErrorCode.HEADER_REQUIRED);
    expect(validateProfile(draft({ columns: cols('Date', 'x'.repeat(101)) }), [])).toBe(ExportProfileErrorCode.HEADER_TOO_LONG);
    expect(validateProfile(draft({ columns: cols('Date', ` ${'x'.repeat(100)} `) }), [])).toBeNull();
    expect(validateProfile(draft({ columns: cols('Date', ' DATE ') }), [])).toBe(ExportProfileErrorCode.HEADER_DUPLICATE);
  });

  it('fields: each at most once', () => {
    const columns = [
      { field: ExportField.DATE, header: 'Jour' },
      { field: ExportField.DATE, header: 'Date' },
    ];
    expect(validateProfile(draft({ columns }), [])).toBe(ExportProfileErrorCode.FIELD_DUPLICATE);
  });

  it('separator: required and ; or , for CSV, ignored (never sent) for XLSX and TSV', () => {
    expect(validateProfile(draft({ fileType: ExportFileType.CSV, separator: null }), [])).toBe(ExportProfileErrorCode.SEPARATOR_REQUIRED);
    expect(validateProfile(draft({ fileType: ExportFileType.CSV, separator: '|' as CsvSeparator }), []))
      .toBe(ExportProfileErrorCode.SEPARATOR_INVALID);
    expect(validateProfile(draft({ fileType: ExportFileType.CSV, separator: CsvSeparator.COMMA }), [])).toBeNull();
    expect(validateProfile(draft({ fileType: ExportFileType.TSV, separator: CsvSeparator.COMMA }), [])).toBeNull();
  });

  it('reports the first failing rule only, in the order of the 422 codes', () => {
    const broken = draft({ name: '', columns: [] });
    expect(validateProfile(broken, [])).toBe(ExportProfileErrorCode.NAME_REQUIRED);
    expect(validateProfile({ ...broken, name: 'Taken' }, ['taken'])).toBe(ExportProfileErrorCode.NAME_TAKEN);
    expect(validateProfile({ ...broken, name: 'Free' }, ['taken'])).toBe(ExportProfileErrorCode.COLUMNS_REQUIRED);
    const headers = draft({
      columns: [
        { field: ExportField.DATE, header: 'x'.repeat(101) },
        { field: ExportField.AMOUNT, header: '' },
      ],
    });
    expect(validateProfile(headers, [])).toBe(ExportProfileErrorCode.HEADER_REQUIRED);
    const dupBoth = draft({
      columns: [
        { field: ExportField.DATE, header: 'A' },
        { field: ExportField.DATE, header: 'a' },
      ],
    });
    expect(validateProfile(dupBoth, [])).toBe(ExportProfileErrorCode.HEADER_DUPLICATE);
    expect(validateProfile(draft({ name: '', fileType: ExportFileType.CSV, separator: null }), []))
      .toBe(ExportProfileErrorCode.NAME_REQUIRED);
  });
});

describe('toProfileRequest', () => {
  it('trims name and headers, keeps the order, sends the separator for CSV only', () => {
    const request = toProfileRequest(draft({
      name: '  Cabinet Morel ',
      fileType: ExportFileType.CSV,
      separator: CsvSeparator.COMMA,
      columns: [{ field: ExportField.ID, header: ' N° ' }, { field: ExportField.DATE, header: 'Date' }],
    }));
    expect(request).toEqual({
      name: 'Cabinet Morel',
      fileType: 'CSV',
      separator: ',',
      columns: [{ field: 'id', header: 'N°' }, { field: 'date', header: 'Date' }],
    });
  });

  it('sends a null separator for XLSX and TSV, even after a CSV separator was picked', () => {
    expect(toProfileRequest(draft({ fileType: ExportFileType.XLSX, separator: CsvSeparator.COMMA })).separator).toBeNull();
    expect(toProfileRequest(draft({ fileType: ExportFileType.TSV, separator: CsvSeparator.SEMICOLON })).separator).toBeNull();
    expect(toProfileRequest(draft({ fileType: ExportFileType.TSV })).fileType).toBe('TSV');
  });
});

describe('column moves', () => {
  it('reorderColumns moves one item and keeps the others in order, without mutating', () => {
    const cols = ['a', 'b', 'c', 'd'];
    expect(reorderColumns(cols, 0, 2)).toEqual(['b', 'c', 'a', 'd']);
    expect(reorderColumns(cols, 3, 1)).toEqual(['a', 'd', 'b', 'c']);
    expect(reorderColumns(cols, 1, 2)).toEqual(['a', 'c', 'b', 'd']);
    expect(reorderColumns(cols, 0, -1)).toEqual(cols);
    expect(reorderColumns(cols, 3, 4)).toEqual(cols);
    expect(cols).toEqual(['a', 'b', 'c', 'd']);
  });

  it('dragTargetIndex: crosses a column on the right past 40 % of its width, on the left before 60 %', () => {
    // Four 100px columns starting at 0.
    const boxes = [0, 100, 200, 300].map((left) => ({ left, width: 100 }));
    expect(dragTargetIndex(1, 150, boxes)).toBe(1); // over itself
    expect(dragTargetIndex(1, 239, boxes)).toBe(1); // before 40 % of column 2
    expect(dragTargetIndex(1, 241, boxes)).toBe(2);
    expect(dragTargetIndex(1, 345, boxes)).toBe(3); // rightmost crossed column wins
    expect(dragTargetIndex(2, 161, boxes)).toBe(2); // after 60 % of column 1
    expect(dragTargetIndex(2, 159, boxes)).toBe(1);
    expect(dragTargetIndex(2, 10, boxes)).toBe(0); // leftmost crossed column wins
  });

  it('unusedFields lists the fields no column uses, in the backend order', () => {
    expect(unusedFields(modelColumns(ExportProfileModel.ACCOUNTANT, headerOf, labelOf)))
      .toEqual(['paymentDate', 'kind', 'amount', 'who', 'receipt', 'ref', 'id']);
    expect(unusedFields(modelColumns(ExportProfileModel.FULL, headerOf, labelOf))).toEqual([]);
  });

  it('headerInputWidth: 8 px per character + 18, at least 60 px', () => {
    expect(headerInputWidth('')).toBe(60);
    expect(headerInputWidth('Date')).toBe(60);
    expect(headerInputWidth('Libellé du compte')).toBe(17 * 8 + 18);
  });
});

describe('slugOfFormatName — mirror of the backend ExportFileNames.slug', () => {
  it.each([
    ['Cabinet Morel', 'cabinet-morel'],
    ['BasiCompta', 'basicompta'],
    ['  Été 2026 — Trésorerie !', 'ete-2026-tresorerie'],
    ['Œuvre & cœur', 'oeuvre-coeur'],
    ['Æther', 'aether'],
    ['🙂🙂', 'export'],
    ['', 'export'],
    ['---', 'export'],
  ])('%s → %s', (name, slug) => {
    expect(slugOfFormatName(name)).toBe(slug);
  });

  it('cuts at 80 characters and drops a trailing dash left by the cut', () => {
    expect(slugOfFormatName('a'.repeat(100))).toBe('a'.repeat(80));
    expect(slugOfFormatName(`${'a'.repeat(79)} ${'b'.repeat(20)}`)).toBe('a'.repeat(79));
  });

  it('exportFileName is {slug}-{AAAA-MM}.{ext} with the month of the given day', () => {
    expect(exportFileName('Cabinet Morel', ExportFileType.CSV, '2026-11-29')).toBe('cabinet-morel-2026-11.csv');
    expect(exportFileName('', ExportFileType.XLSX, '2027-01-01')).toBe('export-2027-01.xlsx');
    expect(exportFileName('Expert-comptable', ExportFileType.TSV, '2026-11-29')).toBe('expert-comptable-2026-11.tsv');
  });
});

describe('profileErrorKey', () => {
  it('maps the 422 codes the editor can meet to the mock-up messages, anything else to the generic one', () => {
    expect(profileErrorKey(ExportProfileErrorCode.NAME_REQUIRED)).toBe('nameRequired');
    expect(profileErrorKey(ExportProfileErrorCode.NAME_TOO_LONG)).toBe('nameTooLong');
    expect(profileErrorKey(ExportProfileErrorCode.NAME_TAKEN)).toBe('nameTaken');
    expect(profileErrorKey(ExportProfileErrorCode.COLUMNS_REQUIRED)).toBe('columnsRequired');
    expect(profileErrorKey(ExportProfileErrorCode.HEADER_REQUIRED)).toBe('headerRequired');
    expect(profileErrorKey(ExportProfileErrorCode.HEADER_TOO_LONG)).toBe('headerTooLong');
    expect(profileErrorKey(ExportProfileErrorCode.HEADER_DUPLICATE)).toBe('headerDuplicate');
    expect(profileErrorKey(ExportProfileErrorCode.FIELD_DUPLICATE)).toBe('generic');
    expect(profileErrorKey(ExportProfileErrorCode.SEPARATOR_REQUIRED)).toBe('generic');
    expect(profileErrorKey('SOMETHING_ELSE')).toBe('generic');
    expect(profileErrorKey(null)).toBe('generic');
  });
});

describe('sample rows', () => {
  const donation: SampleOperation = {
    direction: OperationDirection.IN,
    date: '2026-11-05',
    paymentDate: '2026-11-12',
    label: 'Don',
    who: 'Marie D.',
    receipt: '2026-0042',
    campaignName: 'Classe verte',
    code: '7541',
    accountLabel: 'Dons manuels',
    category: 'Dons',
    amount: 1250.5,
    proofReference: null,
    publicRef: 'ref-1',
  };
  const expense: SampleOperation = {
    ...donation,
    direction: OperationDirection.OUT,
    label: 'Transport',
    who: 'Autocars Martin',
    receipt: null,
    code: '625',
    accountLabel: null,
    category: 'Déplacements',
    amount: 320.4,
    paymentDate: '2026-11-05',
    proofReference: 'FAC-1',
  };
  const kind = (d: OperationDirection) => (d === OperationDirection.IN ? 'Recette' : 'Dépense');

  it('renders each field as the CSV file writes it', () => {
    const cell = (field: ExportField, op: SampleOperation) => sampleCell(field, op, kind);
    expect(cell(ExportField.DATE, donation)).toBe('05/11/2026');
    expect(cell(ExportField.PAYMENT_DATE, donation)).toBe('12/11/2026');
    expect(cell(ExportField.PAYMENT_DATE, expense)).toBe('05/11/2026');
    expect(cell(ExportField.KIND, donation)).toBe('Recette');
    expect(cell(ExportField.KIND, expense)).toBe('Dépense');
    expect(cell(ExportField.AMOUNT, donation)).toBe('1250,50');
    expect(cell(ExportField.AMOUNT, expense)).toBe('-320,40');
    expect(cell(ExportField.IN_AMT, donation)).toBe('1250,50');
    expect(cell(ExportField.IN_AMT, expense)).toBe('');
    expect(cell(ExportField.OUT_AMT, donation)).toBe('');
    expect(cell(ExportField.OUT_AMT, expense)).toBe('320,40');
    expect(cell(ExportField.RECEIPT, expense)).toBe('');
    expect(cell(ExportField.ACCOUNT_LABEL, expense)).toBe('');
    expect(cell(ExportField.REF, expense)).toBe('FAC-1');
    expect(cell(ExportField.ID, donation)).toBe('ref-1');
    expect(cell(ExportField.CAMP, donation)).toBe('Classe verte');
    expect(cell(ExportField.CAT, expense)).toBe('Déplacements');
    expect(cell(ExportField.CODE, expense)).toBe('625');
    expect(cell(ExportField.WHO, expense)).toBe('Autocars Martin');
    expect(cell(ExportField.LABEL, donation)).toBe('Don');
  });

  it('composeSamples: donation, expense, donation — each missing real one replaced by its fixed sample', () => {
    const fixed = [
      { ...donation, who: 'F1' }, { ...expense, who: 'F2' }, { ...donation, who: 'F3' },
    ] as [SampleOperation, SampleOperation, SampleOperation];
    expect(composeSamples([], [], fixed).map((s) => s.who)).toEqual(['F1', 'F2', 'F3']);
    expect(composeSamples([donation], [], fixed).map((s) => s.who)).toEqual(['Marie D.', 'F2', 'F3']);
    expect(composeSamples([donation, { ...donation, who: 'R2' }], [expense], fixed).map((s) => s.who))
      .toEqual(['Marie D.', 'Autocars Martin', 'R2']);
  });

  it('sampleOfEntry keeps what the file renders from an operation', () => {
    const entry: AccountingEntryDto = {
      kind: OperationKind.PAYOUT,
      direction: OperationDirection.OUT,
      id: 'id-1',
      publicRef: 'pub-1',
      date: '2026-11-04',
      paymentDate: '2026-11-04',
      confirmedAt: '2026-11-04T10:00:00Z',
      label: 'Bancs',
      who: 'Menuiserie',
      receipt: null,
      campaignId: 'c1',
      campaignName: 'Cour',
      code: '606',
      accountLabel: 'Achats',
      category: 'Matériel',
      amount: 99,
      proof: { date: null, reference: 'FAC-9', fileName: null, hasFile: false },
      isNew: true,
    };
    expect(sampleOfEntry(entry)).toEqual({
      direction: 'OUT', date: '2026-11-04', paymentDate: '2026-11-04', label: 'Bancs', who: 'Menuiserie', receipt: null, campaignName: 'Cour',
      code: '606', accountLabel: 'Achats', category: 'Matériel', amount: 99, proofReference: 'FAC-9', publicRef: 'pub-1',
    });
  });
});
