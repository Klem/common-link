/**
 * Formatting of the Billing screen's amounts, rates, days and months. Days (`yyyy-MM-dd`) and months (`YYYY-MM`) are
 * read as calendar values in local time, never through `new Date(iso)` (UTC midnight would shift the day west of UTC).
 */

/** An amount in euros, e.g. « 40,00 € ». */
export function formatEur(amount: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'currency', currency: 'EUR' }).format(amount);
}

/** A rate given as a fraction (0.08 → « 8 % »). */
export function formatRate(rate: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 2 }).format(rate);
}

/** Local date of a `yyyy-MM-dd` day. */
function dayOf(day: string): Date {
  const [y, m, d] = day.split('-').map(Number);
  return new Date(y, m - 1, d);
}

/** Local date of the first day of a `YYYY-MM` month. */
function monthOf(month: string): Date {
  const [y, m] = month.split('-').map(Number);
  return new Date(y, m - 1, 1);
}

/** A day as dd/MM/yyyy (in the locale's order). */
export function formatDay(day: string, locale: string): string {
  return dayOf(day).toLocaleDateString(locale, { day: '2-digit', month: '2-digit', year: 'numeric' });
}

/** A day as dd/MM (in the locale's order), without its year. */
export function formatDayMonth(day: string, locale: string): string {
  return dayOf(day).toLocaleDateString(locale, { day: '2-digit', month: '2-digit' });
}

/** The month name of a day, as the locale writes it in a sentence (« avril », "April"). */
export function monthNameOfDay(day: string, locale: string): string {
  return dayOf(day).toLocaleDateString(locale, { month: 'long' });
}

/** A `YYYY-MM` month with its year, as the locale writes it in a sentence (« décembre 2026 », "December 2026"). */
export function monthYear(month: string, locale: string): string {
  return monthOf(month).toLocaleDateString(locale, { month: 'long', year: 'numeric' });
}

/** A `YYYY-MM` month with its year, capitalised for a label (« Décembre 2026 »). */
export function monthYearLabel(month: string, locale: string): string {
  const text = monthYear(month, locale);
  return text.charAt(0).toLocaleUpperCase(locale) + text.slice(1);
}

/** First day of a `YYYY-MM` month as dd/MM. */
export function firstDayOfMonth(month: string, locale: string): string {
  return monthOf(month).toLocaleDateString(locale, { day: '2-digit', month: '2-digit' });
}

/** Last day of a `YYYY-MM` month as dd/MM/yyyy. */
export function lastDayOfMonth(month: string, locale: string): string {
  const [y, m] = month.split('-').map(Number);
  return new Date(y, m, 0).toLocaleDateString(locale, { day: '2-digit', month: '2-digit', year: 'numeric' });
}
