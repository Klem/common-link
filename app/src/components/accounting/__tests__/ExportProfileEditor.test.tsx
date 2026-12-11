import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { AxiosError, type AxiosResponse } from 'axios';
import { ExportProfileEditor, type ExportProfileEditorProps } from '../ExportProfileEditor';
import { useToastStore } from '@/stores/toastStore';
import { readStoredDefaultFormat, writeDefaultFormat } from '@/lib/accountingPreferences';
import {
  ExportProfileErrorCode,
  OperationDirection,
  OperationKind,
  type AccountingEntriesDto,
  type AccountingEntryDto,
  type ExportProfileDto,
} from '@/types/accounting';
import fr from '../../../../messages/fr.json';

// Real French messages: the labels below are the mock-up wording.

const { mockCreate, mockUpdate, mockDelete, mockEntries } = vi.hoisted(() => ({
  mockCreate: vi.fn(),
  mockUpdate: vi.fn(),
  mockDelete: vi.fn(),
  mockEntries: vi.fn(),
}));
vi.mock('@/lib/api/accounting', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/accounting')>()),
  createExportProfile: mockCreate,
  updateExportProfile: mockUpdate,
  deleteExportProfile: mockDelete,
  getAccountingEntries: mockEntries,
}));
vi.mock('@/lib/accountingChart', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/accountingChart')>()),
  parisToday: () => '2026-11-29',
}));

const ASSOCIATION = 'asso-1';

const MOREL: ExportProfileDto = {
  id: 'p-morel',
  name: 'Cabinet Morel',
  fileType: 'CSV',
  separator: ';',
  columns: [
    { field: 'date', header: 'Date' },
    { field: 'code', header: 'Compte' },
    { field: 'inAmt', header: 'Crédit' },
  ],
  createdAt: '2026-11-01T10:00:00Z',
  updatedAt: '2026-11-01T10:00:00Z',
  version: 2,
};

const entry = (patch: Partial<AccountingEntryDto>): AccountingEntryDto => ({
  kind: OperationKind.DONATION,
  direction: OperationDirection.IN,
  id: 'e',
  publicRef: null,
  date: '2026-11-20',
  paymentDate: '2026-11-27',
  confirmedAt: '2026-11-20T10:00:00Z',
  label: 'Don',
  who: 'Réel',
  receipt: null,
  campaignId: 'c1',
  campaignName: 'Vraie campagne',
  code: '7541',
  accountLabel: 'Dons manuels',
  category: 'Dons',
  amount: 10,
  proof: null,
  isNew: false,
  ...patch,
});
const page = (items: AccountingEntryDto[]): AccountingEntriesDto => ({ items, total: items.length, counts: { ALL: 0, IN: 0, OUT: 0 } });

const httpError = (status: number, code?: string) =>
  new AxiosError('refused', 'ERR', undefined, undefined, { status, data: code ? { code } : {} } as AxiosResponse);

function renderEditor(props: Partial<ExportProfileEditorProps> = {}) {
  const onClose = vi.fn();
  const onSaved = vi.fn();
  const onDeleted = vi.fn();
  const onStale = vi.fn();
  const all: ExportProfileEditorProps = {
    open: true,
    profiles: [MOREL],
    associationId: ASSOCIATION,
    onClose,
    onSaved,
    onDeleted,
    onStale,
    ...props,
  };
  const result = render(
    <NextIntlClientProvider locale="fr" messages={fr}>
      <ExportProfileEditor {...all} />
    </NextIntlClientProvider>,
  );
  return { ...result, onClose, onSaved, onDeleted, onStale };
}

/** Header texts of the preview (second row), whatever the mode. */
function headers(): string[] {
  return Array.from(document.querySelectorAll<HTMLElement>('.sx-h th[data-f]')).map((th) => {
    const input = th.querySelector('input');
    return input ? input.value : th.textContent ?? '';
  });
}
const fields = () => Array.from(document.querySelectorAll<HTMLElement>('.sx-h th[data-f]')).map((th) => th.dataset.f);
const nameInput = () => screen.getByRole('textbox', { name: 'Nom du format' });
const errorText = () => screen.getByTestId('profile-error').textContent;
const createButton = () => screen.getByRole('button', { name: 'Créer mon format' });
const customize = () => fireEvent.click(screen.getByRole('button', { name: /Personnaliser les colonnes/ }));
const headerInput = (letter: string) => screen.getByRole('textbox', { name: new RegExp(`^Nom de la colonne ${letter} `) });

beforeEach(() => {
  mockCreate.mockReset();
  mockUpdate.mockReset();
  mockDelete.mockReset();
  mockEntries.mockReset();
  mockEntries.mockResolvedValue(page([]));
  useToastStore.setState({ toasts: [] });
  window.localStorage.clear();
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe('ExportProfileEditor — opening', () => {
  it('renders nothing while closed', () => {
    renderEditor({ open: false });
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('creation: stacked overlay in a portal, « Expert-comptable » model (Q14), file name of this month', async () => {
    renderEditor();

    const dialog = screen.getByRole('dialog', { name: 'Créer mon format' });
    expect(dialog).toHaveClass('mod', 'acx-pr-mod');
    expect(dialog.parentElement).toHaveClass('ov', 'ov-top', 'on');
    expect(dialog.parentElement?.parentElement).toBe(document.body);
    expect(nameInput()).toHaveValue('Expert-comptable');
    expect(nameInput()).toHaveFocus();
    expect(screen.getByRole('radio', { name: 'Expert-comptable' })).toHaveAttribute('aria-checked', 'true');
    expect(headers()).toEqual(['Date', 'Compte', 'Libellé du compte', 'Catégorie', 'Libellé', 'Analytique', 'Débit', 'Crédit']);
    expect(screen.getByText('expert-comptable-2026-11.xlsx')).toHaveClass('sx-file');
    expect(screen.getByText('8 col.')).toHaveClass('acx-sx-cols');
    expect(screen.getByRole('radio', { name: /Excel/ })).toHaveAttribute('aria-checked', 'true');
    expect(screen.queryByRole('radiogroup', { name: 'Séparateur' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Supprimer ce format' })).not.toBeInTheDocument();
    expect(createButton()).toBeEnabled();
    expect(errorText()).toBe('');
    await waitFor(() => expect(mockEntries).toHaveBeenCalledTimes(2));
  });

  it('edition: title, stored values, no model tiles, delete button, « Enregistrer »', () => {
    renderEditor({ profile: MOREL });

    expect(screen.getByRole('dialog', { name: 'Modifier « Cabinet Morel »' })).toBeInTheDocument();
    expect(nameInput()).toHaveValue('Cabinet Morel');
    expect(screen.queryByRole('radiogroup', { name: 'Modèle' })).not.toBeInTheDocument();
    expect(screen.getByRole('radio', { name: /CSV/ })).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByRole('radio', { name: ';' })).toHaveAttribute('aria-checked', 'true');
    expect(headers()).toEqual(['Date', 'Compte', 'Crédit']);
    expect(screen.getByText('cabinet-morel-2026-11.csv')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Supprimer ce format' })).toHaveClass('acx-del');
    // Its own name is not « taken ».
    expect(screen.getByRole('button', { name: 'Enregistrer' })).toBeEnabled();
  });
});

describe('ExportProfileEditor — models and file', () => {
  it('a model replaces the columns; the name follows the model until it is typed', () => {
    renderEditor();

    fireEvent.click(screen.getByRole('radio', { name: 'Simple' }));
    expect(headers()).toEqual(['Date', 'Libellé', 'Donateur ou bénéficiaire', 'Montant']);
    expect(nameInput()).toHaveValue('Simple');
    expect(screen.getByText('simple-2026-11.xlsx')).toBeInTheDocument();

    fireEvent.change(nameInput(), { target: { value: 'Mon trésorier' } });
    fireEvent.click(screen.getByRole('radio', { name: 'Complet' }));
    expect(nameInput()).toHaveValue('Mon trésorier');
    expect(fields()).toEqual([
      'date', 'paymentDate', 'kind', 'amount', 'inAmt', 'outAmt', 'label', 'who', 'receipt', 'camp', 'cat', 'code',
      'accountLabel', 'ref', 'id',
    ]);
    expect(headers()).toContain('N° reçu fiscal');
    expect(headers()).toContain('Libellé du compte');
    expect(screen.getByText('mon-tresorier-2026-11.xlsx')).toBeInTheDocument();
  });

  it('CSV shows the separator choice; the extension follows the file type', () => {
    renderEditor();

    fireEvent.click(screen.getByRole('radio', { name: /CSV/ }));
    const separators = screen.getByRole('radiogroup', { name: 'Séparateur' });
    expect(within(separators).getByRole('radio', { name: ';' })).toHaveAttribute('aria-checked', 'true');
    fireEvent.click(within(separators).getByRole('radio', { name: ',' }));
    expect(within(separators).getByRole('radio', { name: ',' })).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByText('expert-comptable-2026-11.csv')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('radio', { name: /TSV/ }));
    expect(screen.queryByRole('radiogroup', { name: 'Séparateur' })).not.toBeInTheDocument();
    expect(screen.getByText('expert-comptable-2026-11.tsv')).toBeInTheDocument();
  });
});

describe('ExportProfileEditor — sample rows', () => {
  it('shows two real donations and a real expense, loaded one request after the other', async () => {
    mockEntries.mockImplementation((query: { type: string }) => Promise.resolve(query.type === 'IN'
      ? page([entry({ who: 'Alice' }), entry({ who: 'Bob', amount: 75.5 })])
      : page([entry({ direction: OperationDirection.OUT, kind: OperationKind.PAYOUT, who: 'Menuiserie', label: 'Bancs', amount: 99 })])));
    renderEditor();
    fireEvent.click(screen.getByRole('radio', { name: 'Simple' }));

    await waitFor(() => expect(screen.getByText('Bob')).toBeInTheDocument());
    // Silent requests: a failure only means fixed samples, never a global error toast.
    expect(mockEntries).toHaveBeenNthCalledWith(
      1, expect.objectContaining({ type: 'IN', limit: 2, sort: 'date', direction: 'desc' }), { silentErrors: true },
    );
    expect(mockEntries).toHaveBeenNthCalledWith(2, expect.objectContaining({ type: 'OUT', limit: 1 }), { silentErrors: true });
    expect(mockEntries.mock.calls[0][0]).not.toHaveProperty('from');
    expect(mockEntries.mock.calls[0][0]).not.toHaveProperty('dir');

    const rows = Array.from(document.querySelectorAll('.sx tbody tr')).map((tr) =>
      Array.from(tr.querySelectorAll('td')).map((td) => td.textContent));
    expect(rows).toEqual([
      ['2', '20/11/2026', 'Don', 'Alice', '10,00'],
      ['3', '20/11/2026', 'Bancs', 'Menuiserie', '-99,00'],
      ['4', '20/11/2026', 'Don', 'Bob', '75,50'],
    ]);
  });

  it('falls back to the fixed samples when there is no operation (or the read fails)', async () => {
    mockEntries.mockRejectedValue(httpError(500));
    renderEditor();
    await waitFor(() => expect(mockEntries).toHaveBeenCalled());

    expect(document.querySelectorAll('.sx tbody tr')).toHaveLength(3);
    expect(screen.getAllByText('Dons manuels')).toHaveLength(2);
    expect(screen.getByText('Transport aller-retour')).toBeInTheDocument();
    expect(screen.getByText('320,40')).toBeInTheDocument(); // Débit of the expense
  });
});

describe('ExportProfileEditor — customising the columns', () => {
  it('renames a header: auto width, source-field hint, live validation', () => {
    renderEditor();
    customize();

    const input = headerInput('B');
    expect(input).toHaveValue('Compte');
    // « Compte » is not the field label « Compte comptable »: the hint names the source field.
    const hint = input.closest('th')?.querySelector('.sx-src');
    expect(hint).toHaveTextContent('Compte comptable');

    fireEvent.change(input, { target: { value: 'Compte comptable' } });
    expect(hint).toHaveTextContent('');
    expect(input.style.getPropertyValue('--w')).toBe(`${16 * 8 + 18}px`);

    fireEvent.change(input, { target: { value: '  ' } });
    expect(errorText()).toBe('Chaque colonne a besoin d’un nom.');
    expect(createButton()).toBeDisabled();
    expect(input.style.getPropertyValue('--w')).toBe('60px');
  });

  it('entering the editing mode focuses the first header; « Terminé » leaves it', () => {
    renderEditor();
    customize();
    expect(screen.getByTestId('sx')).toHaveClass('sx', 'edit');
    expect(headerInput('A')).toHaveFocus();

    fireEvent.click(screen.getByRole('button', { name: /Terminé/ }));
    expect(screen.getByTestId('sx')).not.toHaveClass('edit');
    expect(screen.queryByRole('textbox', { name: /Nom de la colonne/ })).not.toBeInTheDocument();
  });

  it('‹ › move a column and keep the focus on the moved column', () => {
    renderEditor();
    customize();

    expect(screen.getByRole('button', { name: 'Déplacer « Date » à gauche' })).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: 'Déplacer « Date » à droite' }));
    expect(fields().slice(0, 3)).toEqual(['code', 'date', 'accountLabel']);
    expect(screen.getByRole('button', { name: 'Déplacer « Date » à droite' })).toHaveFocus();

    fireEvent.click(screen.getByRole('button', { name: 'Déplacer « Date » à gauche' }));
    expect(fields().slice(0, 2)).toEqual(['date', 'code']);
    // Back to the first place: the « ‹ » button is disabled, the focus goes to « › ».
    expect(screen.getByRole('button', { name: 'Déplacer « Date » à droite' })).toHaveFocus();

    fireEvent.click(screen.getByRole('button', { name: 'Déplacer « Crédit » à gauche' }));
    expect(fields().slice(-2)).toEqual(['inAmt', 'outAmt']);
    expect(screen.getByRole('button', { name: 'Déplacer « Débit » à droite' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Déplacer « Crédit » à gauche' })).toHaveFocus();
  });

  it('× removes a column; the « + » menu adds an unused field with its label as header', () => {
    renderEditor();
    customize();

    fireEvent.click(screen.getByRole('button', { name: 'Retirer la colonne Analytique' }));
    expect(fields()).not.toContain('camp');
    expect(screen.getByText('7 col.')).toBeInTheDocument();

    const addButton = screen.getByRole('button', { name: /Ajouter une colonne/ });
    expect(within(addButton).getByText('8')).toHaveClass('sx-count');
    fireEvent.click(screen.getByRole('button', { name: 'Ajouter une information' }));
    const menu = screen.getByRole('menu');
    expect(menu).toHaveClass('sx-menu', 'on');
    expect(within(menu).getAllByRole('menuitem').map((b) => b.textContent)).toEqual([
      'Date de paiement', 'Recette ou dépense', 'Montant (+/−)', 'Donateur ou bénéficiaire', 'N° reçu fiscal', 'Campagne',
      'Réf. justificatif', 'N° d’opération',
    ]);
    expect(within(menu).getAllByRole('menuitem')[0]).toHaveFocus();

    fireEvent.click(within(menu).getByRole('menuitem', { name: 'N° reçu fiscal' }));
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(fields().at(-1)).toBe('receipt');
    expect(headers().at(-1)).toBe('N° reçu fiscal');
    expect(headerInput('H')).toHaveFocus();
  });

  it('the « + » is gone once every field is used', () => {
    renderEditor();
    fireEvent.click(screen.getByRole('radio', { name: 'Complet' }));
    customize();
    expect(screen.queryByRole('button', { name: 'Ajouter une information' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Ajouter une colonne/ })).not.toBeInTheDocument();
  });

  it('a click outside closes the menu', () => {
    renderEditor();
    customize();
    fireEvent.click(screen.getByRole('button', { name: 'Ajouter une information' }));
    expect(screen.getByRole('menu')).toBeInTheDocument();
    fireEvent.click(nameInput());
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });
});

describe('ExportProfileEditor — validation messages (mock-up l.1144-1149 + « trop long »)', () => {
  it.each([
    ['', 'Donnez un nom à ce format.'],
    ['x'.repeat(101), 'Ce nom est trop long : 100 caractères maximum.'],
    [' cabinet morel ', 'Un format porte déjà ce nom.'],
  ])('name « %s »', (name, message) => {
    renderEditor();
    fireEvent.change(nameInput(), { target: { value: name } });
    expect(errorText()).toBe(message);
    expect(screen.getByTestId('profile-error')).toHaveAttribute('role', 'alert');
    expect(createButton()).toBeDisabled();
  });

  it('no column left', () => {
    renderEditor();
    fireEvent.click(screen.getByRole('radio', { name: 'Simple' }));
    customize();
    for (const header of ['Date', 'Libellé', 'Donateur ou bénéficiaire', 'Montant']) {
      fireEvent.click(screen.getByRole('button', { name: `Retirer la colonne ${header}` }));
    }
    expect(errorText()).toBe('Gardez au moins une colonne.');
    expect(createButton()).toBeDisabled();
  });

  it('header too long, then duplicated (case-insensitive)', () => {
    renderEditor();
    customize();
    fireEvent.change(headerInput('B'), { target: { value: 'y'.repeat(101) } });
    expect(errorText()).toBe('Un nom de colonne est trop long : 100 caractères maximum.');

    fireEvent.change(headerInput('B'), { target: { value: ' DATE ' } });
    expect(errorText()).toBe('Deux colonnes portent le même nom.');
    expect(createButton()).toBeDisabled();

    fireEvent.change(headerInput('B'), { target: { value: 'Compte' } });
    expect(errorText()).toBe('');
    expect(createButton()).toBeEnabled();
  });

  it('shows the first failing rule only (name before columns)', () => {
    renderEditor();
    fireEvent.click(screen.getByRole('radio', { name: 'Simple' }));
    customize();
    for (const header of ['Date', 'Libellé', 'Donateur ou bénéficiaire', 'Montant']) {
      fireEvent.click(screen.getByRole('button', { name: `Retirer la colonne ${header}` }));
    }
    fireEvent.change(nameInput(), { target: { value: '' } });
    expect(errorText()).toBe('Donnez un nom à ce format.');
  });
});

describe('ExportProfileEditor — save', () => {
  it('creates the format: trimmed body, upper-case file type, null separator for XLSX; toast, onSaved, onClose', async () => {
    const saved = { ...MOREL, id: 'p-new', name: 'Mon format', fileType: 'XLSX' as const, separator: null };
    mockCreate.mockResolvedValue(saved);
    const { onSaved, onClose } = renderEditor();

    fireEvent.change(nameInput(), { target: { value: '  Mon format ' } });
    fireEvent.click(screen.getByRole('radio', { name: /CSV/ }));
    fireEvent.click(screen.getByRole('radio', { name: /Excel/ }));
    fireEvent.click(createButton());

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(saved, true));
    expect(mockCreate).toHaveBeenCalledWith({
      name: 'Mon format',
      fileType: 'XLSX',
      separator: null,
      columns: [
        { field: 'date', header: 'Date' },
        { field: 'code', header: 'Compte' },
        { field: 'accountLabel', header: 'Libellé du compte' },
        { field: 'cat', header: 'Catégorie' },
        { field: 'label', header: 'Libellé' },
        { field: 'camp', header: 'Analytique' },
        { field: 'outAmt', header: 'Débit' },
        { field: 'inAmt', header: 'Crédit' },
      ],
    });
    expect(onClose).toHaveBeenCalled();
    expect(useToastStore.getState().toasts).toEqual([
      expect.objectContaining({ type: 'success', messageKey: 'exportProfileCreated', values: { name: 'Mon format' } }),
    ]);
  });

  it('sends the CSV separator, and none for TSV', async () => {
    mockCreate.mockResolvedValue({ ...MOREL, id: 'p-new' });
    renderEditor();
    fireEvent.click(screen.getByRole('radio', { name: /CSV/ }));
    fireEvent.click(screen.getByRole('radio', { name: ',' }));
    fireEvent.click(createButton());
    await waitFor(() => expect(mockCreate).toHaveBeenCalledTimes(1));
    expect(mockCreate.mock.calls[0][0]).toMatchObject({ fileType: 'CSV', separator: ',' });
  });

  it('TSV: separator null', async () => {
    mockCreate.mockResolvedValue({ ...MOREL, id: 'p-new' });
    renderEditor();
    fireEvent.click(screen.getByRole('radio', { name: /CSV/ }));
    fireEvent.click(screen.getByRole('radio', { name: /TSV/ }));
    fireEvent.click(createButton());
    await waitFor(() => expect(mockCreate).toHaveBeenCalledTimes(1));
    expect(mockCreate.mock.calls[0][0]).toMatchObject({ fileType: 'TSV', separator: null });
  });

  it('updates an existing format (its id and version, its moved columns); toast « enregistré »', async () => {
    const saved = { ...MOREL, updatedAt: '2026-11-29T10:00:00Z', version: 3 };
    mockUpdate.mockResolvedValue(saved);
    const { onSaved, onClose } = renderEditor({ profile: MOREL });

    customize();
    fireEvent.click(screen.getByRole('button', { name: 'Déplacer « Crédit » à gauche' }));
    fireEvent.click(screen.getByRole('button', { name: 'Enregistrer' }));

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(saved, false));
    expect(mockUpdate).toHaveBeenCalledWith(MOREL, {
      name: 'Cabinet Morel',
      fileType: 'CSV',
      separator: ';',
      columns: [
        { field: 'date', header: 'Date' },
        { field: 'inAmt', header: 'Crédit' },
        { field: 'code', header: 'Compte' },
      ],
    });
    expect(mockCreate).not.toHaveBeenCalled();
    expect(onClose).toHaveBeenCalled();
    expect(useToastStore.getState().toasts[0]).toMatchObject({ messageKey: 'exportProfileSaved', values: { name: 'Cabinet Morel' } });
  });

  it.each([
    [ExportProfileErrorCode.NAME_TAKEN, 'Un format porte déjà ce nom.'],
    [ExportProfileErrorCode.HEADER_DUPLICATE, 'Deux colonnes portent le même nom.'],
    [ExportProfileErrorCode.SEPARATOR_REQUIRED, 'Impossible d’enregistrer ce format. Réessayez.'],
    ['SOMETHING_NEW', 'Impossible d’enregistrer ce format. Réessayez.'],
  ])('maps a server 422 %s to its message, cleared by the next edit', async (code, message) => {
    mockCreate.mockRejectedValue(httpError(422, code));
    const { onSaved, onClose } = renderEditor();

    fireEvent.click(createButton());
    await waitFor(() => expect(errorText()).toBe(message));
    expect(onSaved).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
    expect(createButton()).toBeEnabled();

    fireEvent.change(nameInput(), { target: { value: 'Autre nom' } });
    expect(errorText()).toBe('');
  });

  it('a network / server failure shows the generic message', async () => {
    mockCreate.mockRejectedValue(new Error('network'));
    renderEditor();
    fireEvent.click(createButton());
    await waitFor(() => expect(errorText()).toBe('Impossible d’enregistrer ce format. Réessayez.'));
  });

  it('a 404 on « Enregistrer » (deleted from another tab) warns, reloads the list and closes', async () => {
    mockUpdate.mockRejectedValue(httpError(404));
    writeDefaultFormat(ASSOCIATION, 'p:p-morel');
    const { onSaved, onDeleted, onClose } = renderEditor({ profile: MOREL });

    fireEvent.click(screen.getByRole('button', { name: 'Enregistrer' }));

    await waitFor(() => expect(onDeleted).toHaveBeenCalledWith('p-morel'));
    expect(onSaved).not.toHaveBeenCalled();
    expect(onClose).toHaveBeenCalled();
    expect(readStoredDefaultFormat(ASSOCIATION)).toBe('basicompta');
    expect(useToastStore.getState().toasts[0]).toMatchObject({
      type: 'warning', messageKey: 'exportProfileGone', values: { name: 'Cabinet Morel' },
    });
    expect(errorText()).toBe('');
  });

  it('a 409 EXPORT_PROFILE_CONFLICT on « Enregistrer » (modified elsewhere) warns, reloads the list and closes', async () => {
    mockUpdate.mockRejectedValue(httpError(409, 'EXPORT_PROFILE_CONFLICT'));
    writeDefaultFormat(ASSOCIATION, 'p:p-morel');
    const { onSaved, onDeleted, onStale, onClose } = renderEditor({ profile: MOREL });

    fireEvent.click(screen.getByRole('button', { name: 'Enregistrer' }));

    await waitFor(() => expect(onStale).toHaveBeenCalledTimes(1));
    expect(onSaved).not.toHaveBeenCalled();
    expect(onDeleted).not.toHaveBeenCalled();
    expect(onClose).toHaveBeenCalled();
    // The format still exists: the stored default is kept.
    expect(readStoredDefaultFormat(ASSOCIATION)).toBe('p:p-morel');
    expect(useToastStore.getState().toasts[0]).toMatchObject({
      type: 'warning', messageKey: 'exportProfileConflict', values: { name: 'Cabinet Morel' },
    });
    expect(fr.common.exportProfileConflict).toContain('modifié ailleurs');
    expect(errorText()).toBe('');
  });

  it('a 409 without the conflict code is not taken for a concurrent edit: generic message, editor kept open', async () => {
    mockUpdate.mockRejectedValue(httpError(409));
    const { onStale, onClose } = renderEditor({ profile: MOREL });

    fireEvent.click(screen.getByRole('button', { name: 'Enregistrer' }));

    await waitFor(() => expect(errorText()).toBe('Impossible d’enregistrer ce format. Réessayez.'));
    expect(onStale).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
  });
});

describe('ExportProfileEditor — delete', () => {
  it('asks the mock-up confirmation, deletes, falls back to BasiCompta when it was the default format', async () => {
    mockDelete.mockResolvedValue(undefined);
    writeDefaultFormat(ASSOCIATION, 'p:p-morel');
    const { onDeleted, onClose } = renderEditor({ profile: MOREL });

    fireEvent.click(screen.getByRole('button', { name: 'Supprimer ce format' }));
    expect(screen.getByText('Supprimer le format « Cabinet Morel » ? Les exports déjà faits restent téléchargeables.'))
      .toBeInTheDocument();
    expect(mockDelete).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Supprimer' }));
    await waitFor(() => expect(onDeleted).toHaveBeenCalledWith('p-morel'));
    expect(mockDelete).toHaveBeenCalledWith('p-morel');
    expect(readStoredDefaultFormat(ASSOCIATION)).toBe('basicompta');
    expect(onClose).toHaveBeenCalled();
    expect(useToastStore.getState().toasts[0]).toMatchObject({ messageKey: 'exportProfileDeleted', values: { name: 'Cabinet Morel' } });
  });

  it('keeps another default format', async () => {
    mockDelete.mockResolvedValue(undefined);
    writeDefaultFormat(ASSOCIATION, 'p:other');
    const { onDeleted } = renderEditor({ profile: MOREL });

    fireEvent.click(screen.getByRole('button', { name: 'Supprimer ce format' }));
    fireEvent.click(screen.getByRole('button', { name: 'Supprimer' }));
    await waitFor(() => expect(onDeleted).toHaveBeenCalled());
    expect(readStoredDefaultFormat(ASSOCIATION)).toBe('p:other');
  });

  it('cancelling the confirmation deletes nothing; a failed delete is explained', async () => {
    mockDelete.mockRejectedValue(httpError(500));
    const { onDeleted, onClose } = renderEditor({ profile: MOREL });

    fireEvent.click(screen.getByRole('button', { name: 'Supprimer ce format' }));
    const confirm = document.querySelector('.confirm-backdrop') as HTMLElement;
    fireEvent.click(within(confirm).getByText('Annuler'));
    expect(document.querySelector('.confirm-backdrop')).toBeNull();
    expect(mockDelete).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Supprimer ce format' }));
    fireEvent.click(screen.getByRole('button', { name: 'Supprimer' }));
    await waitFor(() => expect(errorText()).toBe('Impossible de supprimer ce format. Réessayez.'));
    expect(onDeleted).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('a 404 on delete means already deleted: removed from the list like a success, no error', async () => {
    mockDelete.mockRejectedValue(httpError(404));
    writeDefaultFormat(ASSOCIATION, 'p:p-morel');
    const { onDeleted, onClose } = renderEditor({ profile: MOREL });

    fireEvent.click(screen.getByRole('button', { name: 'Supprimer ce format' }));
    fireEvent.click(screen.getByRole('button', { name: 'Supprimer' }));

    await waitFor(() => expect(onDeleted).toHaveBeenCalledWith('p-morel'));
    expect(onClose).toHaveBeenCalled();
    expect(readStoredDefaultFormat(ASSOCIATION)).toBe('basicompta');
    expect(useToastStore.getState().toasts[0]).toMatchObject({ type: 'success', messageKey: 'exportProfileDeleted' });
  });
});

describe('ExportProfileEditor — Escape and closing', () => {
  it('Escape closes the « + » menu first, then the editor, and never reaches the windows underneath', () => {
    const underneath = vi.fn();
    document.addEventListener('keydown', underneath);
    const { onClose } = renderEditor();
    customize();
    fireEvent.click(screen.getByRole('button', { name: 'Ajouter une information' }));

    fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Ajouter une information' })).toHaveFocus();

    fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(underneath).not.toHaveBeenCalled();
    document.removeEventListener('keydown', underneath);
  });

  it('the « + » menu sits inside the dialog; a click outside gives the focus back to its opener', () => {
    renderEditor();
    customize();
    const opener = screen.getByRole('button', { name: /Ajouter une colonne/ });
    fireEvent.click(opener);
    expect(screen.getByRole('dialog')).toContainElement(screen.getByRole('menu'));
    fireEvent.click(screen.getByTestId('sx'));
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(opener).toHaveFocus();
  });

  it('Tab brings back into the editor a focus left on the page (its element unmounted)', () => {
    renderEditor();
    (document.activeElement as HTMLElement).blur();
    expect(document.body).toHaveFocus();

    fireEvent.keyDown(document.body, { key: 'Tab' });
    expect(screen.getByRole('button', { name: 'Fermer' })).toHaveFocus();
    (document.activeElement as HTMLElement).blur();
    fireEvent.keyDown(document.body, { key: 'Tab', shiftKey: true });
    expect(screen.getByRole('button', { name: 'Créer mon format' })).toHaveFocus();
  });

  it('Escape with the delete confirmation open only closes the confirmation', () => {
    const { onClose } = renderEditor({ profile: MOREL });
    fireEvent.click(screen.getByRole('button', { name: 'Supprimer ce format' }));
    const message = 'Supprimer le format « Cabinet Morel » ? Les exports déjà faits restent téléchargeables.';
    expect(screen.getByText(message)).toBeInTheDocument();

    fireEvent.keyDown(document.body, { key: 'Escape' });
    expect(screen.queryByText(message)).not.toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('×, « Annuler » and a backdrop click close; a press that started inside does not', () => {
    const { onClose } = renderEditor();
    fireEvent.click(screen.getByRole('button', { name: 'Fermer' }));
    fireEvent.click(screen.getByRole('button', { name: 'Annuler' }));
    expect(onClose).toHaveBeenCalledTimes(2);

    const overlay = screen.getByRole('dialog').parentElement as HTMLElement;
    fireEvent.pointerDown(screen.getByRole('dialog'));
    fireEvent.click(overlay);
    expect(onClose).toHaveBeenCalledTimes(2);
    fireEvent.pointerDown(overlay);
    fireEvent.click(overlay);
    expect(onClose).toHaveBeenCalledTimes(3);
  });

  it('every opening starts afresh', async () => {
    const { rerender } = renderEditor();
    fireEvent.change(nameInput(), { target: { value: 'Brouillon' } });
    const props: ExportProfileEditorProps = {
      open: false, profiles: [], associationId: ASSOCIATION, onClose: vi.fn(), onSaved: vi.fn(), onDeleted: vi.fn(),
      onStale: vi.fn(),
    };
    rerender(<NextIntlClientProvider locale="fr" messages={fr}><ExportProfileEditor {...props} /></NextIntlClientProvider>);
    rerender(<NextIntlClientProvider locale="fr" messages={fr}><ExportProfileEditor {...props} open /></NextIntlClientProvider>);
    await act(async () => {});
    expect(nameInput()).toHaveValue('Expert-comptable');
  });
});
