import type { MetadataRoute } from 'next';

/**
 * robots.txt of app.common-link.org.
 *
 * The whole app is already `noindex` (locale layout metadata); this only keeps crawlers out of the private areas.
 * App URLs carry a locale prefix (`/fr/dashboard`), hence the `/*` wildcard. `/lp` and `/login` stay crawlable on
 * purpose: Google has to fetch them to read their `noindex`.
 *
 * Served at the root because the middleware lets `/robots.txt` through without a locale redirect.
 */
export default function robots(): MetadataRoute.Robots {
  return {
    rules: {
      userAgent: '*',
      disallow: ['/*/dashboard', '/*/admin', '/*/compliance', '/*/auth', '/*/mollie-connect', '/api/'],
    },
  };
}
