import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { configure, fireEvent, render, screen, waitFor, within } from '@testing-library/react';

// The preview is debounced (300 ms): leave room for it on a loaded CI machine.
configure({ asyncUtilTimeout: 3000 });
import { NextIntlClientProvider } from 'next-intl';
import { AxiosError, type AxiosResponse } from 'axios';
import { ExportModal, type ExportModalProps } from '../ExportModal';
import { readDuplicateWarningDismissed } from '@/lib/accountingPreferences';
import { useToastStore } from '@/stores/toastStore';
import type { AccountingExportRequest, AccountingSummaryDto, ExportProfileDto } from '@/types/accounting';
import fr from '../../../../messages/fr.json';

// Real French messages: the labels below are the mock-up wording.

const { mockPreview, mockCreateExport, mockSave, mockEntries, mockGetCampaigns } = vi.hoisted(() => ({
  mockPreview: vi.fn(),
  mockCreateExport: vi.fn(),
  mockSave: vi.fn(),
  mockEntries: vi.fn(),
  mockGetCampaigns: vi.fn(),
}));
vi.mock('@/lib/api/accounting', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/accounting')>()),
  previewExport: mockPreview,
  createExport: mockCreateExport,
  saveDownloadedFile: mockSave,
  getAccountingEntries: mockEntries,
}));
vi.mock('@/lib/api/campaign', () => ({ getCampaigns: mockGetCampaigns, deleteCampaign: vi.fn() }));

const ASSOCIATION = 'asso-1';
const TODAY = '2026-11-29';

const MOREL: ExportProfileDto = {
  id: 'p-morel',
  name: 'Cabinet Morel',
  fileType: 'CSV',
  separator: ';',
  columns: [{ field: 'date', header: 'Date' }, { field: 'code', header: 'Compte' }],
  createdAt: '2026-11-01T10:00:00Z',
  updatedAt: '2026-11-01T10:00:00Z',
  version: 0,
};

const SUMMARY: AccountingSummaryDto = {
  newCount: 3,
  newIn: 2,
  newOut: 1,
  lastBaselineExport: { id: 'x1', createdAt: '2026-11-04T08:12:00Z', operationCount: 38, formatName: 'BasiCompta', fileName: 'basicompta-2026-11-04.xlsx' },
  hasExports: true,
  totalCount: 40,
  firstOperationDate: '2026-01-05',
  firstOperationDateByCampaign: {},
  basicomptaRowsPerFile: 898,
};

function props(over: Partial<ExportModalProps> = {}): ExportModalProps {
  return {
    open: true,
    preset: null,
    summary: SUMMARY,
    profiles: [MOREL],
    associationId: ASSOCIATION,
    defaultFormatKey: 'basicompta',
    onProfilesChanged: vi.fn(),
    onDefaultFormatReload: vi.fn(),
    loadFailed: false,
    onRetryLoad: vi.fn(),
    onExported: vi.fn(),
    onClose: vi.fn(),
    today: TODAY,
    ...over,
  };
}

function renderModal(over: Partial<ExportModalProps> = {}) {
  const p = props(over);
  const view = render(
    <NextIntlClientProvider locale="fr" messages={fr}>
      <ExportModal {...p} />
    </NextIntlClientProvider>,
  );
  const rerender = (next: Partial<ExportModalProps>) => view.rerender(
    <NextIntlClientProvider locale="fr" messages={fr}>
      <ExportModal {...p} {...next} />
    </NextIntlClientProvider>,
  );
  return { ...view, props: p, rerender };
}

const dialog = () => screen.getByRole('dialog', { name: 'Exporter mes opérations' });
const exportButton = () => within(dialog()).getByRole('button', { name: /^⬇ Exporter/ });
const periodSelect = () => within(dialog()).getByRole('combobox', { name: /Période/ }) as HTMLSelectElement;
const campaignSelect = () => within(dialog()).getByRole('combobox', { name: 'Campagne' }) as HTMLSelectElement;
const lastPreview = (): AccountingExportRequest => mockPreview.mock.calls.at(-1)?.[0];
const text = (el: HTMLElement) => (el.textContent ?? '').replace(/[  ]/g, ' ');
const counted = (label: string) => waitFor(() => expect(exportButton()).toHaveTextContent(label));
const problem = (status: number, code?: string) =>
  new AxiosError('x', 'ERR', undefined, undefined, {
    status, data: code ? { code } : {}, headers: {}, statusText: '', config: {},
  } as AxiosResponse);

describe('ExportModal', () => {
  beforeEach(() => {
    window.localStorage.clear();
    useToastStore.setState({ toasts: [] });
    mockPreview.mockResolvedValue({ count: 3, fileCount: 1 });
    mockGetCampaigns.mockResolvedValue([{ id: 'c1', name: 'Classe verte 2026' }, { id: 'c2', name: 'Bibliothèque' }]);
    mockEntries.mockResolvedValue({ items: [], total: 0, counts: { ALL: 0, IN: 0, OUT: 0 } });
  });
  afterEach(() => vi.clearAllMocks());

  it('renders nothing when closed', () => {
    renderModal({ open: false });
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mockPreview).not.toHaveBeenCalled();
  });

  it('opens on since the last export, both, every campaign, the default format, as a reference export', async () => {
    renderModal();
    await counted('⬇ Exporter 3 opérations');

    expect(periodSelect().value).toBe('SINCE');
    expect(within(periodSelect()).getByRole('option', { name: 'Depuis votre dernier export (04/11/2026)' })).toBeInTheDocument();
    expect(within(dialog()).getByRole('button', { name: 'Les deux' })).toHaveAttribute('aria-pressed', 'true');
    expect(within(dialog()).getByRole('radio', { name: /BasiCompta/ })).toBeChecked();
    expect(lastPreview()).toEqual({
      format: 'basicompta', type: 'BOTH', campaignId: null, period: 'SINCE', from: null, to: null, withProofs: false, baseline: true,
    });
    expect(text(dialog())).toContain('3opérations à exporter');
  });

  it('labels the periods with the real previous month and the current year', () => {
    renderModal();
    const options = within(periodSelect()).getAllByRole('option').map((o) => o.textContent);
    expect(options).toEqual([
      'Depuis votre dernier export (04/11/2026)',
      'Mois dernier (octobre 2026)',
      'Année 2026',
      'Depuis le début',
      'Dates personnalisées…',
    ]);
  });

  it('shows the « since » tooltip with its scoped class only for that period', () => {
    renderModal();
    const tip = within(dialog()).getByRole('img');
    expect(tip).toHaveClass('tip', 'acx-tip');
    expect(tip.getAttribute('data-tip')).toMatch(/^Toutes les opérations jamais exportées/);
    fireEvent.change(periodSelect(), { target: { value: 'ALL' } });
    expect(within(dialog()).queryByRole('img')).not.toBeInTheDocument();
  });

  describe('baseline', () => {
    it.each([
      ['receipts only', () => fireEvent.click(within(dialog()).getByRole('button', { name: 'Recettes' }))],
      ['expenses only', () => fireEvent.click(within(dialog()).getByRole('button', { name: 'Dépenses' }))],
      ['one campaign', async () => {
        await within(campaignSelect()).findByRole('option', { name: 'Classe verte 2026' });
        fireEvent.change(campaignSelect(), { target: { value: 'c1' } });
      }],
      ['another period', () => fireEvent.change(periodSelect(), { target: { value: 'YEAR' } })],
      ['another format than the default', () => fireEvent.click(within(dialog()).getByRole('radio', { name: /Cabinet Morel/ }))],
    ])('is false with %s', async (_, change) => {
      renderModal();
      await counted('⬇ Exporter 3 opérations');
      await change();
      await waitFor(() => expect(lastPreview().baseline).toBe(false));
    });

    it('is true for a custom format when it is the default', async () => {
      renderModal({ defaultFormatKey: 'p:p-morel' });
      await counted('⬇ Exporter 3 opérations');
      expect(lastPreview()).toMatchObject({ format: 'p-morel', baseline: true });
    });

    it('is always true before the first export (the server forces it), without the « since » option', async () => {
      renderModal({ summary: { ...SUMMARY, hasExports: false, lastBaselineExport: null } });
      await counted('⬇ Exporter 3 opérations');
      expect(periodSelect().value).toBe('ALL');
      expect(within(periodSelect()).queryByRole('option', { name: /Depuis votre dernier export/ })).not.toBeInTheDocument();
      fireEvent.click(within(dialog()).getByRole('button', { name: 'Dépenses' }));
      await waitFor(() => expect(lastPreview()).toMatchObject({ type: 'OUT', period: 'ALL', baseline: true }));
    });

    it('sends the same baseline to the export', async () => {
      mockCreateExport.mockResolvedValue({ blob: new Blob(['x']), fileName: 'f.xlsx', exportId: 'e', operationCount: 3 });
      renderModal();
      fireEvent.click(within(dialog()).getByRole('button', { name: 'Recettes' }));
      await waitFor(() => expect(lastPreview().type).toBe('IN'));
      await counted('⬇ Exporter 3 opérations');
      fireEvent.click(exportButton());
      await waitFor(() => expect(mockCreateExport).toHaveBeenCalled());
      expect(mockCreateExport.mock.calls[0][0]).toMatchObject({ type: 'IN', period: 'SINCE', baseline: false });
    });
  });

  it('opens with a preset (EXP-12: one campaign, expenses, since the beginning)', async () => {
    renderModal({ preset: { campaignId: 'c1', type: 'OUT', period: 'ALL' } });
    await counted('⬇ Exporter 3 opérations');
    expect(within(dialog()).getByRole('button', { name: 'Dépenses' })).toHaveAttribute('aria-pressed', 'true');
    expect(periodSelect().value).toBe('ALL');
    await within(campaignSelect()).findByRole('option', { name: 'Classe verte 2026' });
    expect(campaignSelect().value).toBe('c1');
    expect(lastPreview()).toMatchObject({ campaignId: 'c1', type: 'OUT', period: 'ALL', baseline: false });
    expect(screen.queryByTestId('duplicates-warning')).not.toBeInTheDocument();
  });

  it('waits for the summary and the formats when opened before they load, then applies the preset', async () => {
    const { rerender } = renderModal({ summary: null, defaultFormatKey: null, preset: { formatKey: 'p:p-morel' } });
    expect(screen.getByTestId('export-modal-loading')).toBeInTheDocument();
    expect(exportButton()).toBeDisabled();
    expect(mockPreview).not.toHaveBeenCalled();

    rerender({ summary: SUMMARY, defaultFormatKey: 'basicompta', preset: { formatKey: 'p:p-morel' } });

    await counted('⬇ Exporter 3 opérations');
    expect(within(dialog()).getByRole('radio', { name: /Cabinet Morel/ })).toBeChecked();
  });

  it('shows an error with « Réessayer » instead of the skeleton when its data failed to load, then recovers', async () => {
    const onRetryLoad = vi.fn();
    const { rerender } = renderModal({ summary: null, defaultFormatKey: null, loadFailed: true, onRetryLoad });

    const error = within(dialog()).getByRole('alert');
    expect(error).toHaveClass('cm-table-error');
    expect(error).toHaveTextContent(fr.common.errors.serverError);
    expect(screen.queryByTestId('export-modal-loading')).not.toBeInTheDocument();
    expect(exportButton()).toBeDisabled();
    expect(mockPreview).not.toHaveBeenCalled();

    fireEvent.click(within(error).getByRole('button', { name: 'Réessayer' }));
    expect(onRetryLoad).toHaveBeenCalledTimes(1);

    // Retrying: back to the skeleton, then the window once everything is there.
    rerender({ summary: null, defaultFormatKey: null, loadFailed: false, onRetryLoad });
    expect(screen.getByTestId('export-modal-loading')).toBeInTheDocument();
    rerender({ summary: SUMMARY, defaultFormatKey: 'basicompta', loadFailed: false, onRetryLoad });
    await counted('⬇ Exporter 3 opérations');
    expect(screen.queryByTestId('export-modal-error')).not.toBeInTheDocument();
  });

  describe('custom period', () => {
    it('defaults to the 1st of M-2 → today and sends the days', async () => {
      renderModal();
      fireEvent.change(periodSelect(), { target: { value: 'CUSTOM' } });
      expect(within(dialog()).getByLabelText('Premier jour')).toHaveValue('2026-09-01');
      expect(within(dialog()).getByLabelText('Dernier jour')).toHaveValue(TODAY);
      await waitFor(() => expect(lastPreview()).toMatchObject({ period: 'CUSTOM', from: '2026-09-01', to: TODAY }));
    });

    it('refuses inverted or missing days before asking the server', async () => {
      renderModal();
      await counted('⬇ Exporter 3 opérations');
      fireEvent.change(periodSelect(), { target: { value: 'CUSTOM' } });
      fireEvent.change(within(dialog()).getByLabelText('Premier jour'), { target: { value: '2026-12-01' } });

      expect(within(dialog()).getByRole('alert')).toHaveTextContent('Le premier jour doit précéder le dernier jour de la période.');
      expect(exportButton()).toBeDisabled();
      fireEvent.change(within(dialog()).getByLabelText('Premier jour'), { target: { value: '' } });
      expect(within(dialog()).getByRole('alert')).toHaveTextContent('Choisissez le premier et le dernier jour de la période.');
      await new Promise((r) => setTimeout(r, 400));
      expect(mockPreview.mock.calls.every(([request]) => request.period !== 'CUSTOM' || request.from === '2026-09-01')).toBe(true);
    });
  });

  it('explains a 422 of the preview and disables the export', async () => {
    mockPreview.mockRejectedValue(problem(422, 'EXPORT_PROOFS_TOO_LARGE'));
    renderModal();
    await waitFor(() => expect(within(dialog()).getByRole('alert')).toHaveTextContent(
      'Les justificatifs sont trop lourds pour un seul export',
    ));
    expect(exportButton()).toBeDisabled();
    expect(exportButton()).toHaveTextContent('⬇ Exporter');

    mockPreview.mockResolvedValue({ count: 3, fileCount: 1 });
    fireEvent.click(within(dialog()).getByRole('button', { name: 'Réessayer' }));
    await counted('⬇ Exporter 3 opérations');
    expect(within(dialog()).queryByRole('alert')).not.toBeInTheDocument();
  });

  it('keeps the last count shown (busy) while newer settings load, the export disabled until they are answered', async () => {
    renderModal();
    await counted('⬇ Exporter 3 opérations');
    const counter = dialog().querySelector('.acx-count') as HTMLElement;

    mockPreview.mockResolvedValue({ count: 2, fileCount: 1 });
    fireEvent.click(within(dialog()).getByRole('button', { name: 'Recettes' }));

    // During the 300 ms debounce: previous value, no « … ».
    expect(counter).toHaveAttribute('aria-busy', 'true');
    expect(text(counter)).toContain('3opérations à exporter');
    expect(text(counter)).not.toContain('…');
    expect(exportButton()).toBeDisabled();

    await counted('⬇ Exporter 2 opérations');
    expect(counter).toHaveAttribute('aria-busy', 'false');
    expect(text(counter)).toContain('2opérations à exporter');
  });

  it('shows a generic message when the preview fails for another reason', async () => {
    mockPreview.mockRejectedValue(problem(500));
    renderModal();
    await waitFor(() => expect(within(dialog()).getByRole('alert')).toHaveTextContent('Impossible de compter les opérations.'));
  });

  it('says there is nothing to export and disables the button', async () => {
    mockPreview.mockResolvedValue({ count: 0, fileCount: 0 });
    renderModal();
    await waitFor(() => expect(text(dialog())).toContain('Rien à exporter avec ces réglages : tout a déjà été exporté.'));
    expect(exportButton()).toBeDisabled();
    expect(screen.queryByTestId('duplicates-warning')).not.toBeInTheDocument();
  });

  it('warns about the BasiCompta split from the server file count and labels the button (.zip)', async () => {
    mockPreview.mockResolvedValue({ count: 1000, fileCount: 2 });
    renderModal();
    await counted('⬇ Exporter 1 000 opérations (.zip)');
    expect(text(dialog())).toContain('BasiCompta accepte 900 lignes par import : vous recevrez 2 fichiers dans un .zip');
  });

  it('labels the button (.zip) with the proofs', async () => {
    renderModal();
    await counted('⬇ Exporter 3 opérations');
    fireEvent.click(within(dialog()).getByRole('checkbox', { name: /Joindre les justificatifs/ }));
    await waitFor(() => expect(lastPreview().withProofs).toBe(true));
    await counted('⬇ Exporter 3 opérations (.zip)');
  });

  it('remembers « Ne plus afficher » of the duplicates warning per association', async () => {
    const { unmount } = renderModal();
    await counted('⬇ Exporter 3 opérations');
    expect(screen.getByTestId('duplicates-warning')).toBeInTheDocument();
    fireEvent.click(within(dialog()).getByRole('button', { name: 'Ne plus afficher' }));
    expect(screen.queryByTestId('duplicates-warning')).not.toBeInTheDocument();
    expect(readDuplicateWarningDismissed(ASSOCIATION)).toBe(true);
    unmount();

    renderModal();
    await counted('⬇ Exporter 3 opérations');
    expect(screen.queryByTestId('duplicates-warning')).not.toBeInTheDocument();
  });

  it('exports, then reports the format and closes', async () => {
    mockCreateExport.mockResolvedValue({ blob: new Blob(['x']), fileName: 'f.csv', exportId: 'e', operationCount: 3 });
    const { props: p } = renderModal();
    fireEvent.click(within(dialog()).getByRole('radio', { name: /Cabinet Morel/ }));
    await waitFor(() => expect(lastPreview().format).toBe('p-morel'));
    await counted('⬇ Exporter 3 opérations');

    fireEvent.click(exportButton());

    await waitFor(() => expect(p.onClose).toHaveBeenCalled());
    expect(p.onExported).toHaveBeenCalledWith('p:p-morel');
    expect(mockSave).toHaveBeenCalled();
    expect(useToastStore.getState().toasts.at(-1)).toMatchObject({
      type: 'success', messageKey: 'accountingExportReady', values: { count: 3 },
    });
  });

  it('closes on Escape, but Escape in its format editor only closes the editor', async () => {
    const { props: p } = renderModal();
    fireEvent.click(within(dialog()).getByRole('button', { name: '＋ Créer mon format' }));
    expect(await screen.findByRole('dialog', { name: 'Créer mon format' })).toBeInTheDocument();

    fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Créer mon format' })).not.toBeInTheDocument());
    expect(p.onClose).not.toHaveBeenCalled();

    fireEvent.keyDown(document.body, { key: 'Escape' });
    expect(p.onClose).toHaveBeenCalled();
  });

  it('opens the editor on a custom format with « Modifier »', async () => {
    renderModal();
    fireEvent.click(within(dialog()).getByRole('button', { name: 'Modifier le format « Cabinet Morel »' }));
    expect(await screen.findByRole('dialog', { name: /Cabinet Morel/ })).toBeInTheDocument();
  });
});
