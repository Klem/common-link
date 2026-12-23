import type { MetadataRoute } from 'next';

/**
 * Crawler rules. AI training crawlers are blocked (team decision of 23/12/2026); search and AI answer crawlers stay
 * allowed so that the site can be cited. Google-Extended is deliberately not blocked: per Google, blocking it also
 * keeps Gemini from citing the site.
 */
export default function robots(): MetadataRoute.Robots {
  return {
    rules: [
      { userAgent: ['GPTBot', 'ClaudeBot', 'CCBot'], disallow: '/' },
      { userAgent: '*', allow: '/' },
    ],
    sitemap: 'https://www.common-link.org/sitemap.xml',
  };
}
