'use client';

import { useEffect, useRef } from 'react';
import { useTranslations } from 'next-intl';
import type { AuditLogEntryDto } from '@/types/compliance';

interface Props {
  /** Journal entry whose payload is shown. */
  entry: AuditLogEntryDto;
  onClose: () => void;
}

/**
 * Raw payload of one compliance journal entry, as indented JSON. Deliberately without any layout per event type, so a
 * new event needs no change here. Escape, the close button and the backdrop close it; the focus goes back to the row
 * it was opened from.
 */
export function AuditLogPayloadModal({ entry, onClose }: Props) {
  const t = useTranslations('compliance.auditLog.payload');
  const closeButtonRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    const opener = document.activeElement;
    closeButtonRef.current?.focus();
    return () => {
      if (opener instanceof HTMLElement) opener.focus();
    };
  }, []);

  useEffect(() => {
    function handleKeyDown(e: KeyboardEvent) {
      if (e.key === 'Escape') onClose();
    }
    document.addEventListener('keydown', handleKeyDown);
    return () => document.removeEventListener('keydown', handleKeyDown);
  }, [onClose]);

  const title = t('title', { seq: entry.sequenceNo, event: entry.eventType });

  return (
    // confirm-backdrop: above the fixed sidebar (z-index 100), which the plain backdrop (50) leaves uncovered.
    <div className="modal-backdrop confirm-backdrop" onClick={onClose}>
      <div
        className="modal modal-scroll modal-wide"
        role="dialog"
        aria-modal="true"
        aria-label={title}
        onClick={(e) => e.stopPropagation()}
      >
        <div className="modal-header">
          <h2 className="font-display font-bold text-text">{title}</h2>
          <button ref={closeButtonRef} type="button" className="modal-close" onClick={onClose} aria-label={t('close')}>
            ×
          </button>
        </div>
        <div className="modal-body">
          <pre className="mono payload-raw">{JSON.stringify(entry.payload, null, 2)}</pre>
        </div>
      </div>
    </div>
  );
}
