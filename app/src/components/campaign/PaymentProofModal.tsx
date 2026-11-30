'use client';

import { useEffect, useId, useRef, useState, type DragEvent } from 'react';
import { createPortal } from 'react-dom';
import { useTranslations } from 'next-intl';
import { problemCodeOf, saveDownloadedFile } from '@/lib/api/accounting';
import { httpStatusOf } from '@/lib/api/helloasso';
import { downloadPaymentProof, savePaymentProof } from '@/lib/api/payment';
import { useToastStore } from '@/stores/toastStore';
import {
  PROOF_ACCEPTED_CONTENT_TYPES,
  PROOF_MAX_FILE_BYTES,
  PROOF_REFERENCE_MAX_LENGTH,
  PayoutProofErrorCode,
  type PayoutDto,
  type PayoutProofDto,
} from '@/types/payment';

/** The payout (any status) whose stored proof the dialog edits, with its context line already formatted by the caller. */
export interface PaymentProofTarget {
  campaignId: string;
  /** Internal payout id (the one of the proof endpoints). */
  payoutId: string;
  /** Payout label. */
  label: string;
  /** Payee name. */
  payee: string;
  /** Formatted amount (each caller keeps its own page's formatting). */
  amount: string;
  /** Formatted execution day. */
  date: string;
  /** Stored proof, null when none. */
  proof: PayoutProofDto | null;
}

/**
 * A proof chosen before its payout exists (issuance form, local mode of {@link PaymentProofModal}): kept by the caller
 * and sent with `savePaymentProof` once the payout is issued. Never all empty: an emptied proof is `null`.
 */
export interface PaymentProofDraft {
  /** Date printed on the proof (ISO `yyyy-MM-dd`), `''` when none. */
  date: string;
  /** Trimmed reference (at most {@link PROOF_REFERENCE_MAX_LENGTH} characters), `''` when none. */
  reference: string;
  /** Chosen file, already checked by {@link proofFileErrorKey}; null when none. */
  file: File | null;
}

/** Server mode: edits the stored proof of an existing payout through `PUT …/proof`. */
interface ServerModeProps {
  target: PaymentProofTarget;
  /** Called with the payout returned by the save (its `proof` is null once deleted), before the dialog closes. */
  onSaved: (payout: PayoutDto) => void;
  local?: undefined;
}

/** Local mode: edits a {@link PaymentProofDraft} kept by the caller, without any API call. */
interface LocalModeProps {
  local: {
    /** Proof chosen so far, null when none. */
    draft: PaymentProofDraft | null;
    /** Called with the validated proof (null when every field was emptied), before the dialog closes. */
    onApply: (draft: PaymentProofDraft | null) => void;
  };
  target?: undefined;
  onSaved?: undefined;
}

/** Props of {@link PaymentProofModal}: one of the two modes, plus `onClose`. */
export type PaymentProofModalProps = (ServerModeProps | LocalModeProps) & {
  onClose: () => void;
};

/** Elements the focus cycles through inside the dialog. */
const FOCUSABLE = 'button:not([disabled]), input:not([disabled]):not([hidden]), [tabindex="0"]';

/**
 * Client-side check of a proof file, mirrored from the backend (`UploadedFileValidator`: PDF / JPEG / PNG, 10 MB).
 *
 * @return the i18n key of the refusal, null when the file is accepted.
 */
export function proofFileErrorKey(file: File): string | null {
  if (!PROOF_ACCEPTED_CONTENT_TYPES.includes(file.type)) return 'errors.fileType';
  if (file.size > PROOF_MAX_FILE_BYTES) return 'errors.fileSize';
  return null;
}

/**
 * Maps a refusal of `PUT …/proof` to the i18n key of its explanation: 422 by its `code` (reference too long, file
 * refused by the validator, or removal sent with a new file; a 422 without code keeps the combined message), 413
 * (request over the multipart limit), 400 (unreadable date), 404. Any other failure gets the generic message (a proof
 * is accepted whatever the payout status: no 409 since the post-sprint Lot 5).
 */
function saveErrorKey(error: unknown): string {
  switch (httpStatusOf(error)) {
    case 422:
      switch (problemCodeOf(error)) {
        case PayoutProofErrorCode.REFERENCE_TOO_LONG: return 'errors.referenceTooLong';
        case PayoutProofErrorCode.FILE_REJECTED: return 'errors.fileRejected';
        case PayoutProofErrorCode.REMOVE_AND_REPLACE_FILE: return 'errors.removeAndReplace';
        default: return 'errors.rejected';
      }
    case 413: return 'errors.fileSize';
    case 400: return 'errors.invalidDate';
    case 404: return 'errors.notFound';
    default: return 'errors.generic';
  }
}

/**
 * Proof (« justificatif ») dialog of a payout, whatever its status (mock-up `#ov-just`, `openJust` / `saveJust`), shared
 * by the Données tab of the accounting page, the payments journal of a campaign and, in local mode, the issuance form.
 *
 * Every field is optional. Date and reference are prefilled from the stored proof (the mock-up clears the date on
 * open: a mock-up bug). The file zone accepts a click or a drop; PDF / JPG / PNG of at most 10 MB are checked here
 * and again by the server. The stored file stays (« 📎 nom » + « Voir ») unless a new one is chosen (« Prêt ») or it is
 * removed (« Retirer le fichier » → « sera retiré à l'enregistrement » + « Annuler »). A chosen file can be discarded
 * (« Retirer ») before saving; choosing a file cancels a pending removal, so a removal and a new file are never sent
 * together (mirrored by the server's 422 `PROOF_REMOVE_AND_REPLACE_FILE`). Each of these actions moves the focus to the
 * control that replaces it (or to the upload zone), never to `<body>`.
 * Saving sends date, reference, the new file and `removeFile` (`savePaymentProof`): everything empty with no file kept
 * → the server deletes the proof. Refusals are explained in the dialog; a success toasts « Justificatif enregistré ».
 *
 * Local mode (`local`, issuance form: the payout does not exist yet): same fields and the same client checks, no API
 * call and no toast. The dialog starts from `local.draft` (its file shows as chosen, « Prêt » + « Retirer »), has no
 * stored file, and « Valider » hands the trimmed values to `local.onApply` (`null` when every field is empty).
 *
 * Mount it only while open (`key` = payout id): its state starts from `target.proof` (or `local.draft`). Escape and a
 * backdrop click close it; the focus starts on the date field, stays in the dialog and returns to the opener on close.
 */
export function PaymentProofModal({ target, local, onClose, onSaved }: PaymentProofModalProps) {
  const t = useTranslations('dashboard.association.accounting.proof');
  const addToast = useToastStore((s) => s.addToast);
  const ids = useId();
  const [date, setDate] = useState((local ? local.draft?.date : target?.proof?.date) ?? '');
  const [reference, setReference] = useState((local ? local.draft?.reference : target?.proof?.reference) ?? '');
  const [file, setFile] = useState<File | null>(local?.draft?.file ?? null);
  // « Retirer le fichier » on the stored file, applied by the next save; cancelled by picking a new file.
  const [removeStored, setRemoveStored] = useState(false);
  const [fileErrorKey, setFileErrorKey] = useState<string | null>(null);
  const [errorKey, setErrorKey] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [dragOver, setDragOver] = useState(false);
  const dialogRef = useRef<HTMLDivElement>(null);
  const dateRef = useRef<HTMLInputElement>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const uploadRef = useRef<HTMLDivElement>(null);
  // Control to focus once the file line re-renders (its activated button is unmounted by the change).
  const focusAfterRender = useRef<'remove' | 'undo' | 'upload' | null>(null);
  const removeButtonRef = useRef<HTMLButtonElement>(null);
  const undoButtonRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    dateRef.current?.focus();
    return () => previous?.focus?.();
  }, []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') { onClose(); return; }
      if (e.key !== 'Tab' || !dialogRef.current) return;
      const focusable = Array.from(dialogRef.current.querySelectorAll<HTMLElement>(FOCUSABLE));
      if (focusable.length === 0) return;
      const first = focusable[0];
      const last = focusable[focusable.length - 1];
      if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
      else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [onClose]);

  useEffect(() => {
    const target = focusAfterRender.current;
    if (!target) return;
    focusAfterRender.current = null;
    const element = target === 'remove' ? removeButtonRef.current
      : target === 'undo' ? undoButtonRef.current
        : uploadRef.current;
    (element ?? uploadRef.current)?.focus();
  });

  /**
   * Keeps a picked or dropped file when it passes the client check (cancelling a pending removal of the stored file:
   * the new file replaces it), otherwise explains the refusal.
   */
  const pick = (picked: File | undefined) => {
    if (!picked) return;
    const refusal = proofFileErrorKey(picked);
    setFileErrorKey(refusal);
    if (!refusal) {
      setFile(picked);
      setRemoveStored(false);
    }
  };

  /** Discards the chosen file (not sent); the stored file, if any, shows again with its own « Retirer » action. */
  const discardPicked = () => {
    setFile(null);
    focusAfterRender.current = 'remove';
  };

  /** Marks the stored file for removal on save; « Annuler » takes the focus. */
  const removeStoredFile = () => {
    setRemoveStored(true);
    focusAfterRender.current = 'undo';
  };

  /** Cancels the pending removal; the stored file's « Retirer » takes the focus back. */
  const undoRemove = () => {
    setRemoveStored(false);
    focusAfterRender.current = 'remove';
  };

  const onDrop = (e: DragEvent<HTMLDivElement>) => {
    e.preventDefault();
    setDragOver(false);
    pick(e.dataTransfer.files?.[0]);
  };

  const view = async () => {
    if (!target) return;
    setErrorKey(null);
    try {
      saveDownloadedFile(
        await downloadPaymentProof(target.campaignId, target.payoutId, target.proof?.fileName ?? 'justificatif'),
      );
    } catch {
      setErrorKey('errors.download');
    }
  };

  /** Local mode: hands the trimmed values to the caller (null when all empty) and closes; nothing is sent. */
  const apply = (onApply: (draft: PaymentProofDraft | null) => void) => {
    const draft: PaymentProofDraft = { date, reference: reference.trim(), file };
    onApply(draft.date || draft.reference || draft.file ? draft : null);
    onClose();
  };

  /** Server mode: sends the proof (`PUT …/proof`); local mode: {@link apply}. */
  const save = async () => {
    if (local) { apply(local.onApply); return; }
    if (!target || saving) return;
    setSaving(true);
    setErrorKey(null);
    try {
      const payout = await savePaymentProof(target.campaignId, target.payoutId, {
        date, reference, file, ...(removeStored && !file ? { removeFile: true } : {}),
      });
      addToast('success', 'proofSaved');
      onSaved?.(payout);
      onClose();
    } catch (error) {
      setErrorKey(saveErrorKey(error));
      setSaving(false);
    }
  };

  const titleId = `${ids}-title`;
  const dateId = `${ids}-date`;
  const referenceId = `${ids}-reference`;
  const storedFile = target?.proof?.hasFile ? target.proof.fileName : null;

  // Portalled to <body>: both callers sit inside a card, and `.card:hover` sets a transform that would turn the
  // fixed overlay into one clipped by the card (`overflow: hidden`).
  return createPortal(
    <div className="ov on" onClick={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div ref={dialogRef} className="mod mod-sm" role="dialog" aria-modal="true" aria-labelledby={titleId}>
        <div className="mod-h">
          <h3 id={titleId}>{t('title')}</h3>
          <button type="button" className="mod-x" aria-label={t('close')} onClick={onClose}>×</button>
        </div>
        <div className="mod-b">
          <p className="acx-modal-ctx">
            {target
              ? t('context', { label: target.label, payee: target.payee, amount: target.amount, date: target.date })
              : t('localContext')}
          </p>
          <div className="frow fg">
            <div>
              <label className="cm-label" htmlFor={dateId}>
                {t('date')} <span className="cm-label-hint">{t('optional')}</span>
              </label>
              <input
                ref={dateRef}
                id={dateId}
                type="date"
                className="cm-fi"
                value={date}
                onChange={(e) => setDate(e.target.value)}
              />
            </div>
            <div>
              <label className="cm-label" htmlFor={referenceId}>
                {t('reference')} <span className="cm-label-hint">{t('optional')}</span>
              </label>
              <input
                id={referenceId}
                className="cm-fi"
                placeholder={t('referencePlaceholder')}
                maxLength={PROOF_REFERENCE_MAX_LENGTH}
                value={reference}
                onChange={(e) => setReference(e.target.value)}
              />
            </div>
          </div>
          <span className="cm-label">
            {t('file')} <span className="cm-label-hint">{t('optional')}</span>
          </span>
          <div
            ref={uploadRef}
            className={`upload${dragOver ? ' dragover' : ''}`}
            role="button"
            tabIndex={0}
            data-testid="proof-upload"
            onClick={() => fileInputRef.current?.click()}
            onKeyDown={(e) => {
              if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                fileInputRef.current?.click();
              }
            }}
            onDragOver={(e) => { e.preventDefault(); setDragOver(true); }}
            onDragLeave={() => setDragOver(false)}
            onDrop={onDrop}
          >
            <div className="upload-icon" aria-hidden="true">📄</div>
            <p><b>{t('uploadChoose')}</b> {t('uploadOrDrop')}</p>
            <small>{t('uploadHint')}</small>
          </div>
          <input
            ref={fileInputRef}
            type="file"
            hidden
            data-testid="proof-file-input"
            accept={PROOF_ACCEPTED_CONTENT_TYPES.join(',')}
            onChange={(e) => {
              const picked = e.target.files?.[0];
              // Reset the input so re-selecting the same file fires onChange again.
              e.target.value = '';
              pick(picked);
            }}
          />
          {fileErrorKey && <div className="upload-error" role="alert">⚠ {t(fileErrorKey)}</div>}
          {file ? (
            <div className="acx-file-line" data-testid="proof-file-line">
              📎 {file.name} <span className="chip green">{t('ready')}</span>{' '}
              <button
                type="button"
                className="btn btn-ghost"
                aria-label={t('discardFileAria', { name: file.name })}
                onClick={discardPicked}
              >
                {t('discardFile')}
              </button>
            </div>
          ) : storedFile && removeStored ? (
            <div className="acx-file-line" data-testid="proof-file-line">
              <span role="status">{t('fileRemoved', { name: storedFile })}</span>{' '}
              <button ref={undoButtonRef} type="button" className="btn btn-ghost" onClick={undoRemove}>
                {t('undoRemove')}
              </button>
            </div>
          ) : storedFile ? (
            <div className="acx-file-line" data-testid="proof-file-line">
              📎 {storedFile}{' '}
              <button type="button" className="btn btn-ghost" onClick={() => void view()}>{t('view')}</button>
              <button ref={removeButtonRef} type="button" className="btn btn-ghost" onClick={removeStoredFile}>
                {t('removeFile')}
              </button>
            </div>
          ) : null}
          {errorKey && <div className="alert alert-error acx-modal-alert" role="alert">{t(errorKey)}</div>}
        </div>
        <div className="mod-f">
          <button type="button" className="btn btn-secondary btn-sm" onClick={onClose}>{t('cancel')}</button>
          <button type="button" className="btn btn-primary btn-sm" disabled={saving} onClick={() => void save()}>
            {local ? t('apply') : t('save')}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
