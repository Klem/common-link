'use client';

import { useEffect } from 'react';
import type { ReactNode } from 'react';
import { useTranslations } from 'next-intl';

interface ConfirmDialogProps {
  /** Whether the dialog is visible. */
  isOpen: boolean;
  /** Title shown in the dialog header. */
  title: string;
  /** Body message shown below the title. */
  message: string;
  /** Label for the confirm button (default: i18n "confirm"). */
  confirmLabel?: string;
  /** Label for the cancel button (default: i18n "cancel"). */
  cancelLabel?: string;
  /** Visual variant: default = primary, danger = coral/red. */
  variant?: 'default' | 'danger';
  /**
   * Hides the cancel button: a notice with one way forward (Escape, the backdrop and the close button still call
   * {@link onCancel}, which the caller then points at the same action).
   */
  hideCancel?: boolean;
  /** Content shown under the message, e.g. a reason field the confirmation needs (the caller validates it on confirm). */
  children?: ReactNode;
  /** Disables the confirm button (a request in flight). */
  confirmDisabled?: boolean;
  /** Called when the user confirms the action. */
  onConfirm: () => void;
  /** Called when the user cancels or dismisses the dialog. */
  onCancel: () => void;
}

/**
 * Lightweight modal asking the user to confirm a destructive action.
 *
 * Closes on Escape key or backdrop click.
 * The confirm button is styled in red to signal a destructive operation.
 */
export function ConfirmDialog({
  isOpen,
  title,
  message,
  confirmLabel,
  cancelLabel,
  variant = 'danger',
  hideCancel = false,
  children,
  confirmDisabled = false,
  onConfirm,
  onCancel,
}: ConfirmDialogProps) {
  const t = useTranslations('common');

  useEffect(() => {
    if (!isOpen) return;
    const handler = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onCancel();
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [isOpen, onCancel]);

  if (!isOpen) return null;

  const confirmBtnClass = variant === 'danger' ? 'btn btn-coral btn-sm' : 'btn btn-primary btn-sm';

  return (
    <div
      className="modal-backdrop confirm-backdrop"
      onClick={onCancel}
      role="dialog"
      aria-modal="true"
    >
      <div
        className="modal"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="modal-header">
          <h3>{title}</h3>
          <button className="modal-close" onClick={onCancel} aria-label={t('cancel')}>×</button>
        </div>
        <div className="modal-body">
          <p className="text-sm text-text-2">{message}</p>
          {children}
        </div>
        <div className="modal-footer">
          {!hideCancel && (
            <button onClick={onCancel} className="btn btn-ghost btn-sm">
              {cancelLabel ?? t('cancel')}
            </button>
          )}
          <button onClick={onConfirm} className={confirmBtnClass} disabled={confirmDisabled}>
            {confirmLabel ?? t('confirm')}
          </button>
        </div>
      </div>
    </div>
  );
}
