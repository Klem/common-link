import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { ExportHistoryModal } from '../ExportHistoryModal';
import { useToastStore } from '@/stores/toastStore';
import type { AccountingExportHistoryDto } from '@/types/accounting';
import fr from '../../../../messages/fr.json';

// Real French messages: the labels below are the mock-up wording.

const { mockListExports, mockDownload, mockSave } = vi.hoisted(() => ({
  mockListExports: vi.fn(),
  mockDownload: vi.fn(),
  mockSave: vi.fn(),
}));
vi.mock('@/lib/api/accounting', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/accounting')>()),
  listExports: mockListExports,
  downloadExportFile: mockDownload,
  saveDownloadedFile: mockSave,
}));

const row = (patch: Partial<AccountingExportHistoryDto>): AccountingExportHistoryDto => ({
  id: 'x',
  createdAt: '2026-11-04T08:12:00Z',
  formatName: 'BasiCompta',
  fileType: 'XLSX',
  operationType: 'BOTH',
  campaignId: null,
  campaignName: null,
  period: 'SINCE',
  from: null,
  to: null,
  withProofs: false,
  baseline: true,
  operationCount: 38,
  fileName: 'basicompta-2026-11.xlsx',
  sizeBytes: 100,
  ...patch,
});

// Newest first, as the API answers.
const HISTORY = [
  row({ id: 'nov', createdAt: '2026-11-04T08:12:00Z', operationCount: 38 }),
  row({ id: 'oct', createdAt: '2026-10-01T08:05:00Z', operationCount: 1052, fileName: 'basicompta-2026-10.zip' }),
  row({
    id: 'sep', createdAt: '2026-09-15T16:40:00Z', formatName: 'Cabinet Morel', fileType: 'CSV', operationType: 'OUT',
    campaignId: null, campaignName: 'Classe verte 2026', operationCount: 21, fileName: 'cabinet-morel-2026-09.csv',
  }),
];

function renderHistory(open = true) {
  const onClose = vi.fn();
  const view = render(
    <NextIntlClientProvider locale="fr" messages={fr}>
      <ExportHistoryModal open={open} onClose={onClose} />
    </NextIntlClientProvider>,
  );
  const rerender = (nextOpen: boolean) => view.rerender(
    <NextIntlClientProvider locale="fr" messages={fr}>
      <ExportHistoryModal open={nextOpen} onClose={onClose} />
    </NextIntlClientProvider>,
  );
  return { ...view, onClose, rerender };
}

const bodyRows = () => within(screen.getByRole('table')).getAllByRole('row').slice(1);
const firstCells = () => bodyRows().map((r) => within(r).getAllByRole('cell')[0].textContent);
const text = (el: HTMLElement) => (el.textContent ?? '').replace(/[  ]/g, ' ');

describe('ExportHistoryModal', () => {
  beforeEach(() => {
    useToastStore.setState({ toasts: [] });
    mockListExports.mockResolvedValue(HISTORY);
  });
  afterEach(() => vi.clearAllMocks());

  it('loads the history only when opened, again at each opening', async () => {
    const { rerender } = renderHistory(false);
    expect(mockListExports).not.toHaveBeenCalled();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();

    rerender(true);
    await waitFor(() => expect(bodyRows()).toHaveLength(3));
    expect(mockListExports).toHaveBeenCalledTimes(1);

    rerender(false);
    rerender(true);
    await waitFor(() => expect(mockListExports).toHaveBeenCalledTimes(2));
  });

  it('renders the table standard with the mock-up columns', async () => {
    renderHistory();
    const dialog = screen.getByRole('dialog', { name: 'Tous les exports' });
    expect(text(dialog)).toContain('Chaque export reste retéléchargeable à l’identique.');
    const table = within(dialog).getByRole('table');
    expect(table).toHaveClass('cm-table');
    expect(table.parentElement).toHaveClass('overflow-x-auto', 'tw');
    expect(table.querySelector('caption.sr-only')).toHaveTextContent('Historique des exports');
    expect(table.querySelectorAll('.th-sort')).toHaveLength(3);

    await waitFor(() => expect(bodyRows()).toHaveLength(3));
    const [nov, oct, sep] = bodyRows().map((r) => within(r).getAllByRole('cell').map((c) => text(c)));
    expect(nov.slice(0, 4)).toEqual(['04/11/2026 09:12', 'BasiCompta.xlsx', 'Recettes et dépensesToutes les campagnes', '38']);
    expect(oct.slice(1, 4)).toEqual(['BasiCompta.zip', 'Recettes et dépensesToutes les campagnes', '1 052']);
    expect(sep.slice(1, 4)).toEqual(['Cabinet Morel.csv', 'Dépenses (paiements)Classe verte 2026', '21']);
  });

  it('sorts the whole list: date (default, newest first), format, operations', async () => {
    renderHistory();
    await waitFor(() => expect(bodyRows()).toHaveLength(3));
    expect(firstCells()).toEqual(['04/11/2026 09:12', '01/10/2026 10:05', '15/09/2026 18:40']);
    const header = (name: RegExp) => screen.getByRole('button', { name });

    fireEvent.click(header(/Trier par Date/));
    expect(firstCells()).toEqual(['15/09/2026 18:40', '01/10/2026 10:05', '04/11/2026 09:12']);

    fireEvent.click(header(/Trier par Format/));
    expect(firstCells()).toEqual(['04/11/2026 09:12', '01/10/2026 10:05', '15/09/2026 18:40']);
    fireEvent.click(header(/Trier par Format/));
    expect(firstCells()[0]).toBe('15/09/2026 18:40');

    fireEvent.click(header(/Trier par Opérations/));
    expect(firstCells()).toEqual(['01/10/2026 10:05', '04/11/2026 09:12', '15/09/2026 18:40']);
    expect(screen.getByRole('columnheader', { name: /Opérations/ })).toHaveAttribute('aria-sort', 'descending');
  });

  it('re-downloads an export byte for byte under its name', async () => {
    const file = { blob: new Blob(['x']), fileName: 'basicompta-2026-10.zip' };
    mockDownload.mockResolvedValue(file);
    renderHistory();
    await waitFor(() => expect(bodyRows()).toHaveLength(3));

    fireEvent.click(screen.getByRole('button', { name: 'Retélécharger l’export du 01/10/2026' }));

    await waitFor(() => expect(mockSave).toHaveBeenCalledWith(file));
    expect(mockDownload).toHaveBeenCalledWith('oct', 'basicompta-2026-10.zip');
  });

  it('toasts a failed re-download', async () => {
    mockDownload.mockRejectedValue(new Error('network'));
    renderHistory();
    await waitFor(() => expect(bodyRows()).toHaveLength(3));
    fireEvent.click(screen.getByRole('button', { name: 'Retélécharger l’export du 04/11/2026' }));
    await waitFor(() => expect(useToastStore.getState().toasts.at(-1)).toMatchObject({
      type: 'error', messageKey: 'accountingExportErrors.download',
    }));
  });

  it('shows an empty state and an error state with retry', async () => {
    mockListExports.mockResolvedValueOnce([]);
    const { unmount } = renderHistory();
    expect(await screen.findByText('Aucun export pour l’instant.')).toBeInTheDocument();
    unmount();

    mockListExports.mockRejectedValueOnce(new Error('down'));
    renderHistory();
    fireEvent.click(await screen.findByRole('button', { name: 'Réessayer' }));
    await waitFor(() => expect(bodyRows()).toHaveLength(3));
  });

  it('closes on Escape and on ×', async () => {
    const { onClose } = renderHistory();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
    fireEvent.click(screen.getByRole('button', { name: 'Fermer' }));
    expect(onClose).toHaveBeenCalledTimes(2);
  });
});
