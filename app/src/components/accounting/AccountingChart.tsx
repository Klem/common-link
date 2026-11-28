'use client';

import { useLayoutEffect, useMemo, useRef, useState } from 'react';
import { useLocale, useTranslations } from 'next-intl';
import {
  AXIS_FADE_MS,
  AXIS_TICK_COUNT,
  CHART_GEOMETRY,
  axisTicks,
  barLabel,
  chartTarget,
  formatAxisTick,
  interpolateFrame,
  isAxisLabelHidden,
  prefersReducedMotion,
  tweenDuration,
  zeroFrame,
  type ChartFrame,
} from '@/lib/accountingChart';
import { ChartScale, type AccountingChartBarDto } from '@/types/accounting';

/** Bars on screen and the scale they were requested with (their labels follow it, not the scale being loaded). */
export interface ShownBars {
  bars: AccountingChartBarDto[];
  scale: ChartScale;
}

/** Props of {@link AccountingChart}. */
export interface AccountingChartProps {
  /** Last loaded bars, null until the first response (`useAccountingChart`, held by the card). */
  shown: ShownBars | null;
  /** A request is in flight. */
  isLoading: boolean;
  /** i18n key of the last failure, null otherwise. */
  error: string | null;
  /** « Réessayer » of the error state. */
  onRetry: () => void;
  /** Selected scale (picks the hint of the empty state). */
  scale: ChartScale;
  /** Periods before the current one (picks the hint of the empty state). */
  offset: number;
  /** Europe/Paris day (dims the labels of future bars). */
  today: string;
  /** Opens the Données tab (link of the hint under the chart). */
  onShowData: () => void;
}

/** Y axis labels currently shown: graduation maximum and visibility (faded out while the graduation changes). */
interface AxisState {
  max: number;
  visible: boolean;
}

const { width: W, height: H, left: PL, right: PR, top: PT, bottom: PB } = CHART_GEOMETRY;
const INNER_W = W - PL - PR;
const INNER_H = H - PT - PB;

/** Height of a bar of `value` euros on an axis topped at `max`. */
const barHeight = (value: number, max: number) => Math.max(0, (INNER_H * value) / max);

/**
 * « Graphique » tab of the « Recettes et dépenses » card (mock-up `renderChart`): totals Recettes / Dépenses / Solde,
 * an SVG bar chart (one receipt and one expense bar per day, or per month in year scale) on a « round » Y axis, and a
 * hint linking to the Données tab.
 *
 * Transitions are interpolated with `requestAnimationFrame` (cubic ease-out), as in the mock-up: the bars rise from 0
 * with a 35 ms stagger (650 ms each) on the first display, on a tab return (this component is unmounted by the card)
 * and when the number of bars changes; otherwise they slide to their new height (450 ms) and the axis labels fade
 * (180 ms) when the graduation changes. Nothing is animated under `prefers-reduced-motion`. The pending frame and the
 * axis timer are cancelled on unmount.
 *
 * The bars are loaded by the card, so that a tab return redraws them at once (rising from 0) without a new request;
 * while the next window loads, the previous bars stay on screen so that they can slide.
 */
export function AccountingChart({
  shown, isLoading, error, onRetry, scale, offset, today, onShowData,
}: AccountingChartProps) {
  const t = useTranslations('dashboard.association.accounting.card');
  const locale = useLocale();
  const isEmpty = shown !== null && shown.bars.every((b) => b.in === 0 && b.out === 0);
  const target = useMemo(
    () => (shown && !isEmpty && !error ? chartTarget(shown.scale, shown.bars) : null),
    [shown, isEmpty, error],
  );

  const [frame, setFrame] = useState<ChartFrame | null>(null);
  const [axis, setAxis] = useState<AxisState | null>(null);
  const previousTarget = useRef<ChartFrame | null>(null);

  useLayoutEffect(() => {
    if (!target) {
      // Empty state or error: the next bars rise from 0, like the mock-up's `chartPrev = null`.
      previousTarget.current = null;
      return;
    }
    const previous = previousTarget.current;
    const grow = previous === null || previous.key !== target.key;
    const from = grow ? zeroFrame(target) : previous;
    previousTarget.current = target;
    const reduce = prefersReducedMotion();

    let axisTimer: ReturnType<typeof setTimeout> | null = null;
    if (!grow && from.max !== target.max && !reduce) {
      setAxis((a) => ({ max: a?.max ?? from.max, visible: false }));
      axisTimer = setTimeout(() => setAxis({ max: target.max, visible: true }), AXIS_FADE_MS);
    } else {
      setAxis({ max: target.max, visible: true });
    }

    if (reduce) {
      setFrame(target);
      return () => {
        if (axisTimer !== null) clearTimeout(axisTimer);
      };
    }

    setFrame(from);
    const total = tweenDuration(grow, target.values.length);
    const start = performance.now();
    let raf = 0;
    const step = (now: number) => {
      const elapsed = now - start;
      setFrame(interpolateFrame(from, target, elapsed, grow));
      if (elapsed < total) raf = requestAnimationFrame(step);
    };
    raf = requestAnimationFrame(step);
    return () => {
      cancelAnimationFrame(raf);
      if (axisTimer !== null) clearTimeout(axisTimer);
    };
  }, [target]);

  if (error) {
    return (
      <div className="cm-table-error">
        {t('states.loadError')}{' '}
        <button type="button" className="cm-btn cm-btn-ghost cm-btn-sm" onClick={onRetry}>
          {t('states.retry')}
        </button>
      </div>
    );
  }

  if (!shown) {
    return (
      <div aria-busy={isLoading} data-testid="accounting-chart-loading">
        <div className="acx-skel acx-skel-totals" />
        <div className="acx-skel acx-skel-chart" />
      </div>
    );
  }

  if (!target) {
    return (
      <div className="acx-empty acx-fade">
        <div className="e-ic" aria-hidden="true">📭</div>
        <b>{t('states.emptyPeriodTitle')}</b>
        {offset < 0 || scale !== ChartScale.YEAR ? t('states.emptyPeriodWider') : t('states.emptyPeriodOther')}
      </div>
    );
  }

  const drawn = frame && frame.key === target.key ? frame : zeroFrame(target);
  const shownAxis = axis ?? { max: target.max, visible: true };
  const count = shown.bars.length;
  const groupWidth = INNER_W / count;
  const barWidth = Math.max(4, Math.min(22, groupWidth * 0.34));
  const euros = new Intl.NumberFormat(locale, {
    style: 'currency', currency: 'EUR', minimumFractionDigits: 0, maximumFractionDigits: 0,
  });
  const exactEuros = new Intl.NumberFormat(locale, { style: 'currency', currency: 'EUR' });
  const balance = drawn.totalIn - drawn.totalOut;

  return (
    <div className="acx-fade" key={target.key}>
      <div className="acx-totals">
        <div>
          <div className="acx-total-l"><span className="acx-dot in" />{t('chart.receipts')}</div>
          <div className="acx-total-v" data-testid="accounting-total-in">{euros.format(drawn.totalIn)}</div>
        </div>
        <div>
          <div className="acx-total-l"><span className="acx-dot out" />{t('chart.expenses')}</div>
          <div className="acx-total-v" data-testid="accounting-total-out">{euros.format(drawn.totalOut)}</div>
        </div>
        <div>
          <div className="acx-total-l">{t('chart.balance')}</div>
          <div
            className={`acx-total-v ${balance >= 0 ? 'acx-total-pos' : 'acx-total-neg'}`}
            data-testid="accounting-balance"
          >
            {`${balance >= 0 ? '+' : '−'} ${euros.format(Math.abs(balance))}`}
          </div>
        </div>
      </div>
      <div className="acx-chart-wrap">
        <svg
          className="acx-chart"
          viewBox={`0 0 ${W} ${H}`}
          role="img"
          aria-label={shown.scale === ChartScale.YEAR ? t('chart.ariaPerMonth') : t('chart.ariaPerDay')}
        >
          {axisTicks(shownAxis.max).map((value, i) => {
            const y = PT + INNER_H - (INNER_H * i) / AXIS_TICK_COUNT;
            return (
              <g key={`tick-${i}`}>
                <line className="grid" x1={PL} x2={W - PR} y1={y} y2={y} />
                <text
                  className="axis"
                  x={PL - 8}
                  y={y + 4}
                  textAnchor="end"
                  opacity={shownAxis.visible ? 1 : 0}
                >
                  {formatAxisTick(value, locale)}
                </text>
              </g>
            );
          })}
          {shown.bars.map((bar, i) => {
            const label = barLabel(bar.start, shown.scale, today, locale);
            const cx = PL + groupWidth * i + groupWidth / 2;
            const [vIn, vOut] = drawn.values[i] ?? [0, 0];
            const hIn = barHeight(vIn, drawn.max);
            const hOut = barHeight(vOut, drawn.max);
            return (
              <g key={bar.start}>
                <rect className="bar b-in" x={cx - barWidth - 2} y={PT + INNER_H - hIn} width={barWidth} height={hIn} rx={3}>
                  <title>{t('chart.barIn', { period: label.tooltip, amount: exactEuros.format(bar.in) })}</title>
                </rect>
                <rect className="bar b-out" x={cx + 2} y={PT + INNER_H - hOut} width={barWidth} height={hOut} rx={3}>
                  <title>{t('chart.barOut', { period: label.tooltip, amount: exactEuros.format(bar.out) })}</title>
                </rect>
                <text
                  className={label.future ? 'axis future' : 'axis'}
                  x={cx}
                  y={H - 8}
                  textAnchor="middle"
                  visibility={isAxisLabelHidden(i, count, shown.scale) ? 'hidden' : undefined}
                >
                  {label.axis}
                </text>
              </g>
            );
          })}
        </svg>
      </div>
      <div className="acx-chart-hint">
        {t.rich('chart.hint', {
          link: (chunks) => (
            <button type="button" className="acx-link" onClick={onShowData}>{chunks}</button>
          ),
        })}
      </div>
    </div>
  );
}
