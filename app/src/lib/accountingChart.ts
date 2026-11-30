/**
 * Pure calendar and chart maths of the « Recettes et dépenses » card of the accounting page (accounting-export
 * sprint, EXP-8), ported from `minisite/maquette-export-comptable.html` (`win`, `winLabel`, `buckets`, `renderChart`,
 * `tweenChart`). No React, no DOM: everything here is unit-tested in isolation.
 *
 * Calendar days are ISO `yyyy-MM-dd` strings. « Today » is the Europe/Paris day (sprint §0.2, Q6); every other
 * computation is plain calendar arithmetic done on UTC midnights, so the browser's time zone never leaks in.
 */
import { ChartScale, type AccountingSummaryDto } from '@/types/accounting';

// ── Constants (mock-up values) ──────────────────────────────────────────────

/** SVG geometry of the chart (mock-up `CH`): viewBox size and inner margins. */
export const CHART_GEOMETRY = { width: 720, height: 230, left: 52, right: 8, top: 10, bottom: 26 } as const;

/** Number of intervals of the Y axis (5 labels: 0 and 4 « round » graduations). */
export const AXIS_TICK_COUNT = 4;

/** Month scale with more bars than this → every other X label is hidden (the last one always stays). */
export const DENSE_MONTH_BAR_COUNT = 16;

/** Duration of the rise from 0 (first display, tab return, different number of bars), per bar. */
export const GROW_DURATION_MS = 650;

/** Delay between two bars rising from 0. */
export const GROW_STAGGER_MS = 35;

/** Duration of the slide between two windows with the same scale and number of bars. */
export const SLIDE_DURATION_MS = 450;

/** Fade-out time of the Y axis labels before they show a new graduation. */
export const AXIS_FADE_MS = 180;

/** Time zone of « today » and of every accounting day. */
const ACCOUNTING_TIME_ZONE = 'Europe/Paris';

/** Multipliers of a « round » graduation step (× 10ⁿ); 10 closes the decade. */
const NICE_STEPS = [1, 2, 2.5, 5, 10] as const;

// ── Calendar ────────────────────────────────────────────────────────────────

/** Inclusive window of days shown by the card, sent as `from` / `to` to the chart and entries APIs. */
export interface ChartWindow {
  /** First day, ISO `yyyy-MM-dd`. */
  from: string;
  /** Last day (inclusive), ISO `yyyy-MM-dd`. */
  to: string;
}

/** Parses an ISO day into the UTC midnight of that day. */
function parseDay(iso: string): Date {
  const [y, m, d] = iso.split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, d));
}

/** Formats a UTC midnight as an ISO day. */
function toDay(date: Date): string {
  return date.toISOString().slice(0, 10);
}

/**
 * Current Europe/Paris day, whatever the time zone of the browser.
 *
 * @param now instant to convert (defaults to the current time, mockable with `vi.setSystemTime`).
 * @returns ISO `yyyy-MM-dd`.
 */
export function parisToday(now: Date = new Date()): string {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: ACCOUNTING_TIME_ZONE,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(now);
  const part = (type: Intl.DateTimeFormatPartTypes) => parts.find((p) => p.type === type)?.value ?? '';
  return `${part('year')}-${part('month')}-${part('day')}`;
}

/**
 * Window of the card: the current week (Monday to Sunday), month or year, moved by `offset` periods (‹ ›).
 *
 * @param scale week, month or year.
 * @param offset 0 = current period, -1 = previous one…
 * @param today Europe/Paris day ({@link parisToday}).
 * @returns inclusive window, at most 366 days (backend bound of `GET /chart`).
 */
export function chartWindow(scale: ChartScale, offset: number, today: string): ChartWindow {
  const t = parseDay(today);
  const y = t.getUTCFullYear();
  const m = t.getUTCMonth();
  const d = t.getUTCDate();
  if (scale === ChartScale.WEEK) {
    const monday = Date.UTC(y, m, d - ((t.getUTCDay() + 6) % 7) + 7 * offset);
    return { from: toDay(new Date(monday)), to: toDay(new Date(monday + 6 * 86_400_000)) };
  }
  if (scale === ChartScale.MONTH) {
    return { from: toDay(new Date(Date.UTC(y, m + offset, 1))), to: toDay(new Date(Date.UTC(y, m + offset + 1, 0))) };
  }
  return { from: toDay(new Date(Date.UTC(y + offset, 0, 1))), to: toDay(new Date(Date.UTC(y + offset, 11, 31))) };
}

/**
 * Whether ‹ is enabled: the window must start after the oldest operation (mock-up: disabled when
 * `start <= DATA_START`); never when the association has no operation.
 *
 * @param window current window.
 * @param firstOperationDate day of the oldest operation (`GET /summary`), null when none.
 */
export function canGoBack(window: ChartWindow, firstOperationDate: string | null): boolean {
  return firstOperationDate !== null && window.from > firstOperationDate;
}

/**
 * Oldest operation day of the card's scope, the bound of {@link canGoBack}: the association's on « every campaign »,
 * the selected campaign's own otherwise (null for a campaign without operation, so ‹ stays disabled).
 *
 * @param summary page summary (`GET /summary`), absent while it loads.
 * @param campaignId selected campaign, null for every campaign.
 */
export function firstOperationDateOf(summary: AccountingSummaryDto | null | undefined, campaignId: string | null): string | null {
  if (!summary) return null;
  return campaignId ? (summary.firstOperationDateByCampaign[campaignId] ?? null) : summary.firstOperationDate;
}

/**
 * Whether › is enabled: never past the current period.
 *
 * @param offset current offset (0 = current period).
 */
export function canGoForward(offset: number): boolean {
  return offset < 0;
}

// ── Labels ──────────────────────────────────────────────────────────────────

/** Message (under `card.nav.label`) rendering the window label. */
export const WindowLabelKey = {
  WEEK_SAME_MONTH: 'weekSameMonth',
  WEEK_TWO_MONTHS: 'weekTwoMonths',
  MONTH: 'month',
  YEAR: 'year',
} as const;
export type WindowLabelKey = (typeof WindowLabelKey)[keyof typeof WindowLabelKey];

/** Window label: an i18n message key and its values (month and day names already localised). */
export interface WindowLabel {
  key: WindowLabelKey;
  values: Record<string, string | number>;
}

/** Formats a UTC-midnight day with the given `Intl` options (UTC zone: the day never shifts). */
function formatDay(date: Date, locale: string, options: Intl.DateTimeFormatOptions): string {
  return new Intl.DateTimeFormat(locale, { ...options, timeZone: 'UTC' }).format(date);
}

/** Upper-cases the first letter (`novembre` → `Novembre`, mock-up month label). */
function capitalize(text: string): string {
  return text.charAt(0).toLocaleUpperCase() + text.slice(1);
}

/**
 * Label between ‹ and › (mock-up `winLabel`): `23 – 29 nov. 2026`, `30 nov. – 6 déc. 2026` (a week across two months
 * shows both months and the year of its last day), `Novembre 2026`, `2026`.
 *
 * @param window current window.
 * @param scale week, month or year.
 * @param locale active locale (`fr`, `en`).
 */
export function windowLabel(window: ChartWindow, scale: ChartScale, locale: string): WindowLabel {
  const start = parseDay(window.from);
  const last = parseDay(window.to);
  if (scale === ChartScale.WEEK) {
    const values = {
      startDay: start.getUTCDate(),
      endDay: last.getUTCDate(),
      endMonth: formatDay(last, locale, { month: 'short' }),
      year: last.getUTCFullYear(),
    };
    return start.getUTCMonth() === last.getUTCMonth()
      ? { key: WindowLabelKey.WEEK_SAME_MONTH, values }
      : {
          key: WindowLabelKey.WEEK_TWO_MONTHS,
          values: { ...values, startMonth: formatDay(start, locale, { month: 'short' }) },
        };
  }
  if (scale === ChartScale.MONTH) {
    return {
      key: WindowLabelKey.MONTH,
      values: { month: capitalize(formatDay(start, locale, { month: 'long' })), year: start.getUTCFullYear() },
    };
  }
  return { key: WindowLabelKey.YEAR, values: { year: start.getUTCFullYear() } };
}

/** Labels of one bar. */
export interface BarLabel {
  /** X axis label: `lun. 23` (week), `23` (month), `janv.` (year). */
  axis: string;
  /** Period of the bar's `<title>`: `lun. 23 nov.` (week, month), `novembre 2026` (year). */
  tooltip: string;
  /** Bar after today (label dimmed, `.future`). */
  future: boolean;
}

/**
 * Labels of a bar (mock-up `buckets`).
 *
 * @param start first day of the bar (`bars[].start` of `GET /chart`: the day, or the 1st of the month in year scale).
 * @param scale week, month or year.
 * @param today Europe/Paris day.
 * @param locale active locale.
 */
export function barLabel(start: string, scale: ChartScale, today: string, locale: string): BarLabel {
  const date = parseDay(start);
  const future = start > today;
  if (scale === ChartScale.YEAR) {
    return {
      axis: formatDay(date, locale, { month: 'short' }),
      tooltip: formatDay(date, locale, { month: 'long', year: 'numeric' }),
      future,
    };
  }
  const weekday = formatDay(date, locale, { weekday: 'short' });
  const day = date.getUTCDate();
  return {
    axis: scale === ChartScale.WEEK ? `${weekday} ${day}` : String(day),
    tooltip: `${weekday} ${day} ${formatDay(date, locale, { month: 'short' })}`,
    future,
  };
}

/**
 * Whether the X label of bar `index` is hidden: in month scale with more than {@link DENSE_MONTH_BAR_COUNT} bars,
 * one label out of two, the last one always shown.
 */
export function isAxisLabelHidden(index: number, count: number, scale: ChartScale): boolean {
  return scale === ChartScale.MONTH && count > DENSE_MONTH_BAR_COUNT && index % 2 === 1 && index !== count - 1;
}

// ── Y axis ──────────────────────────────────────────────────────────────────

/**
 * Top of the Y axis: 4 × a « round » step (1, 2, 2.5 or 5 × 10ⁿ) covering the highest bar — never a 38 or a 2.3 k
 * graduation. An empty chart gets the axis of a 1 € maximum.
 *
 * @param rawMax highest receipt or expense of the window, in euros.
 */
export function niceAxisMax(rawMax: number): number {
  const quarter = Math.max(rawMax, 1) / AXIS_TICK_COUNT;
  const p10 = Math.pow(10, Math.floor(Math.log10(quarter)));
  const step = NICE_STEPS.find((m) => m * p10 >= quarter) ?? 10;
  return AXIS_TICK_COUNT * p10 * step;
}

/**
 * Values of the Y graduations, from 0 to `max`.
 *
 * @param max top of the axis ({@link niceAxisMax}).
 */
export function axisTicks(max: number): number[] {
  return Array.from({ length: AXIS_TICK_COUNT + 1 }, (_, i) => (max * i) / AXIS_TICK_COUNT);
}

/**
 * Y graduation label (mock-up `fmtAxis`): `2,5 k` from 1 000, otherwise the value rounded to one decimal. Always French
 * separators, whatever the active language: graduations are amounts, and every amount of the app reads `fr-FR`.
 *
 * @param value graduation in euros.
 */
export function formatAxisTick(value: number): string {
  return value >= 1000
    ? `${(Math.round(value / 100) / 10).toLocaleString('fr-FR')} k`
    : (Math.round(value * 10) / 10).toLocaleString('fr-FR');
}

// ── Animation ───────────────────────────────────────────────────────────────

/** One drawable state of the chart, interpolated between two targets. */
export interface ChartFrame {
  /** `scale:barCount`: two frames with the same key slide, otherwise the bars rise from 0. */
  key: string;
  /** `[receipts, expenses]` per bar. */
  values: ReadonlyArray<readonly [number, number]>;
  /** Top of the Y axis used for the bar heights. */
  max: number;
  totalIn: number;
  totalOut: number;
}

/**
 * Final frame of a set of bars.
 *
 * @param scale scale the bars were loaded with.
 * @param bars bars of `GET /chart` (`in` / `out` in euros).
 */
export function chartTarget(scale: ChartScale, bars: ReadonlyArray<{ in: number; out: number }>): ChartFrame {
  const values = bars.map((b) => [b.in, b.out] as const);
  return {
    key: `${scale}:${bars.length}`,
    values,
    max: niceAxisMax(Math.max(0, ...bars.map((b) => Math.max(b.in, b.out)))),
    totalIn: bars.reduce((s, b) => s + b.in, 0),
    totalOut: bars.reduce((s, b) => s + b.out, 0),
  };
}

/** Starting frame of a rise: same key and axis as `target`, every bar and total at 0. */
export function zeroFrame(target: ChartFrame): ChartFrame {
  return { ...target, values: target.values.map(() => [0, 0] as const), totalIn: 0, totalOut: 0 };
}

/** Cubic ease-out: fast start, soft landing. */
export function easeOutCubic(t: number): number {
  return 1 - Math.pow(1 - t, 3);
}

/** Linear interpolation from `a` (t = 0) to `b` (t = 1). */
export function lerp(a: number, b: number, t: number): number {
  return a + (b - a) * t;
}

/**
 * Whole duration of a transition: rise = 650 ms + 35 ms per extra bar, slide = 450 ms.
 *
 * @param grow true for a rise from 0, false for a slide.
 * @param count number of bars.
 */
export function tweenDuration(grow: boolean, count: number): number {
  return grow ? GROW_DURATION_MS + GROW_STAGGER_MS * Math.max(0, count - 1) : SLIDE_DURATION_MS;
}

/**
 * Frame `elapsed` ms into a transition (mock-up `tweenChart`): each bar eases over its own duration after its stagger
 * delay, the axis maximum over one bar duration, the totals over the whole transition. Returns `to` once finished.
 *
 * @param from frame the transition starts from.
 * @param to target frame.
 * @param elapsed milliseconds since the start.
 * @param grow rise (650 ms, staggered) or slide (450 ms).
 */
export function interpolateFrame(from: ChartFrame, to: ChartFrame, elapsed: number, grow: boolean): ChartFrame {
  const total = tweenDuration(grow, to.values.length);
  if (elapsed >= total) return to;
  const duration = grow ? GROW_DURATION_MS : SLIDE_DURATION_MS;
  const stagger = grow ? GROW_STAGGER_MS : 0;
  const g = easeOutCubic(Math.min(1, elapsed / duration));
  const gAll = easeOutCubic(Math.min(1, elapsed / total));
  return {
    key: to.key,
    max: lerp(from.max, to.max, g),
    totalIn: lerp(from.totalIn, to.totalIn, gAll),
    totalOut: lerp(from.totalOut, to.totalOut, gAll),
    values: to.values.map(([vIn, vOut], i) => {
      const ti = easeOutCubic(Math.min(1, Math.max(0, (elapsed - i * stagger) / duration)));
      const [pIn, pOut] = from.values[i] ?? [0, 0];
      return [lerp(pIn, vIn, ti), lerp(pOut, vOut, ti)] as const;
    }),
  };
}

/** Whether the user asked the system to reduce motion (no `matchMedia`, e.g. jsdom → false). */
export function prefersReducedMotion(): boolean {
  return typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}
