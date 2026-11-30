import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  axisTicks,
  barLabel,
  canGoBack,
  canGoForward,
  firstOperationDateOf,
  chartTarget,
  chartWindow,
  easeOutCubic,
  formatAxisTick,
  interpolateFrame,
  isAxisLabelHidden,
  lerp,
  niceAxisMax,
  parisToday,
  prefersReducedMotion,
  tweenDuration,
  WindowLabelKey,
  windowLabel,
  zeroFrame,
} from '../accountingChart';
import { ChartScale } from '@/types/accounting';

/** Normalises the narrow / no-break spaces of `Intl` output. */
const spaces = (s: string) => s.replace(/[  ]/g, ' ');

describe('parisToday', () => {
  it('returns the Europe/Paris day, not the UTC one', () => {
    // 23:30 UTC on 30 November = 00:30 on 1 December in Paris (UTC+1).
    expect(parisToday(new Date('2026-11-30T23:30:00Z'))).toBe('2026-12-01');
    // 22:30 UTC on 30 June = 00:30 on 1 July in Paris (UTC+2, summer time).
    expect(parisToday(new Date('2026-06-30T22:30:00Z'))).toBe('2026-07-01');
    expect(parisToday(new Date('2026-11-28T10:00:00Z'))).toBe('2026-11-28');
  });

  it('defaults to the current (mockable) time', () => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-12-31T23:10:00Z'));
    expect(parisToday()).toBe('2027-01-01');
    vi.useRealTimers();
  });
});

describe('chartWindow', () => {
  it('week: Monday to Sunday of the current week, moved by whole weeks', () => {
    // 2026-11-28 is a Saturday.
    expect(chartWindow(ChartScale.WEEK, 0, '2026-11-28')).toEqual({ from: '2026-11-23', to: '2026-11-29' });
    expect(chartWindow(ChartScale.WEEK, 0, '2026-11-29')).toEqual({ from: '2026-11-23', to: '2026-11-29' }); // Sunday
    expect(chartWindow(ChartScale.WEEK, 0, '2026-11-30')).toEqual({ from: '2026-11-30', to: '2026-12-06' }); // Monday
    expect(chartWindow(ChartScale.WEEK, -1, '2026-11-28')).toEqual({ from: '2026-11-16', to: '2026-11-22' });
    expect(chartWindow(ChartScale.WEEK, -48, '2026-11-28')).toEqual({ from: '2025-12-22', to: '2025-12-28' });
  });

  it('month: first to last day, across years and leap February', () => {
    expect(chartWindow(ChartScale.MONTH, 0, '2026-11-28')).toEqual({ from: '2026-11-01', to: '2026-11-30' });
    expect(chartWindow(ChartScale.MONTH, -11, '2026-11-28')).toEqual({ from: '2025-12-01', to: '2025-12-31' });
    expect(chartWindow(ChartScale.MONTH, -9, '2026-11-28')).toEqual({ from: '2026-02-01', to: '2026-02-28' });
    expect(chartWindow(ChartScale.MONTH, -33, '2026-11-28')).toEqual({ from: '2024-02-01', to: '2024-02-29' });
  });

  it('year: 1 January to 31 December', () => {
    expect(chartWindow(ChartScale.YEAR, 0, '2026-11-28')).toEqual({ from: '2026-01-01', to: '2026-12-31' });
    expect(chartWindow(ChartScale.YEAR, -2, '2026-11-28')).toEqual({ from: '2024-01-01', to: '2024-12-31' });
  });
});

describe('navigation bounds', () => {
  const nov = { from: '2026-11-01', to: '2026-11-30' };

  it('‹ is enabled only while the window starts after the oldest operation', () => {
    expect(canGoBack(nov, '2026-10-15')).toBe(true);
    expect(canGoBack(nov, '2026-11-01')).toBe(false);
    expect(canGoBack(nov, '2026-11-12')).toBe(false);
    expect(canGoBack(nov, null)).toBe(false);
  });

  it('‹ is bounded by the association on every campaign, by the selected campaign otherwise', () => {
    const summary = {
      newCount: 0, newIn: 0, newOut: 0, lastBaselineExport: null, hasExports: false, totalCount: 3,
      firstOperationDate: '2026-01-05', firstOperationDateByCampaign: { c1: '2026-06-10' }, basicomptaRowsPerFile: 898,
    };
    expect(firstOperationDateOf(summary, null)).toBe('2026-01-05');
    expect(firstOperationDateOf(summary, 'c1')).toBe('2026-06-10');
    // A campaign without operation: no bound, ‹ disabled.
    expect(firstOperationDateOf(summary, 'c2')).toBeNull();
    expect(firstOperationDateOf(undefined, 'c1')).toBeNull();
  });

  it('› is enabled only before the current period', () => {
    expect(canGoForward(0)).toBe(false);
    expect(canGoForward(-1)).toBe(true);
  });
});

describe('windowLabel', () => {
  it('week within one month', () => {
    expect(windowLabel({ from: '2026-11-23', to: '2026-11-29' }, ChartScale.WEEK, 'fr')).toEqual({
      key: WindowLabelKey.WEEK_SAME_MONTH,
      values: { startDay: 23, endDay: 29, endMonth: 'nov.', year: 2026 },
    });
  });

  it('week across two months and two years shows both months and the year of the last day', () => {
    expect(windowLabel({ from: '2026-11-30', to: '2026-12-06' }, ChartScale.WEEK, 'fr')).toEqual({
      key: WindowLabelKey.WEEK_TWO_MONTHS,
      values: { startDay: 30, startMonth: 'nov.', endDay: 6, endMonth: 'déc.', year: 2026 },
    });
    expect(windowLabel({ from: '2026-12-28', to: '2027-01-03' }, ChartScale.WEEK, 'en')).toEqual({
      key: WindowLabelKey.WEEK_TWO_MONTHS,
      values: { startDay: 28, startMonth: 'Dec', endDay: 3, endMonth: 'Jan', year: 2027 },
    });
  });

  it('month (capitalised) and year', () => {
    expect(windowLabel({ from: '2026-11-01', to: '2026-11-30' }, ChartScale.MONTH, 'fr')).toEqual({
      key: WindowLabelKey.MONTH,
      values: { month: 'Novembre', year: 2026 },
    });
    expect(windowLabel({ from: '2026-11-01', to: '2026-11-30' }, ChartScale.MONTH, 'en').values.month).toBe('November');
    expect(windowLabel({ from: '2026-01-01', to: '2026-12-31' }, ChartScale.YEAR, 'fr')).toEqual({
      key: WindowLabelKey.YEAR,
      values: { year: 2026 },
    });
  });
});

describe('barLabel', () => {
  it('week: weekday + day, tooltip with the month, future after today', () => {
    expect(barLabel('2026-11-23', ChartScale.WEEK, '2026-11-28', 'fr')).toEqual({
      axis: 'lun. 23', tooltip: 'lun. 23 nov.', future: false,
    });
    expect(barLabel('2026-11-28', ChartScale.WEEK, '2026-11-28', 'fr').future).toBe(false);
    expect(barLabel('2026-11-29', ChartScale.WEEK, '2026-11-28', 'fr').future).toBe(true);
    expect(barLabel('2026-11-23', ChartScale.WEEK, '2026-11-28', 'en').axis).toBe('Mon 23');
  });

  it('month: day number only', () => {
    expect(barLabel('2026-11-05', ChartScale.MONTH, '2026-11-28', 'fr')).toEqual({
      axis: '5', tooltip: 'jeu. 5 nov.', future: false,
    });
  });

  it('year: short month, tooltip with the long month and the year, current month not future', () => {
    expect(barLabel('2026-01-01', ChartScale.YEAR, '2026-11-28', 'fr')).toEqual({
      axis: 'janv.', tooltip: 'janvier 2026', future: false,
    });
    expect(barLabel('2026-11-01', ChartScale.YEAR, '2026-11-28', 'fr').future).toBe(false);
    expect(barLabel('2026-12-01', ChartScale.YEAR, '2026-11-28', 'fr').future).toBe(true);
  });
});

describe('isAxisLabelHidden', () => {
  it('hides every other label of a month with more than 16 bars, never the last one', () => {
    expect(isAxisLabelHidden(1, 30, ChartScale.MONTH)).toBe(true);
    expect(isAxisLabelHidden(2, 30, ChartScale.MONTH)).toBe(false);
    expect(isAxisLabelHidden(29, 30, ChartScale.MONTH)).toBe(false);
    expect(isAxisLabelHidden(29, 31, ChartScale.MONTH)).toBe(true);
    expect(isAxisLabelHidden(30, 31, ChartScale.MONTH)).toBe(false);
    expect(isAxisLabelHidden(1, 16, ChartScale.MONTH)).toBe(false);
    expect(isAxisLabelHidden(1, 7, ChartScale.WEEK)).toBe(false);
    expect(isAxisLabelHidden(1, 12, ChartScale.YEAR)).toBe(false);
  });
});

describe('Y axis', () => {
  it('niceAxisMax: 4 × a round step (1, 2, 2.5, 5 × 10ⁿ)', () => {
    expect(niceAxisMax(0)).toBe(1); // empty chart: 1 € axis
    expect(niceAxisMax(1)).toBe(1);
    expect(niceAxisMax(38)).toBe(40);
    expect(niceAxisMax(41)).toBe(80);
    expect(niceAxisMax(90)).toBe(100);
    expect(niceAxisMax(1200)).toBe(2000);
    expect(niceAxisMax(2300)).toBe(4000);
    expect(niceAxisMax(4000)).toBe(4000);
    expect(niceAxisMax(4001)).toBe(8000);
    expect(niceAxisMax(9000)).toBe(10000);
    expect(niceAxisMax(10001)).toBe(20000);
  });

  it('niceAxisMax: every graduation is a round step', () => {
    for (const raw of [3, 17, 38, 99, 123, 777, 2_345, 61_000, 999_999]) {
      const step = niceAxisMax(raw) / 4;
      const mantissa = step / Math.pow(10, Math.floor(Math.log10(step)));
      expect([1, 2, 2.5, 5]).toContainEqual(Math.round(mantissa * 1000) / 1000);
      expect(niceAxisMax(raw)).toBeGreaterThanOrEqual(raw);
    }
  });

  it('axisTicks: 5 evenly spaced values from 0', () => {
    expect(axisTicks(2000)).toEqual([0, 500, 1000, 1500, 2000]);
  });

  it('formatAxisTick: k from 1 000, one decimal below', () => {
    expect(formatAxisTick(0, 'fr')).toBe('0');
    expect(formatAxisTick(250, 'fr')).toBe('250');
    expect(formatAxisTick(0.25, 'fr')).toBe('0,3');
    expect(formatAxisTick(1000, 'fr')).toBe('1 k');
    expect(formatAxisTick(2500, 'fr')).toBe('2,5 k');
    expect(formatAxisTick(2500, 'en')).toBe('2.5 k');
    expect(spaces(formatAxisTick(20_000_000, 'fr'))).toBe('20 000 k');
  });
});

describe('animation maths', () => {
  const bars = [{ in: 100, out: 40 }, { in: 0, out: 300 }, { in: 50, out: 0 }];

  it('easing and interpolation', () => {
    expect(easeOutCubic(0)).toBe(0);
    expect(easeOutCubic(1)).toBe(1);
    expect(easeOutCubic(0.5)).toBeCloseTo(0.875);
    expect(lerp(10, 20, 0)).toBe(10);
    expect(lerp(10, 20, 0.5)).toBe(15);
    expect(lerp(10, 20, 1)).toBe(20);
  });

  it('chartTarget: key, values, nice max and totals; zeroFrame keeps the key and the axis', () => {
    const target = chartTarget(ChartScale.WEEK, bars);
    expect(target).toEqual({
      key: 'week:3',
      values: [[100, 40], [0, 300], [50, 0]],
      max: 400,
      totalIn: 150,
      totalOut: 340,
    });
    expect(zeroFrame(target)).toEqual({ ...target, values: [[0, 0], [0, 0], [0, 0]], totalIn: 0, totalOut: 0 });
  });

  it('tweenDuration: 650 ms + 35 ms per extra bar to rise, 450 ms to slide', () => {
    expect(tweenDuration(true, 1)).toBe(650);
    expect(tweenDuration(true, 31)).toBe(650 + 35 * 30);
    expect(tweenDuration(false, 31)).toBe(450);
  });

  it('rise: staggered bars, totals over the whole transition, target once finished', () => {
    const to = chartTarget(ChartScale.WEEK, bars);
    const from = zeroFrame(to);
    const start = interpolateFrame(from, to, 0, true);
    expect(start.values).toEqual([[0, 0], [0, 0], [0, 0]]);
    expect(start.totalIn).toBe(0);

    // At 35 ms the first bar has moved, the second has just started, the third waits.
    const early = interpolateFrame(from, to, 35, true);
    expect(early.values[0][0]).toBeGreaterThan(0);
    expect(early.values[1][1]).toBe(0);
    expect(early.values[2][0]).toBe(0);

    // At 650 ms the first bar is done, the last one is not.
    const mid = interpolateFrame(from, to, 650, true);
    expect(mid.values[0]).toEqual([100, 40]);
    expect(mid.values[2][0]).toBeLessThan(50);
    expect(mid.totalIn).toBeLessThan(150);

    expect(interpolateFrame(from, to, 720, true)).toBe(to);
  });

  it('slide: every bar moves together over 450 ms, the axis maximum too', () => {
    const from = chartTarget(ChartScale.WEEK, bars);
    const to = chartTarget(ChartScale.WEEK, [{ in: 1000, out: 0 }, { in: 0, out: 0 }, { in: 0, out: 0 }]);
    const half = interpolateFrame(from, to, 225, false);
    const g = easeOutCubic(0.5);
    expect(half.values[0][0]).toBeCloseTo(100 + 900 * g);
    expect(half.values[1][1]).toBeCloseTo(300 - 300 * g);
    expect(half.max).toBeCloseTo(400 + (1000 - 400) * g);
    expect(interpolateFrame(from, to, 450, false)).toBe(to);
  });
});

describe('prefersReducedMotion', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('is false without matchMedia (jsdom) and follows the media query otherwise', () => {
    expect(prefersReducedMotion()).toBe(false);
    vi.stubGlobal('matchMedia', (q: string) => ({ matches: q.includes('reduce') }));
    expect(prefersReducedMotion()).toBe(true);
  });
});
