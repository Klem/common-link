import type { Route } from '@playwright/test';

/**
 * Route patterns of the API for `page.route`, matched on host and port whatever the scheme: `npm run dev` points
 * `NEXT_PUBLIC_API_URL` at `https://localhost:8080`, a plain `http://localhost:8080` glob would intercept nothing.
 * Anchored on the API origin, so the Next app's own requests (`localhost:3000`) never match.
 *
 * The API is another origin than the app: a fulfilled response is only readable by the page with CORS headers, and a
 * non-simple request (JSON body, `Authorization` header, PUT / DELETE…) is preceded by an `OPTIONS` preflight that the
 * route also receives. Answer through {@link fulfill} / {@link fulfillJson}, which add the headers and answer the
 * preflight themselves (see `accounting-export.spec.ts` for the same rules inlined).
 */
const API_ORIGIN = String.raw`^https?://localhost:8080`;

/** Origin of the app (`playwright.config.ts` baseURL), used when a request carries no `Origin` header. */
const APP_ORIGIN = 'https://localhost:3000';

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

/** Options of `route.fulfill`. */
type FulfillOptions = NonNullable<Parameters<Route['fulfill']>[0]>;

/**
 * CORS headers allowing the requesting page to read the response with credentials: the request's own `Origin` is
 * echoed (scheme-independent, like the route patterns), since `*` is refused together with credentials.
 */
function corsHeaders(route: Route): Record<string, string> {
  return {
    'access-control-allow-origin': route.request().headers()['origin'] ?? APP_ORIGIN,
    'access-control-allow-credentials': 'true',
  };
}

/**
 * Whether the intercepted request is a CORS preflight (`OPTIONS`), not a call of the app: dispatching handlers
 * answer it with {@link fulfill} before recording calls.
 */
export function isPreflight(route: Route): boolean {
  return route.request().method() === 'OPTIONS';
}

/**
 * `route.fulfill` for a cross-origin mock: adds the CORS headers to [options] (its own headers win), and answers a
 * preflight with 204 allowing every method and the requested headers instead of [options], so one handler serves
 * both the preflight and the call.
 *
 * @param route the intercepted request.
 * @param options the response of the call itself (status, body, content type, extra headers).
 */
export function fulfill(route: Route, options: FulfillOptions = {}): Promise<void> {
  const cors = corsHeaders(route);
  if (isPreflight(route)) {
    return route.fulfill({
      status: 204,
      headers: {
        ...cors,
        'access-control-allow-methods': 'GET, POST, PUT, PATCH, DELETE, OPTIONS',
        'access-control-allow-headers': route.request().headers()['access-control-request-headers'] ?? '*',
      },
    });
  }
  return route.fulfill({ ...options, headers: { ...cors, ...options.headers } });
}

/**
 * {@link fulfill} with a JSON body.
 *
 * @param route the intercepted request.
 * @param body serialised with `JSON.stringify`.
 * @param status HTTP status, 200 by default.
 */
export function fulfillJson(route: Route, body: unknown, status = 200): Promise<void> {
  return fulfill(route, { status, contentType: 'application/json', body: JSON.stringify(body) });
}
