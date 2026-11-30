import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { AxiosError, type AxiosResponse } from 'axios';
import {
  PaymentProofModal, proofFileErrorKey, type PaymentProofDraft, type PaymentProofTarget,
} from '../PaymentProofModal';
import { useToastStore } from '@/stores/toastStore';
import { PROOF_MAX_FILE_BYTES, PayoutProofErrorCode, type PayoutProofDto } from '@/types/payment';
import fr from '../../../../messages/fr.json';

// Real messages, no next-intl mock: the labels below are the mock-up wording.

const { mockSave, mockDownload, mockSaveFile } = vi.hoisted(() => ({
  mockSave: vi.fn(),
  mockDownload: vi.fn(),
  mockSaveFile: vi.fn(),
}));
vi.mock('@/lib/api/payment', () => ({ savePaymentProof: mockSave, downloadPaymentProof: mockDownload }));
// Real `problemCodeOf`: the dialog branches on the `code` of a 422.
vi.mock('@/lib/api/accounting', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/api/accounting')>()),
  saveDownloadedFile: mockSaveFile,
}));

const STORED: PayoutProofDto = { date: '2026-11-04', reference: 'FAC-2026-0187', fileName: 'facture.pdf', hasFile: true };

const target = (proof: PayoutProofDto | null = null): PaymentProofTarget => ({
  campaignId: 'c1',
  payoutId: 'p1',
  label: 'Location du car',
  payee: 'Autocars Martin',
  amount: '450,00 €',
  date: '05/11/2026',
  proof,
});

function renderModal(proof: PayoutProofDto | null = null) {
  const onClose = vi.fn();
  const onSaved = vi.fn();
  const result = render(
    <NextIntlClientProvider locale="fr" messages={fr}>
      <PaymentProofModal target={target(proof)} onClose={onClose} onSaved={onSaved} />
    </NextIntlClientProvider>,
  );
  return { ...result, onClose, onSaved };
}

/** A file of the given type and (declared) size. */
function fileOf(name: string, type: string, size = 1000): File {
  const file = new File(['x'], name, { type });
  Object.defineProperty(file, 'size', { value: size });
  return file;
}

const fileInput = () => screen.getByTestId('proof-file-input') as HTMLInputElement;
const pickFile = (file: File) => fireEvent.change(fileInput(), { target: { files: [file] } });
const save = () => fireEvent.click(screen.getByRole('button', { name: 'Enregistrer' }));
const httpError = (status: number, code?: string) =>
  new AxiosError('refused', 'ERR', undefined, undefined, { status, data: code ? { code } : {} } as AxiosResponse);

beforeEach(() => {
  mockSave.mockReset();
  mockDownload.mockReset();
  mockSaveFile.mockReset();
  useToastStore.setState({ toasts: [] });
});

describe('PaymentProofModal — content', () => {
  it('renders the context line, the optional fields and the upload zone of the mock-up', () => {
    renderModal();

    const dialog = screen.getByRole('dialog', { name: 'Justificatif' });
    expect(dialog).toHaveClass('mod', 'mod-sm');
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(dialog.parentElement).toHaveClass('ov', 'on');
    // Portalled: a `.card:hover` transform must not trap the fixed overlay inside the card.
    expect(dialog.parentElement?.parentElement).toBe(document.body);
    expect(screen.getByText('Location du car · Autocars Martin · 450,00 € · 05/11/2026')).toHaveClass('acx-modal-ctx');
    const reference = screen.getByLabelText(/Référence/);
    expect(reference).toHaveAttribute('placeholder', 'ex. FAC-2026-0187');
    expect(reference).toHaveAttribute('maxLength', '100');
    expect(screen.getByLabelText(/Date du justificatif/)).toHaveAttribute('type', 'date');
    expect(screen.getByLabelText(/Date du justificatif/)).toHaveFocus();
    expect(screen.getByTestId('proof-upload')).toHaveClass('upload');
    expect(screen.getByText('PDF, JPG ou PNG · 10 Mo max')).toBeInTheDocument();
    expect(fileInput()).toHaveAttribute('accept', 'application/pdf,image/jpeg,image/png');
    expect(screen.queryByTestId('proof-file-line')).toBeNull();
  });

  it('prefills date and reference from the stored proof and shows its file with « Voir »', async () => {
    mockDownload.mockResolvedValue({ blob: new Blob(['x']), fileName: 'facture.pdf' });
    renderModal(STORED);

    expect(screen.getByLabelText(/Date du justificatif/)).toHaveValue('2026-11-04');
    expect(screen.getByLabelText(/Référence/)).toHaveValue('FAC-2026-0187');
    expect(screen.getByTestId('proof-file-line').textContent).toContain('📎 facture.pdf');

    fireEvent.click(screen.getByRole('button', { name: 'Voir' }));
    await waitFor(() => expect(mockSaveFile).toHaveBeenCalledWith({ blob: expect.any(Blob), fileName: 'facture.pdf' }));
    expect(mockDownload).toHaveBeenCalledWith('c1', 'p1', 'facture.pdf');
  });

  it('explains a failed download', async () => {
    mockDownload.mockRejectedValue(httpError(404));
    renderModal(STORED);

    fireEvent.click(screen.getByRole('button', { name: 'Voir' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Impossible de télécharger le fichier.');
  });

  it('closes on Escape, on the backdrop, on × and on « Annuler »', () => {
    const { onClose } = renderModal();

    fireEvent.keyDown(document, { key: 'Escape' });
    fireEvent.click(screen.getByRole('dialog').parentElement!);
    fireEvent.click(screen.getByRole('button', { name: 'Fermer' }));
    fireEvent.click(screen.getByRole('button', { name: 'Annuler' }));
    fireEvent.click(screen.getByRole('dialog')); // inside the dialog: not a backdrop click

    expect(onClose).toHaveBeenCalledTimes(4);
  });

  it('keeps the focus inside the dialog', () => {
    renderModal();
    const save = screen.getByRole('button', { name: 'Enregistrer' });
    const close = screen.getByRole('button', { name: 'Fermer' });

    save.focus();
    fireEvent.keyDown(document, { key: 'Tab' });
    expect(close).toHaveFocus();
    fireEvent.keyDown(document, { key: 'Tab', shiftKey: true });
    expect(save).toHaveFocus();
  });
});

describe('PaymentProofModal — file', () => {
  it('validates the type and the size client-side (PDF / JPG / PNG, 10 MB)', () => {
    expect(proofFileErrorKey(fileOf('a.pdf', 'application/pdf'))).toBeNull();
    expect(proofFileErrorKey(fileOf('a.jpg', 'image/jpeg'))).toBeNull();
    expect(proofFileErrorKey(fileOf('a.png', 'image/png', PROOF_MAX_FILE_BYTES))).toBeNull();
    expect(proofFileErrorKey(fileOf('a.txt', 'text/plain'))).toBe('errors.fileType');
    expect(proofFileErrorKey(fileOf('a.pdf', 'application/pdf', PROOF_MAX_FILE_BYTES + 1))).toBe('errors.fileSize');
  });

  it('refuses a file of another type, and keeps nothing', () => {
    renderModal();

    pickFile(fileOf('notes.txt', 'text/plain'));

    expect(screen.getByRole('alert')).toHaveTextContent('Format non accepté : choisissez un PDF, un JPG ou un PNG.');
    expect(screen.queryByTestId('proof-file-line')).toBeNull();
  });

  it('refuses a file over 10 MB', () => {
    renderModal();

    pickFile(fileOf('scan.pdf', 'application/pdf', PROOF_MAX_FILE_BYTES + 1));

    expect(screen.getByRole('alert')).toHaveTextContent('Fichier trop lourd : 10 Mo maximum.');
    expect(screen.queryByTestId('proof-file-line')).toBeNull();
  });

  it('shows a picked file as « Prêt » in place of the stored one, and sends it', async () => {
    mockSave.mockResolvedValue({ id: 'p1', proof: STORED });
    renderModal(STORED);
    const scan = fileOf('scan.png', 'image/png');

    pickFile(scan);

    const line = screen.getByTestId('proof-file-line');
    expect(line.textContent).toContain('📎 scan.png');
    expect(screen.getByText('Prêt')).toHaveClass('chip', 'green');
    expect(screen.queryByRole('button', { name: 'Voir' })).toBeNull();
    save();
    await waitFor(() => expect(mockSave).toHaveBeenCalled());
    expect(mockSave.mock.calls[0][2].file).toBe(scan);
  });

  it('accepts a dropped file', () => {
    renderModal();
    const zone = screen.getByTestId('proof-upload');

    fireEvent.dragOver(zone);
    expect(zone).toHaveClass('dragover');
    fireEvent.drop(zone, { dataTransfer: { files: [fileOf('facture.pdf', 'application/pdf')] } });

    expect(zone).not.toHaveClass('dragover');
    expect(screen.getByTestId('proof-file-line').textContent).toContain('📎 facture.pdf');
  });
});

describe('PaymentProofModal — remove the file', () => {
  it('« Retirer le fichier » marks the stored file for removal, « Annuler le retrait » restores it, focus kept', () => {
    renderModal(STORED);

    fireEvent.click(screen.getByRole('button', { name: 'Retirer le fichier' }));

    expect(screen.getByRole('status')).toHaveTextContent('Le fichier « facture.pdf » sera retiré à l’enregistrement.');
    expect(screen.queryByRole('button', { name: 'Voir' })).toBeNull();
    const undo = screen.getByRole('button', { name: 'Annuler le retrait' });
    expect(undo).toHaveFocus();

    fireEvent.click(undo);

    expect(screen.getByTestId('proof-file-line').textContent).toContain('📎 facture.pdf');
    expect(screen.getByRole('button', { name: 'Retirer le fichier' })).toHaveFocus();
  });

  it('sends removeFile=true with the date and the reference when the stored file is removed', async () => {
    const saved = { id: 'p1', proof: { ...STORED, fileName: null, hasFile: false } };
    mockSave.mockResolvedValue(saved);
    const { onSaved } = renderModal(STORED);

    fireEvent.click(screen.getByRole('button', { name: 'Retirer le fichier' }));
    save();

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(saved));
    expect(mockSave).toHaveBeenCalledWith('c1', 'p1', {
      date: '2026-11-04', reference: 'FAC-2026-0187', file: null, removeFile: true,
    });
  });

  it('picking a new file cancels the removal: the file is sent, never with removeFile', async () => {
    mockSave.mockResolvedValue({ id: 'p1', proof: STORED });
    renderModal(STORED);
    const scan = fileOf('scan.png', 'image/png');

    fireEvent.click(screen.getByRole('button', { name: 'Retirer le fichier' }));
    pickFile(scan);
    save();

    await waitFor(() => expect(mockSave).toHaveBeenCalled());
    expect(mockSave.mock.calls[0][2]).toEqual({ date: '2026-11-04', reference: 'FAC-2026-0187', file: scan });
  });

  it('« Retirer » discards a chosen file before saving: the stored one shows again and is kept', async () => {
    mockSave.mockResolvedValue({ id: 'p1', proof: STORED });
    renderModal(STORED);
    pickFile(fileOf('scan.png', 'image/png'));

    fireEvent.click(screen.getByRole('button', { name: 'Retirer le fichier choisi scan.png' }));

    expect(screen.getByTestId('proof-file-line').textContent).toContain('📎 facture.pdf');
    expect(screen.getByRole('button', { name: 'Retirer le fichier' })).toHaveFocus();
    save();
    await waitFor(() => expect(mockSave).toHaveBeenCalled());
    expect(mockSave.mock.calls[0][2]).toEqual({ date: '2026-11-04', reference: 'FAC-2026-0187', file: null });
  });

  it('discarding a chosen file with nothing stored moves the focus to the upload zone', () => {
    renderModal();
    pickFile(fileOf('scan.png', 'image/png'));

    fireEvent.click(screen.getByRole('button', { name: 'Retirer le fichier choisi scan.png' }));

    expect(screen.queryByTestId('proof-file-line')).toBeNull();
    expect(screen.getByTestId('proof-upload')).toHaveFocus();
  });

  it('offers no removal when no file is stored', () => {
    renderModal({ ...STORED, fileName: null, hasFile: false });

    expect(screen.queryByRole('button', { name: 'Retirer le fichier' })).toBeNull();
  });
});

describe('PaymentProofModal — save', () => {
  it('sends no file when none is chosen: the stored one is kept by the server', async () => {
    const saved = { id: 'p1', proof: { ...STORED, reference: 'FAC-2' } };
    mockSave.mockResolvedValue(saved);
    const { onSaved, onClose } = renderModal(STORED);

    fireEvent.change(screen.getByLabelText(/Référence/), { target: { value: 'FAC-2' } });
    save();

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(saved));
    expect(mockSave).toHaveBeenCalledWith('c1', 'p1', { date: '2026-11-04', reference: 'FAC-2', file: null });
    expect(onClose).toHaveBeenCalled();
    expect(useToastStore.getState().toasts).toEqual([
      expect.objectContaining({ type: 'success', messageKey: 'proofSaved' }),
    ]);
  });

  it('sends everything empty when the fields are cleared and no file exists: the server deletes the proof', async () => {
    mockSave.mockResolvedValue({ id: 'p1', proof: null });
    const proofWithoutFile = { ...STORED, fileName: null, hasFile: false };
    const { onSaved } = renderModal(proofWithoutFile);

    fireEvent.change(screen.getByLabelText(/Date du justificatif/), { target: { value: '' } });
    fireEvent.change(screen.getByLabelText(/Référence/), { target: { value: '' } });
    save();

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith({ id: 'p1', proof: null }));
    expect(mockSave).toHaveBeenCalledWith('c1', 'p1', { date: '', reference: '', file: null });
  });

  it.each([
    [PayoutProofErrorCode.REFERENCE_TOO_LONG, 'Référence trop longue : 100 caractères maximum.'],
    [PayoutProofErrorCode.FILE_REJECTED, 'Fichier refusé : il doit être un PDF, un JPG ou un PNG valide de 10 Mo maximum.'],
    [PayoutProofErrorCode.REMOVE_AND_REPLACE_FILE, 'Retirez le fichier ou choisissez-en un nouveau, pas les deux.'],
  ])('explains a 422 %s with its own message', async (code, message) => {
    mockSave.mockRejectedValue(httpError(422, code));
    const { onSaved } = renderModal();

    save();

    expect(await screen.findByRole('alert')).toHaveTextContent(message);
    expect(onSaved).not.toHaveBeenCalled();
  });

  it.each([
    [422, 'Justificatif refusé'],
    [413, 'Fichier trop lourd : 10 Mo maximum.'],
    [400, 'Date illisible'],
    // No status rule any more (post-sprint Lot 5): an unexpected 409 is a generic failure.
    [409, 'Impossible d’enregistrer le justificatif.'],
    [404, 'Paiement introuvable'],
    [500, 'Impossible d’enregistrer le justificatif.'],
  ])('explains a %i refusal in the dialog and stays open', async (status, message) => {
    mockSave.mockRejectedValue(httpError(status));
    const { onSaved, onClose } = renderModal();

    save();

    expect(await screen.findByRole('alert')).toHaveTextContent(message);
    expect(onSaved).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Enregistrer' })).toBeEnabled();
  });
});

// ── Local mode (issuance form, post-sprint Lot 5) ───────────────────────────

describe('PaymentProofModal — local mode', () => {
  function renderLocal(draft: PaymentProofDraft | null = null) {
    const onClose = vi.fn();
    const onApply = vi.fn();
    render(
      <NextIntlClientProvider locale="fr" messages={fr}>
        <PaymentProofModal local={{ draft, onApply }} onClose={onClose} />
      </NextIntlClientProvider>,
    );
    return { onClose, onApply };
  }
  const apply = () => fireEvent.click(screen.getByRole('button', { name: 'Valider' }));

  it('keeps the chosen proof in memory: trimmed values handed back, no API call, no toast', () => {
    const { onApply, onClose } = renderLocal();
    expect(screen.getByText('Le justificatif sera enregistré avec le paiement, juste après son émission.')).toBeDefined();
    const file = fileOf('facture.pdf', 'application/pdf');

    fireEvent.change(screen.getByLabelText(/Date du justificatif/), { target: { value: '2026-11-30' } });
    fireEvent.change(screen.getByLabelText(/Référence/), { target: { value: '  FAC-9  ' } });
    pickFile(file);
    apply();

    expect(onApply).toHaveBeenCalledWith({ date: '2026-11-30', reference: 'FAC-9', file });
    expect(onClose).toHaveBeenCalled();
    expect(mockSave).not.toHaveBeenCalled();
    expect(useToastStore.getState().toasts).toHaveLength(0);
  });

  it('applies the same file checks as the server mode', () => {
    const { onApply } = renderLocal();

    pickFile(fileOf('notes.txt', 'text/plain'));
    expect(screen.getByRole('alert')).toHaveTextContent('Format non accepté');
    pickFile(fileOf('scan.pdf', 'application/pdf', PROOF_MAX_FILE_BYTES + 1));
    expect(screen.getByRole('alert')).toHaveTextContent('Fichier trop lourd');
    expect(screen.getByLabelText(/Référence/)).toHaveAttribute('maxLength', '100');
    apply();

    expect(onApply).toHaveBeenCalledWith(null);
  });

  it('reopens on the chosen proof, its file shown as chosen without « Voir », and can drop it', () => {
    const file = fileOf('facture.pdf', 'application/pdf');
    const { onApply } = renderLocal({ date: '2026-11-30', reference: 'FAC-9', file });

    expect(screen.getByDisplayValue('2026-11-30')).toBeDefined();
    expect(screen.getByDisplayValue('FAC-9')).toBeDefined();
    expect(screen.getByTestId('proof-file-line')).toHaveTextContent('facture.pdf');
    expect(screen.queryByRole('button', { name: 'Voir' })).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Retirer le fichier choisi facture.pdf' }));
    apply();

    expect(onApply).toHaveBeenCalledWith({ date: '2026-11-30', reference: 'FAC-9', file: null });
  });

  it('every field emptied clears the proof', () => {
    const { onApply } = renderLocal({ date: '', reference: 'FAC-9', file: null });

    fireEvent.change(screen.getByLabelText(/Référence/), { target: { value: '   ' } });
    apply();

    expect(onApply).toHaveBeenCalledWith(null);
  });
});
