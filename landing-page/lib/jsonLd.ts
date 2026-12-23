import { SITE_NAME, SITE_URL } from '@/lib/seo';

/**
 * CommonLink as a schema.org `Organization`: the home page's block, and the author and publisher
 * of every guide.
 */
export const ORGANIZATION = {
  '@type': 'Organization',
  name: SITE_NAME,
  url: `${SITE_URL}/`,
  logo: `${SITE_URL}/logo-medium.png`,
} as const;

/**
 * Serializes structured data for a `<script type="application/ld+json">`. `<` is escaped so that
 * text coming from content files (a guide title, a FAQ answer) can never close the script tag.
 */
export function serializeJsonLd(data: object): string {
  return JSON.stringify(data).replace(/</g, '\\u003c');
}
