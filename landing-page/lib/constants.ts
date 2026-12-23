export const APP_URL = 'https://app.common-link.org';

/**
 * Base URL of the CommonLink API.
 *
 * Same default as `app/` (`src/lib/api.ts`) so that local development works without a .env file.
 * Calls are made server side (Next server components), so no CORS setup is needed — but the
 * variable must be set in production, otherwise the projects page queries `localhost` and shows
 * an empty grid.
 */
export const API_URL = process.env.NEXT_PUBLIC_API_URL || 'http://localhost:8080';

/**
 * Official CommonLink profiles (LinkedIn and other networks), published as `sameAs` in the home
 * page's `Organization` structured data (SEO lot 3.4). List given by the team on 23/12/2026.
 */
export const OFFICIAL_PROFILES: string[] = ['https://www.linkedin.com/company/110129320/'];
