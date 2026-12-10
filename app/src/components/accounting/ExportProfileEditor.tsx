'use client';

import {
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type CSSProperties,
  type MouseEvent as ReactMouseEvent,
  type PointerEvent as ReactPointerEvent,
} from 'react';
import { createPortal } from 'react-dom';
import { useTranslations } from 'next-intl';
import { ConfirmDialog } from '@/components/ui/ConfirmDialog';
import { useExportProfileSamples } from '@/hooks/accounting/useExportProfileSamples';
import {
  createExportProfile,
  deleteExportProfile,
  isExportProfileConflict,
  isNotFoundError,
  problemCodeOf,
  updateExportProfile,
} from '@/lib/api/accounting';
import { parisToday } from '@/lib/accountingChart';
import { formatKeyOfProfile, readStoredDefaultFormat, writeDefaultFormat } from '@/lib/accountingPreferences';
import {
  EXPORT_PROFILE_MODELS,
  ExportProfileModel,
  composeSamples,
  dragTargetIndex,
  exportFileName,
  extensionOf,
  headerInputWidth,
  modelColumnCount,
  modelColumns,
  profileErrorKey,
  reorderColumns,
  sampleCell,
  toProfileRequest,
  unusedFields,
  validateProfile,
  type SampleOperation,
} from '@/lib/exportProfileEditor';
import { useToastStore } from '@/stores/toastStore';
import {
  BASICOMPTA_FORMAT,
  CsvSeparator,
  EXPORT_PROFILE_HEADER_MAX_LENGTH,
  EXPORT_PROFILE_NAME_MAX_LENGTH,
  ExportFileType,
  OperationDirection,
  type ExportField,
  type ExportProfileColumn,
  type ExportProfileDto,
} from '@/types/accounting';

/** Props of {@link ExportProfileEditor}. */
export interface ExportProfileEditorProps {
  /** Whether the editor is shown. Every opening starts from `profile` (or from the « Expert-comptable » model). */
  open: boolean;
  /** Format to edit; absent / null → creation (« Créer mon format », with the « Partir de » models). */
  profile?: ExportProfileDto | null;
  /** The association's formats as loaded (`useExportProfiles().data`): live check of the name uniqueness. */
  profiles: readonly ExportProfileDto[];
  /** Association profile id (`useAssociationProfile().profile.id`): key of the stored default format (§0.7). */
  associationId: string;
  /** Closes the editor (Escape, ×, « Annuler », backdrop; also called after a save or a delete). */
  onClose: () => void;
  /**
   * A format was saved (created when `created`), already toasted: refetch the formats and select it (mock-up
   * `saveProfile`: the export window or the first export picks it). Called before `onClose`.
   */
  onSaved: (profile: ExportProfileDto, created: boolean) => void;
  /**
   * A format was deleted, already toasted; the stored default format already fell back to BasiCompta when it was
   * this one. Refetch the formats and drop any selection of it (mock-up `deleteProfile`). Called before `onClose`.
   * Also called when the format turns out to be already gone (404 on « Enregistrer » or « Supprimer », deleted from
   * another tab): the list is reloaded the same way.
   */
  onDeleted: (profileId: string) => void;
  /**
   * The format was modified elsewhere since it was read (409 `EXPORT_PROFILE_CONFLICT` on « Enregistrer »), already
   * toasted: refetch the formats, keep any selection of it. Called before `onClose`.
   */
  onStale: () => void;
}

/** File type tiles, in display order (mock-up `FILE_TYPES`). */
const FILE_TYPES: readonly ExportFileType[] = [ExportFileType.XLSX, ExportFileType.CSV, ExportFileType.TSV];
/** Separator buttons of a CSV format. */
const SEPARATORS: readonly CsvSeparator[] = [CsvSeparator.SEMICOLON, CsvSeparator.COMMA];
/** Spreadsheet column letters (at most 14 columns: one per field). */
const LETTERS = 'ABCDEFGHIJKLMNOP';
/** Elements the focus cycles through inside the editor. */
const FOCUSABLE = 'button:not([disabled]), input:not([disabled]), [tabindex="0"]';
/** Pointer travel (px) before a press on a column turns into a drag (mock-up l.1220). */
const DRAG_THRESHOLD = 5;
/** Width kept between the « + » menu and the right edge of the window (mock-up l.1259). */
const MENU_WIDTH = 240;
/** Fixed ids of the fixed sample rows' operation numbers (any UUID: they only illustrate the `id` field). */
const SAMPLE_REFS = [
  '3f6c2a1e-8b4d-4f0a-9c7e-2d5b1a6e4c90',
  '7a1e9d3c-2f5b-4c8a-b6e0-91d4f2a7c3b5',
  'c4b8e2f1-6d3a-4e9c-8a5f-0b7d1c3e9a26',
] as const;

/** Mini column bars of a model tile and of the preview bar (8 bars at most). */
function Stripes({ count }: { count: number }) {
  return (
    <span className="acx-stripes" aria-hidden="true">
      {Array.from({ length: Math.min(count, 8) }, (_, i) => <i key={i} />)}
    </span>
  );
}

/**
 * Format editor « Créer mon format » / « Modifier « nom » » (mock-up `#ov-profile`, l.615-628 and l.1130-1284),
 * opened from the export window and from the first export (EXP-11): mount it with `open` and the props below.
 *
 * - Creation starts from a model (« Expert-comptable » by default, « Simple », « Complet »); the name follows the
 *   model until it is typed. Edition starts from the stored format and offers « Supprimer ce format ».
 * - File tiles Excel / CSV / TSV, CSV separator `;` / `,`; the preview bar shows the file name of this month
 *   (`{slug}-{AAAA-MM}.{ext}`, backend slug).
 * - Spreadsheet preview with 3 sample rows (two real donations and a real expense when they exist, fixed samples
 *   otherwise), rendered as the CSV file writes them. « Personnaliser les colonnes » turns it editable: rename a
 *   header (auto width), source-field hint when renamed, ‹ › moves, ×, « + » menu of the unused fields, drag & drop
 *   of a column (pointer, 5 px threshold, FLIP 200 ms, auto-scroll near the edges).
 * - Live validation, in the backend order; the save button stays disabled while a rule fails; server 422 codes
 *   map to the same messages.
 * - A format deleted meanwhile (another tab): « Supprimer » answering 404 counts as done (same toast, removed from
 *   the list); « Enregistrer » answering 404 toasts that the format no longer exists, reloads the list and closes.
 *
 * Rendered in a portal on `<body>` as `.ov.ov-top`, above the export window. Escape is handled on `window` in the
 * capture phase and never reaches the windows underneath: it closes the delete confirmation, else the « + » menu,
 * else the editor. The focus starts on the name, stays in the editor and returns to the opener on close.
 */
export function ExportProfileEditor(props: ExportProfileEditorProps) {
  if (!props.open) return null;
  return <EditorDialog key={props.profile?.id ?? 'new'} {...props} />;
}

/** Position of the « + » menu (fixed), measured once open. */
interface MenuState {
  left: number;
  top: number;
  /** Bounds of the button that opened it. */
  anchorTop: number;
  anchorBottom: number;
  measured: boolean;
}

/** Column being pressed or dragged. */
interface DragState {
  field: ExportField;
  x0: number;
  active: boolean;
}

/** The open editor: state lives here so that every opening starts afresh. */
function EditorDialog({ profile, profiles, associationId, onClose, onSaved, onDeleted, onStale }: ExportProfileEditorProps) {
  const t = useTranslations('dashboard.association.accounting.editor');
  const addToast = useToastStore((s) => s.addToast);
  const ids = useId();
  const isEdit = !!profile;

  const fieldLabel = useCallback((field: ExportField) => t(`fields.${field}`), [t]);
  const headerOf = useCallback((key: string) => t(`headers.${key}`), [t]);

  const [name, setName] = useState(() => profile?.name ?? t(`models.${ExportProfileModel.ACCOUNTANT}`));
  const [named, setNamed] = useState(isEdit);
  const [model, setModel] = useState<ExportProfileModel | null>(isEdit ? null : ExportProfileModel.ACCOUNTANT);
  const [fileType, setFileType] = useState<ExportFileType>(profile?.fileType ?? ExportFileType.XLSX);
  const [separator, setSeparator] = useState<CsvSeparator>(profile?.separator ?? CsvSeparator.SEMICOLON);
  const [columns, setColumns] = useState<ExportProfileColumn[]>(() =>
    profile
      ? profile.columns.map((c) => ({ ...c }))
      : modelColumns(ExportProfileModel.ACCOUNTANT, headerOf, fieldLabel),
  );
  const [editing, setEditing] = useState(false);
  const [menu, setMenu] = useState<MenuState | null>(null);
  const [dragField, setDragField] = useState<ExportField | null>(null);
  const [serverErrorKey, setServerErrorKey] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [confirmOpen, setConfirmOpen] = useState(false);

  const overlayRef = useRef<HTMLDivElement>(null);
  const nameRef = useRef<HTMLInputElement>(null);
  const sxRef = useRef<HTMLDivElement>(null);
  const scrollRef = useRef<HTMLDivElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  /** Button that opened the « + » menu: the focus returns to it when the menu is dismissed. */
  const menuOpenerRef = useRef<HTMLButtonElement | null>(null);
  const columnsRef = useRef(columns);
  const menuOpenRef = useRef(false);
  const confirmOpenRef = useRef(false);
  const onCloseRef = useRef(onClose);
  const dragRef = useRef<DragState | null>(null);
  /** Header lefts before a move, consumed by the FLIP layout effect. */
  const flipRef = useRef<Record<string, number> | null>(null);
  /** Arrow to focus once a keyboard move rendered. */
  const focusMoveRef = useRef<{ field: ExportField; side: 'l' | 'r' } | null>(null);
  /** Header input to focus once rendered (editing mode entered, column added). */
  const focusHeaderRef = useRef<ExportField | 'first' | null>(null);
  const scrollEndRef = useRef(false);
  const downOnBackdropRef = useRef(false);

  useLayoutEffect(() => {
    columnsRef.current = columns;
    menuOpenRef.current = menu !== null;
    confirmOpenRef.current = confirmOpen;
    onCloseRef.current = onClose;
  });

  // ── Samples ────────────────────────────────────────────────────────────────
  const real = useExportProfileSamples();
  const today = useMemo(() => parisToday(), []);
  const samples = useMemo(() => {
    const month = today.slice(0, 7);
    const year = today.slice(0, 4);
    const donation = (
      who: string,
      day: string,
      paymentDay: string,
      receipt: string,
      amount: number,
      ref: string,
    ): SampleOperation => ({
      direction: OperationDirection.IN,
      date: `${month}-${day}`,
      paymentDate: `${month}-${paymentDay}`,
      label: t('fileValues.donation'),
      who,
      receipt,
      campaignName: t('sample.campaign'),
      code: '7541',
      accountLabel: t('sample.donationAccountLabel'),
      category: t('sample.donationCategory'),
      amount,
      proofReference: null,
      publicRef: ref,
    });
    const expense: SampleOperation = {
      direction: OperationDirection.OUT,
      date: `${month}-08`,
      paymentDate: `${month}-08`,
      label: t('sample.expenseLabel'),
      who: t('sample.payee'),
      receipt: null,
      campaignName: t('sample.campaign'),
      code: '625',
      accountLabel: t('sample.expenseAccountLabel'),
      category: t('sample.expenseCategory'),
      amount: 320.4,
      proofReference: `FAC-${year}-0187`,
      publicRef: SAMPLE_REFS[1],
    };
    return composeSamples(real.donations, real.expenses, [
      donation(t('sample.donor1'), '03', '10', `${year}-0042`, 50, SAMPLE_REFS[0]),
      expense,
      donation(t('sample.donor2'), '14', '21', `${year}-0043`, 100, SAMPLE_REFS[2]),
    ]);
  }, [real, t, today]);
  const kindText = useCallback((direction: OperationDirection) => t(`fileValues.${direction}`), [t]);

  // ── Validation ─────────────────────────────────────────────────────────────
  const draft = { name, fileType, separator, columns };
  const otherNames = useMemo(
    () => profiles.filter((p) => p.id !== profile?.id).map((p) => p.name),
    [profiles, profile?.id],
  );
  const liveCode = validateProfile(draft, otherNames);
  const errorKey = liveCode ? profileErrorKey(liveCode) : serverErrorKey;
  const unused = unusedFields(columns);

  /** Any edit clears the refusal of the last save. */
  const touch = () => setServerErrorKey(null);

  // ── Focus, keyboard ────────────────────────────────────────────────────────
  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    nameRef.current?.focus();
    return () => previous?.focus?.();
  }, []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        // Capture phase on window: the export window underneath never sees this Escape.
        e.stopPropagation();
        if (confirmOpenRef.current) setConfirmOpen(false);
        else if (menuOpenRef.current) dismissMenuRef.current();
        else onCloseRef.current();
        return;
      }
      if (e.key !== 'Tab' || confirmOpenRef.current || !overlayRef.current) return;
      const focusable = Array.from(overlayRef.current.querySelectorAll<HTMLElement>(FOCUSABLE));
      if (focusable.length === 0) return;
      const first = focusable[0];
      const last = focusable[focusable.length - 1];
      // The focused element may have unmounted (menu item, ✎ / ✓): bring the focus back into the editor.
      if (!overlayRef.current.contains(document.activeElement)) {
        e.preventDefault();
        (e.shiftKey ? last : first).focus();
      }
      else if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
      else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, []);

  // ── Column moves: FLIP animation ───────────────────────────────────────────
  const headerCells = () =>
    Array.from(sxRef.current?.querySelectorAll<HTMLElement>('.sx-h th[data-f]') ?? []);

  /** Applies a new column order, animating the columns from their previous place (mock-up `flipCols`). */
  const flipTo = useCallback((next: ExportProfileColumn[]) => {
    const before: Record<string, number> = {};
    headerCells().forEach((th) => { before[th.dataset.f ?? ''] = th.getBoundingClientRect().left; });
    flipRef.current = before;
    columnsRef.current = next;
    setColumns(next);
    setServerErrorKey(null);
  }, []);

  useLayoutEffect(() => {
    const before = flipRef.current;
    flipRef.current = null;
    if (before && sxRef.current && !window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) {
      headerCells().forEach((th) => {
        const field = th.dataset.f ?? '';
        const dx = (before[field] ?? th.getBoundingClientRect().left) - th.getBoundingClientRect().left;
        if (!dx) return;
        sxRef.current?.querySelectorAll<HTMLElement>(`[data-f="${field}"]`).forEach((cell) => {
          cell.style.transition = 'none';
          cell.style.transform = `translateX(${dx}px)`;
          void cell.getBoundingClientRect();
          cell.style.transition = 'transform .2s cubic-bezier(.22,1,.36,1)';
          cell.style.transform = '';
        });
      });
    }
    const focusMove = focusMoveRef.current;
    focusMoveRef.current = null;
    if (focusMove) {
      const th = sxRef.current?.querySelector(`.sx-l th[data-f="${focusMove.field}"]`);
      const wanted = th?.querySelector<HTMLButtonElement>(`.sx-mv.${focusMove.side}`);
      const other = th?.querySelector<HTMLButtonElement>(`.sx-mv.${focusMove.side === 'l' ? 'r' : 'l'}`);
      (wanted && !wanted.disabled ? wanted : other)?.focus();
    }
    const focusHeader = focusHeaderRef.current;
    focusHeaderRef.current = null;
    if (focusHeader) {
      const selector = focusHeader === 'first' ? '.sx-hc input' : `.sx-h th[data-f="${focusHeader}"] input`;
      sxRef.current?.querySelector<HTMLInputElement>(selector)?.focus();
    }
    if (scrollEndRef.current && scrollRef.current) scrollRef.current.scrollLeft = scrollRef.current.scrollWidth;
    scrollEndRef.current = false;
  }, [columns, editing]);

  /** ‹ › of a column (mock-up `moveCol`); the focus follows the moved column. */
  const moveBy = (index: number, delta: -1 | 1) => {
    focusMoveRef.current = { field: columns[index].field, side: delta < 0 ? 'l' : 'r' };
    flipTo(reorderColumns(columns, index, index + delta));
  };

  // ── Drag & drop (pointer: mouse, touch, pen) ───────────────────────────────
  const onGrabStart = (e: ReactPointerEvent<HTMLTableCellElement>, field: ExportField) => {
    if (e.button > 0 || (e.target as HTMLElement).closest('input,button')) return;
    dragRef.current = { field, x0: e.clientX, active: false };
  };

  useEffect(() => {
    const onMove = (e: PointerEvent) => {
      const drag = dragRef.current;
      if (!drag) return;
      if (!drag.active) {
        if (Math.abs(e.clientX - drag.x0) < DRAG_THRESHOLD) return;
        drag.active = true;
        setDragField(drag.field);
      }
      e.preventDefault();
      const scroller = scrollRef.current;
      if (scroller) {
        const box = scroller.getBoundingClientRect();
        if (e.clientX > box.right - 40) scroller.scrollLeft += 14;
        else if (e.clientX < box.left + 70) scroller.scrollLeft -= 14;
      }
      if (flipRef.current) return; // previous move not rendered yet
      const current = columnsRef.current;
      const from = current.findIndex((c) => c.field === drag.field);
      const to = dragTargetIndex(from, e.clientX, headerCells().map((th) => {
        const box = th.getBoundingClientRect();
        return { left: box.left, width: box.width };
      }));
      if (to !== from) flipTo(reorderColumns(current, from, to));
    };
    const onUp = () => {
      const drag = dragRef.current;
      dragRef.current = null;
      if (drag?.active) setDragField(null);
    };
    document.addEventListener('pointermove', onMove);
    document.addEventListener('pointerup', onUp);
    document.addEventListener('pointercancel', onUp);
    return () => {
      document.removeEventListener('pointermove', onMove);
      document.removeEventListener('pointerup', onUp);
      document.removeEventListener('pointercancel', onUp);
    };
  }, [flipTo]);

  // ── « + » menu ─────────────────────────────────────────────────────────────
  const openMenu = (e: ReactMouseEvent<HTMLButtonElement>) => {
    // Stops the click before the document listener below, which would close the menu at once.
    e.stopPropagation();
    menuOpenerRef.current = e.currentTarget;
    const box = e.currentTarget.getBoundingClientRect();
    setMenu({
      left: Math.min(box.left, window.innerWidth - MENU_WIDTH),
      top: box.bottom + 6,
      anchorTop: box.top,
      anchorBottom: box.bottom,
      measured: false,
    });
  };

  useLayoutEffect(() => {
    if (!menu || menu.measured) return;
    const height = menuRef.current?.offsetHeight ?? 0;
    const top = menu.anchorBottom + 6 + height > window.innerHeight
      ? Math.max(8, menu.anchorTop - height - 6)
      : menu.anchorBottom + 6;
    setMenu({ ...menu, top, measured: true });
    menuRef.current?.querySelector<HTMLButtonElement>('button')?.focus();
  }, [menu]);

  /** Closes the « + » menu without picking (Escape, click outside) and gives the focus back to its opener. */
  const dismissMenu = () => {
    setMenu(null);
    if (menuOpenerRef.current?.isConnected) menuOpenerRef.current.focus();
  };
  const dismissMenuRef = useRef(dismissMenu);
  useLayoutEffect(() => {
    dismissMenuRef.current = dismissMenu;
  });

  useEffect(() => {
    if (!menu) return;
    const onClick = (e: MouseEvent) => {
      if (!(e.target as HTMLElement).closest?.('.sx-menu')) dismissMenuRef.current();
    };
    document.addEventListener('click', onClick);
    return () => document.removeEventListener('click', onClick);
  }, [menu]);

  const addColumn = (field: ExportField) => {
    setMenu(null);
    scrollEndRef.current = true;
    focusHeaderRef.current = field;
    setColumns([...columns, { field, header: fieldLabel(field) }]);
    touch();
  };

  // ── Edits ──────────────────────────────────────────────────────────────────
  const pickModel = (next: ExportProfileModel) => {
    setModel(next);
    setColumns(modelColumns(next, headerOf, fieldLabel));
    if (!named) setName(t(`models.${next}`));
    touch();
  };

  const rename = (index: number, header: string) => {
    setColumns(columns.map((c, i) => (i === index ? { ...c, header } : c)));
    touch();
  };

  const remove = (index: number) => {
    setColumns(columns.filter((_, i) => i !== index));
    touch();
  };

  const startEditing = () => {
    focusHeaderRef.current = 'first';
    setEditing(true);
  };

  const stopEditing = () => {
    setMenu(null);
    setEditing(false);
  };

  // ── Save, delete ───────────────────────────────────────────────────────────
  /**
   * Forgets a format that no longer exists (deleted here, or already gone): the stored default falls back to
   * BasiCompta when it was this one, then the parent reloads the list and drops any selection of it.
   */
  const forgetProfile = (deleted: ExportProfileDto) => {
    if (readStoredDefaultFormat(associationId) === formatKeyOfProfile(deleted.id)) {
      writeDefaultFormat(associationId, BASICOMPTA_FORMAT);
    }
    onDeleted(deleted.id);
  };

  /**
   * Creates or updates the format, toasts it and closes. A 422 shows its mapped message; a 404 on update (format
   * deleted from another tab) warns, forgets the format (list reloaded) and closes; a 409 on update (format modified
   * elsewhere since it was read) warns, reloads the list and closes, so the next opening starts from the stored format.
   */
  const save = async () => {
    if (liveCode || busy) return;
    setBusy(true);
    setServerErrorKey(null);
    const request = toProfileRequest(draft);
    try {
      const saved = profile ? await updateExportProfile(profile, request) : await createExportProfile(request);
      addToast('success', profile ? 'exportProfileSaved' : 'exportProfileCreated', { name: saved.name });
      onSaved(saved, !profile);
      onClose();
    } catch (error) {
      if (profile && isNotFoundError(error)) {
        // Deleted from another tab meanwhile: nothing left to update.
        addToast('warning', 'exportProfileGone', { name: profile.name });
        forgetProfile(profile);
        onClose();
        return;
      }
      if (profile && isExportProfileConflict(error)) {
        // Modified from another tab or by another user: saving would overwrite their change.
        addToast('warning', 'exportProfileConflict', { name: profile.name });
        onStale();
        onClose();
        return;
      }
      setServerErrorKey(profileErrorKey(problemCodeOf(error)));
      setBusy(false);
    }
  };

  /**
   * Deletes the format after the confirmation; a 404 (already deleted elsewhere) counts as done. Then toasts, forgets
   * the format (list reloaded, stored default back to BasiCompta when it was this one) and closes.
   */
  const confirmDelete = async () => {
    setConfirmOpen(false);
    if (!profile || busy) return;
    setBusy(true);
    setServerErrorKey(null);
    try {
      await deleteExportProfile(profile.id);
    } catch (error) {
      // 404: already deleted (another tab) — the wanted outcome, handled as a success.
      if (!isNotFoundError(error)) {
        setServerErrorKey('deleteFailed');
        setBusy(false);
        return;
      }
    }
    addToast('success', 'exportProfileDeleted', { name: profile.name });
    forgetProfile(profile);
    onClose();
  };

  // ── Render ─────────────────────────────────────────────────────────────────
  const titleId = `${ids}-title`;
  const n = columns.length;
  const fileBadge = (type: ExportFileType) => (
    <span className={`acx-fbadge acx-fbadge-${extensionOf(type)}`} aria-hidden="true">{t(`fileBadges.${type}`)}</span>
  );
  const dragCol = (field: ExportField) => (dragField === field ? 'sx-dragcol' : undefined);
  const grabClass = (field: ExportField) =>
    [editing ? 'sx-grab' : '', dragField === field ? 'sx-dragcol' : ''].filter(Boolean).join(' ') || undefined;

  return createPortal(
    <div
      ref={overlayRef}
      className="ov ov-top on"
      onPointerDown={(e) => { downOnBackdropRef.current = e.target === e.currentTarget; }}
      onClick={(e) => { if (e.target === e.currentTarget && downOnBackdropRef.current) onClose(); }}
    >
      <div className="mod acx-pr-mod" role="dialog" aria-modal="true" aria-labelledby={titleId}>
        <div className="mod-h">
          <h3 id={titleId}>{profile ? t('titleEdit', { name: profile.name }) : t('titleCreate')}</h3>
          <button type="button" className="mod-x" aria-label={t('close')} onClick={onClose}>×</button>
        </div>
        <div className="mod-b">
          <div className="acx-pr-name">
            <input
              ref={nameRef}
              className="cm-fi"
              aria-label={t('nameLabel')}
              placeholder={t('nameLabel')}
              value={name}
              onChange={(e) => { setName(e.target.value); setNamed(true); touch(); }}
            />
          </div>
          {!isEdit && (
            <div className="acx-pr-row">
              <span className="acx-pr-k">{t('startFrom')}</span>
              <div className="acx-tiles" role="radiogroup" aria-label={t('modelGroup')}>
                {EXPORT_PROFILE_MODELS.map((m) => (
                  <button
                    key={m}
                    type="button"
                    className={`acx-tile${model === m ? ' on' : ''}`}
                    role="radio"
                    aria-checked={model === m}
                    onClick={() => pickModel(m)}
                  >
                    <span aria-hidden="true">{m === ExportProfileModel.ACCOUNTANT ? '🧾' : m === ExportProfileModel.SIMPLE ? '✏️' : '📚'}</span>
                    {t(`models.${m}`)}
                    <Stripes count={modelColumnCount(m)} />
                  </button>
                ))}
              </div>
            </div>
          )}
          <div className="acx-pr-row">
            <span className="acx-pr-k">{t('file')}</span>
            <div className="acx-tiles" role="radiogroup" aria-label={t('fileTypeGroup')}>
              {FILE_TYPES.map((type) => (
                <button
                  key={type}
                  type="button"
                  className={`acx-tile${fileType === type ? ' on' : ''}`}
                  role="radio"
                  aria-checked={fileType === type}
                  onClick={() => { setFileType(type); touch(); }}
                >
                  {fileBadge(type)} {t(`fileTypes.${type}`)}
                </button>
              ))}
              {fileType === ExportFileType.CSV && (
                <span className="acx-sep">
                  <div className="acx-seg" role="radiogroup" aria-label={t('separatorGroup')}>
                    {SEPARATORS.map((sep) => (
                      <button
                        key={sep}
                        type="button"
                        className={separator === sep ? 'on' : undefined}
                        role="radio"
                        aria-checked={separator === sep}
                        title={t('separatorTitle', { separator: sep })}
                        onClick={() => { setSeparator(sep); touch(); }}
                      >
                        {sep}
                      </button>
                    ))}
                  </div>
                </span>
              )}
            </div>
          </div>

          <div ref={sxRef} className={`sx${editing ? ' edit' : ''}${dragField ? ' sx-dragging' : ''}`} data-testid="sx">
            <div className="sx-bar">
              {fileBadge(fileType)}
              <span className="sx-file">{exportFileName(name, fileType, today)}</span>
              <Stripes count={n} />
              <small className="acx-sx-cols">{t('columnCount', { count: n })}</small>
            </div>
            <div ref={scrollRef} className="sx-scroll">
              <table>
                <thead>
                  <tr className="sx-l">
                    <th className="sx-n" />
                    {columns.map((c, i) => (
                      <th
                        key={c.field}
                        className={grabClass(c.field)}
                        title={editing ? t('dragTitle') : undefined}
                        data-i={i}
                        data-f={c.field}
                        onPointerDown={editing ? (e) => onGrabStart(e, c.field) : undefined}
                      >
                        {editing && (
                          <button
                            type="button"
                            className="sx-mv l"
                            aria-label={t('moveLeft', { header: c.header })}
                            disabled={i === 0}
                            onClick={() => moveBy(i, -1)}
                          >
                            ‹
                          </button>
                        )}
                        {LETTERS[i] ?? ''}
                        {editing && (
                          <button
                            type="button"
                            className="sx-mv r"
                            aria-label={t('moveRight', { header: c.header })}
                            disabled={i === n - 1}
                            onClick={() => moveBy(i, 1)}
                          >
                            ›
                          </button>
                        )}
                      </th>
                    ))}
                    {editing && unused.length > 0 && <th className="sx-add" />}
                  </tr>
                  <tr className="sx-h">
                    <th className="sx-n">1</th>
                    {columns.map((c, i) => (
                      <th
                        key={c.field}
                        className={grabClass(c.field)}
                        data-i={i}
                        data-f={c.field}
                        onPointerDown={editing ? (e) => onGrabStart(e, c.field) : undefined}
                      >
                        {editing ? (
                          <>
                            <div className="sx-hc">
                              <span className="sx-grip" aria-hidden="true">⠿</span>
                              <input
                                style={{ '--w': `${headerInputWidth(c.header)}px` } as CSSProperties}
                                aria-label={t('headerInput', { letter: LETTERS[i] ?? '', field: fieldLabel(c.field) })}
                                value={c.header}
                                onChange={(e) => rename(i, e.target.value)}
                              />
                              <button
                                type="button"
                                className="sx-x"
                                aria-label={t('removeColumn', { header: c.header })}
                                onClick={() => remove(i)}
                              >
                                ×
                              </button>
                            </div>
                            <span className="sx-src">
                              {c.header.trim() !== fieldLabel(c.field) ? fieldLabel(c.field) : ''}
                            </span>
                          </>
                        ) : (
                          c.header
                        )}
                      </th>
                    ))}
                    {editing && unused.length > 0 && (
                      <th className="sx-add" rowSpan={4}>
                        <button
                          type="button"
                          className="sx-plus"
                          aria-label={t('addInformation')}
                          aria-haspopup="menu"
                          title={t('addInformation')}
                          onClick={openMenu}
                        >
                          +
                        </button>
                      </th>
                    )}
                  </tr>
                </thead>
                <tbody>
                  {samples.map((op, k) => (
                    <tr key={k}>
                      <td className="sx-n">{k + 2}</td>
                      {columns.map((c, i) => (
                        <td key={c.field} className={dragCol(c.field)} data-i={i} data-f={c.field}>
                          {sampleCell(c.field, op, kindText)}
                        </td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <div className="sx-foot">
              {editing ? (
                <>
                  {unused.length > 0 && (
                    <button type="button" className="cm-btn cm-btn-ghost cm-btn-sm sx-add-btn" aria-haspopup="menu" onClick={openMenu}>
                      ＋ {t('addColumn')} <span className="sx-count">{unused.length}</span>
                    </button>
                  )}
                  <button type="button" className="cm-btn cm-btn-ghost cm-btn-sm" onClick={stopEditing}>✓ {t('done')}</button>
                </>
              ) : (
                <button type="button" className="cm-btn cm-btn-ghost cm-btn-sm" onClick={startEditing}>✎ {t('customize')}</button>
              )}
            </div>
          </div>
          <div className="acx-err" role="alert" data-testid="profile-error">
            {errorKey
              ? t(`errors.${errorKey}`, {
                max: errorKey === 'nameTooLong' ? EXPORT_PROFILE_NAME_MAX_LENGTH : EXPORT_PROFILE_HEADER_MAX_LENGTH,
              })
              : ''}
          </div>
          {menu && (
            <div
              ref={menuRef}
              className="sx-menu on"
              role="menu"
              style={{ left: menu.left, top: menu.top }}
            >
              {unused.map((field) => (
                <button key={field} type="button" role="menuitem" onClick={() => addColumn(field)}>
                  {fieldLabel(field)}
                </button>
              ))}
            </div>
          )}
        </div>
        <div className="mod-f">
          {isEdit && (
            <button type="button" className="btn btn-ghost btn-sm acx-del" disabled={busy} onClick={() => setConfirmOpen(true)}>
              {t('delete')}
            </button>
          )}
          <button type="button" className="btn btn-secondary btn-sm" onClick={onClose}>{t('cancel')}</button>
          <button type="button" className="btn btn-primary btn-sm" disabled={!!liveCode || busy} onClick={() => void save()}>
            {isEdit ? t('save') : t('create')}
          </button>
        </div>
      </div>
      <ConfirmDialog
        isOpen={confirmOpen}
        title={t('deleteConfirm.title')}
        message={t('deleteConfirm.message', { name: profile?.name ?? '' })}
        confirmLabel={t('deleteConfirm.confirm')}
        onConfirm={() => void confirmDelete()}
        onCancel={() => setConfirmOpen(false)}
      />
    </div>,
    document.body,
  );
}
