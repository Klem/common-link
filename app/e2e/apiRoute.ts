/**
 * Route patterns of the API for `page.route`, matched on host and port whatever the scheme: `npm run dev` points
 * `NEXT_PUBLIC_API_URL` at `https://localhost:8080`, a plain `http://localhost:8080` glob would intercept nothing.
 * Anchored on the API origin, so the Next app's own requests (`localhost:3000`) never match.
 */
const API_ORIGIN = String.raw`^https?://localhost:8080`;

/** Every API call (`page.route(API, handler)` dispatching on the path). */
export const API = new RegExp(`${API_ORIGIN}/api/`);

/**
 * One API path, whatever the scheme; a query string is allowed after it.
 *
 * @param path absolute API path, e.g. `/api/auth/refresh`.
 * @return the pattern to give `page.route`.
 */
export function apiRoute(path: string): RegExp {
  const escaped = path.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return new RegExp(`${API_ORIGIN}${escaped}(?:\\?.*)?$`);
}
