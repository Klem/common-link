/**
 * Display helpers of the accounting operations (Données tab, proof dialog). Days follow the active locale, like the
 * day labels of the accounting chart; amounts are always French (`fmtEur`, as everywhere in the app).
 */

/**
 * Formats an ISO day (`yyyy-MM-dd`, a Europe/Paris day as the API sends it) as a numeric date (`05/11/2026` in
 * French, mock-up `fmtD`). Read as UTC midnight and formatted in UTC, so the day never shifts with the browser's
 * time zone.
 *
 * @param day ISO `yyyy-MM-dd`.
 * @param locale active locale (`fr`, `en`) or a full tag (`fr-FR`).
 */
export function formatOperationDay(day: string, locale: string): string {
  return new Intl.DateTimeFormat(locale, {
    day: '2-digit', month: '2-digit', year: 'numeric', timeZone: 'UTC',
  }).format(new Date(`${day}T00:00:00Z`));
}
