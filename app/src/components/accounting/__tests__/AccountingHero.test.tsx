import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { AxiosError, type AxiosResponse } from 'axios';
import { AccountingHero, type AccountingHeroProps } from '../AccountingHero';
import type { AccountingResource } from '@/hooks/accounting/useAccountingResource';
import { useToastStore } from '@/stores/toastStore';
import type { AccountingSummaryDto, ExportProfileDto } from '@/types/accounting';
import fr from '../../../../messages/fr.json';

// Real French messages: the labels below are the mock-up wording.

const { mockCreateExport, mockDownload, mockSave, mockEntries } = vi.hoisted(() => ({
  mockCreateExport: vi.fn(),
  mockDownload: vi.fn(),
  mockSave: vi.fn(),
  mockEntries: vi.fn(),
}));
vi.mock('@/lib/api/accounting', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/accounting')>()),
  createExport: mockCreateExport,
  downloadExportFile: mockDownload,
  saveDownloadedFile: mockSave,
  getAccountingEntries: mockEntries,
}));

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

function resource<T>(data: T | null, over: Partial<AccountingResource<T>> = {}): AccountingResource<T> {
  return { data, isLoading: false, error: null, refetch: vi.fn().mockResolvedValue(undefined), ...over };
}

function renderHero(over: Partial<AccountingHeroProps> = {}) {
  const props: AccountingHeroProps = {
    summary: resource(SUMMARY),
    profiles: resource<ExportProfileDto[]>([MOREL]),
    associationId: 'asso-1',
    associationFailed: false,
    defaultFormatKey: 'basicompta',
    onDefaultFormatChange: vi.fn(),
    onDefaultFormatReload: vi.fn(),
    onOpenExport: vi.fn(),
    onOpenHistory: vi.fn(),
    onExported: vi.fn(),
    onRetry: vi.fn(),
    ...over,
  };
  const view = render(
    <NextIntlClientProvider locale="fr" messages={fr}>
      <AccountingHero {...props} />
    </NextIntlClientProvider>,
  );
  return { ...view, props };
}

const exported = (count = 3) => ({
  blob: new Blob(['x']), fileName: 'basicompta-2026-11.xlsx', exportId: 'e1', operationCount: count,
});
const lastToast = () => useToastStore.getState().toasts.at(-1);
const hero = () => screen.getByTestId('accounting-hero');
const text = (el: HTMLElement) => (el.textContent ?? '').replace(/[  ]/g, ' ');

describe('AccountingHero', () => {
  beforeEach(() => {
    useToastStore.setState({ toasts: [] });
    mockEntries.mockResolvedValue({ items: [], total: 0, counts: { ALL: 0, IN: 0, OUT: 0 } });
  });
  afterEach(() => vi.clearAllMocks());

  describe('states', () => {
    it('shows a skeleton while the summary or the default format load', () => {
      renderHero({ summary: resource<AccountingSummaryDto>(null, { isLoading: true }) });
      expect(screen.getByTestId('accounting-hero-loading')).toBeInTheDocument();
    });

    it('waits for the default format: never shows « Exporter pour BasiCompta » for an unresolved custom default', () => {
      renderHero({ defaultFormatKey: null });
      expect(screen.getByTestId('accounting-hero-loading')).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: /Exporter pour/ })).not.toBeInTheDocument();
    });

    it('offers to retry on error', () => {
      const { props } = renderHero({ summary: resource<AccountingSummaryDto>(null, { error: 'common.errors.serverError' }) });
      expect(screen.getByRole('heading', { name: 'Impossible de charger vos opérations' })).toBeInTheDocument();
      fireEvent.click(screen.getByRole('button', { name: 'Réessayer' }));
      expect(props.onRetry).toHaveBeenCalled();
    });

    it('shows the error state when the formats or the association fail', () => {
      renderHero({ associationFailed: true });
      expect(hero()).toHaveAttribute('data-state', 'error');
    });

    it('says there is nothing to export without any operation', () => {
      renderHero({ summary: resource({ ...SUMMARY, totalCount: 0, hasExports: false }) });
      expect(screen.getByRole('heading', { name: 'Rien à exporter pour l’instant' })).toBeInTheDocument();
    });

    it('is up to date when nothing is new, with the last export and the other exports', () => {
      const { props } = renderHero({ summary: resource({ ...SUMMARY, newCount: 0, newIn: 0, newOut: 0 }) });
      expect(screen.getByRole('heading', { name: 'Tout est à jour' })).toBeInTheDocument();
      expect(text(hero())).toContain('Aucune nouvelle opération depuis votre export du 04/11/2026.');
      expect(text(hero())).toContain('Dernier export le 04/11/2026 · 38 opérations · BasiCompta');
      fireEvent.click(screen.getByRole('button', { name: 'Faire un autre export…' }));
      expect(props.onOpenExport).toHaveBeenCalledWith();
      fireEvent.click(screen.getByRole('button', { name: 'Tous les exports' }));
      expect(props.onOpenHistory).toHaveBeenCalled();
    });
  });

  describe('new operations', () => {
    it('shows the counters, the tooltip with its scoped class and the default format', () => {
      renderHero();
      const title = screen.getByRole('heading', { level: 2 });
      expect(text(title)).toContain('3 nouvelles opérations depuis votre dernier export');
      const tip = within(title).getByRole('img');
      expect(tip).toHaveClass('tip', 'acx-tip');
      expect(tip.getAttribute('data-tip')).toMatch(/^Toutes les opérations jamais exportées/);
      expect(text(hero())).toContain('2 dons · 1 paiement · toutes campagnes');
      expect(screen.getByRole('button', { name: '⬇ Exporter pour BasiCompta' })).toBeInTheDocument();
    });

    it('exports in one click: since the last export, both, every campaign, default format, reference export', async () => {
      mockCreateExport.mockResolvedValue(exported(3));
      const { props } = renderHero({ defaultFormatKey: 'p:p-morel' });

      fireEvent.click(screen.getByRole('button', { name: '⬇ Exporter pour Cabinet Morel' }));

      await waitFor(() => expect(props.onExported).toHaveBeenCalledWith('p:p-morel'));
      expect(mockCreateExport).toHaveBeenCalledWith({
        format: 'p-morel', type: 'BOTH', campaignId: null, period: 'SINCE', from: null, to: null, withProofs: false, baseline: true,
      });
      expect(mockSave).toHaveBeenCalledWith(exported(3));
      expect(lastToast()).toMatchObject({ type: 'success', messageKey: 'accountingExportReady', values: { count: 3 } });
    });

    it('toasts a warning for a BasiCompta export split into a .zip, with the server rows per file', async () => {
      mockCreateExport.mockResolvedValue({ ...exported(1797), fileName: 'basicompta-2026-11.zip' });
      renderHero({ summary: resource({ ...SUMMARY, newCount: 1797 }) });

      expect(text(hero())).toContain('BasiCompta accepte 900 lignes par import : vous recevrez 3 fichiers dans un .zip');
      fireEvent.click(screen.getByRole('button', { name: '⬇ Exporter pour BasiCompta' }));

      await waitFor(() => expect(lastToast()).toMatchObject({
        type: 'warning', messageKey: 'accountingExportReadyZip', values: { parts: 3 },
      }));
    });

    it('shows no split alert for a custom default format', () => {
      renderHero({ summary: resource({ ...SUMMARY, newCount: 1797 }), defaultFormatKey: 'p:p-morel' });
      expect(text(hero())).not.toContain('BasiCompta accepte');
    });

    it('toasts the mapped refusal of an export', async () => {
      const response = { status: 422, data: { code: 'EXPORT_BASELINE_NOT_ALLOWED' }, headers: {}, statusText: '', config: {} };
      mockCreateExport.mockRejectedValue(new AxiosError('x', 'ERR', undefined, undefined, response as AxiosResponse));
      const { props } = renderHero();

      fireEvent.click(screen.getByRole('button', { name: '⬇ Exporter pour BasiCompta' }));

      await waitFor(() => expect(lastToast()).toMatchObject({
        type: 'error', messageKey: 'accountingExportErrors.EXPORT_BASELINE_NOT_ALLOWED',
      }));
      expect(props.onExported).not.toHaveBeenCalled();
      expect(mockSave).not.toHaveBeenCalled();
    });

    it('keeps the one-click export disabled until the summary is reloaded after an export (no 422 on a double click)', async () => {
      mockCreateExport.mockResolvedValue(exported(3));
      const { props, rerender } = renderHero();
      const button = () => screen.getByRole('button', { name: '⬇ Exporter pour BasiCompta' });

      fireEvent.click(button());
      await waitFor(() => expect(props.onExported).toHaveBeenCalled());
      // The page reloads the summary: the stale counters must not allow a second export.
      rerender(
        <NextIntlClientProvider locale="fr" messages={fr}>
          <AccountingHero {...props} summary={resource(SUMMARY, { isLoading: true })} />
        </NextIntlClientProvider>,
      );
      expect(button()).toBeDisabled();
      fireEvent.click(button());
      expect(mockCreateExport).toHaveBeenCalledTimes(1);

      rerender(
        <NextIntlClientProvider locale="fr" messages={fr}>
          <AccountingHero {...props} summary={resource({ ...SUMMARY, newCount: 2 })} />
        </NextIntlClientProvider>,
      );
      expect(button()).toBeEnabled();
    });

    it('announces the headline in a status region that does not contain the formats menu', () => {
      renderHero();
      expect(screen.getByRole('status')).toHaveTextContent('3 nouvelles opérations depuis votre dernier export');
      expect(hero()).not.toHaveAttribute('aria-live');
      fireEvent.click(screen.getByRole('button', { name: 'Changer de format d’export' }));
      expect(screen.getByRole('menu').closest('[aria-live], [role="status"]')).toBeNull();
    });

    it('re-downloads the last reference export', async () => {
      mockDownload.mockResolvedValue({ blob: new Blob(['x']), fileName: 'basicompta-2026-11.xlsx' });
      renderHero();
      fireEvent.click(screen.getByRole('button', { name: 'Retélécharger' }));
      await waitFor(() => expect(mockSave).toHaveBeenCalled());
      // The summary's file name, used when the response carries no Content-Disposition.
      expect(mockDownload).toHaveBeenCalledWith('x1', 'basicompta-2026-11-04.xlsx');
    });
  });

  describe('format menu', () => {
    const toggle = () => screen.getByRole('button', { name: 'Changer de format d’export' });

    it('lists the formats as radios, ✓ on the current one, and focuses it', () => {
      renderHero({ defaultFormatKey: 'p:p-morel' });
      fireEvent.click(toggle());

      const menu = screen.getByRole('menu');
      const radios = within(menu).getAllByRole('menuitemradio');
      expect(radios.map(text)).toEqual([
        expect.stringContaining('📘 BasiCompta'),
        expect.stringContaining('✓🛠️ Cabinet Morel2 colonnes · CSV ;'),
      ]);
      expect(radios[1]).toHaveAttribute('aria-checked', 'true');
      expect(radios[0]).toHaveAttribute('aria-checked', 'false');
      expect(radios[1]).toHaveFocus();
      expect(toggle()).toHaveAttribute('aria-expanded', 'true');
    });

    it('moves with the arrows and closes on Escape, focus back on ▾', () => {
      renderHero();
      fireEvent.click(toggle());
      const menu = screen.getByRole('menu');
      const items = Array.from(menu.querySelectorAll<HTMLElement>('[role^="menuitem"]'));
      expect(items).toHaveLength(3);
      expect(items[0]).toHaveFocus();

      fireEvent.keyDown(menu, { key: 'ArrowDown' });
      expect(items[1]).toHaveFocus();
      fireEvent.keyDown(menu, { key: 'ArrowDown' });
      expect(items[2]).toHaveFocus();
      fireEvent.keyDown(menu, { key: 'ArrowDown' });
      expect(items[0]).toHaveFocus();
      fireEvent.keyDown(menu, { key: 'ArrowUp' });
      expect(items[2]).toHaveFocus();
      fireEvent.keyDown(menu, { key: 'Home' });
      expect(items[0]).toHaveFocus();

      fireEvent.keyDown(menu, { key: 'Escape' });
      expect(screen.queryByRole('menuitemradio')).not.toBeInTheDocument();
      expect(toggle()).toHaveFocus();
    });

    it('closes on an outside click', () => {
      renderHero();
      fireEvent.click(toggle());
      expect(screen.getAllByRole('menuitemradio')).toHaveLength(2);
      act(() => { fireEvent.mouseDown(document.body); });
      expect(screen.queryByRole('menuitemradio')).not.toBeInTheDocument();
    });

    it('picking a format changes the default (not an export) and toasts it', () => {
      const { props } = renderHero();
      fireEvent.click(toggle());
      fireEvent.click(screen.getAllByRole('menuitemradio')[1]);

      expect(props.onDefaultFormatChange).toHaveBeenCalledWith('p:p-morel');
      expect(mockCreateExport).not.toHaveBeenCalled();
      expect(lastToast()).toMatchObject({ type: 'success', messageKey: 'accountingFormatChosen', values: { name: 'Cabinet Morel' } });
    });

    it('opens the export window from its last item', () => {
      const { props } = renderHero();
      fireEvent.click(toggle());
      fireEvent.click(screen.getByRole('menuitem', { name: /Choisir une campagne, une période ou un format…/ }));
      expect(props.onOpenExport).toHaveBeenCalledWith();
      expect(screen.queryByRole('menuitem')).not.toBeInTheDocument();
      // ▾ holds the focus, so the export window gives it back on close.
      expect(toggle()).toHaveFocus();
    });
  });

  describe('first export', () => {
    const FIRST = { ...SUMMARY, hasExports: false, lastBaselineExport: null, newCount: 40 };

    it('keeps the first export disabled while the summary reloads', () => {
      renderHero({ summary: resource(FIRST, { isLoading: true }) });
      fireEvent.click(screen.getByRole('button', { name: /J’importe dans BasiCompta/ }));
      expect(screen.getByRole('button', { name: '⬇ Exporter 40 opérations' })).toBeDisabled();
    });

    it('disables the export until a format is picked', () => {
      renderHero({ summary: resource(FIRST) });
      expect(screen.getByRole('heading', { name: 'Préparez votre premier export' })).toBeInTheDocument();
      expect(screen.getByRole('button', { name: '⬇ Exporter 40 opérations' })).toBeDisabled();
      expect(text(hero())).toContain('Choisissez d’abord une option ci-dessus');
      expect(text(hero())).toContain('40 opérations · recettes et dépenses · toutes les campagnes · depuis le début');
      expect(screen.queryByRole('button', { name: 'Modifier' })).not.toBeInTheDocument();
      expect(screen.queryByText(/Dernier export/)).not.toBeInTheDocument();
    });

    it('exports every operation in the picked format and remembers it as the default', async () => {
      mockCreateExport.mockResolvedValue(exported(40));
      const { props } = renderHero({ summary: resource(FIRST) });

      fireEvent.click(screen.getByRole('button', { name: /J’importe dans BasiCompta/ }));
      expect(text(hero())).toContain('Si vous importez aussi vos relevés bancaires dans BasiCompta');
      fireEvent.click(screen.getByRole('button', { name: '⬇ Exporter 40 opérations' }));

      await waitFor(() => expect(props.onExported).toHaveBeenCalledWith('basicompta'));
      expect(mockCreateExport).toHaveBeenCalledWith({
        format: 'basicompta', type: 'BOTH', campaignId: null, period: 'ALL', from: null, to: null, withProofs: false, baseline: true,
      });
      expect(lastToast()).toMatchObject({ type: 'success', messageKey: 'accountingExportReadyFirst', values: { count: 40 } });
    });

    it('« Modifier » opens the export window preset on since the beginning and the picked format', () => {
      const { props } = renderHero({ summary: resource(FIRST) });
      fireEvent.click(screen.getByRole('button', { name: /J’importe dans BasiCompta/ }));
      fireEvent.click(screen.getByRole('button', { name: 'Modifier' }));
      expect(props.onOpenExport).toHaveBeenCalledWith({ period: 'ALL', formatKey: 'basicompta' });
    });

    it('« Je choisis mes colonnes » opens the format editor', async () => {
      renderHero({ summary: resource(FIRST) });
      fireEvent.click(screen.getByRole('button', { name: /Je choisis mes colonnes/ }));
      expect(await screen.findByRole('dialog', { name: 'Créer mon format' })).toBeInTheDocument();
    });
  });
});
