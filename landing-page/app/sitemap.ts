import type { MetadataRoute } from 'next';
import { SITE_URL } from '@/lib/seo';
import { getPublishedGuides } from '@/lib/guides';

/**
 * The site is French only (`locales = ['fr']`): no hreflang alternates, they pointed Google to `/en` pages that
 * do not exist. No `lastModified` on the static pages either: a build date changes on every deploy and Google
 * learns to ignore it. Guides carry their real update date (front matter `updated`).
 *
 * Only published guides are listed, whatever `GUIDES_PREVIEW` says; `/guides` only once one exists.
 */
const routes: { path: string; priority: number }[] = [
  { path: '/', priority: 1 },
  { path: '/donateurs', priority: 0.9 },
  { path: '/associations', priority: 0.9 },
  { path: '/projets', priority: 0.9 },
  { path: '/tarifs', priority: 0.8 },
  { path: '/transparence', priority: 0.7 },
  { path: '/contact', priority: 0.4 },
  { path: '/mentions-legales', priority: 0.2 },
  { path: '/conditions-generales-utilisation', priority: 0.2 },
  { path: '/conditions-generales-utilisation-associations', priority: 0.2 },
  { path: '/contrat-type', priority: 0.2 },
  { path: '/reclamations', priority: 0.2 },
  { path: '/politique-confidentialite', priority: 0.2 },
  { path: '/politique-cookies', priority: 0.2 },
];

export default function sitemap(): MetadataRoute.Sitemap {
  const guides = getPublishedGuides();
  const pages: MetadataRoute.Sitemap = routes.map(({ path, priority }) => ({
    url: `${SITE_URL}${path}`,
    priority,
  }));
  if (guides.length === 0) return pages;

  return [
    ...pages,
    // Guides are sorted by `updated`, most recent first: the index changes when its newest guide does.
    { url: `${SITE_URL}/guides`, lastModified: guides[0].updated, priority: 0.7 },
    ...guides.map((guide) => ({
      url: `${SITE_URL}/guides/${guide.slug}`,
      lastModified: guide.updated,
      priority: 0.7,
    })),
  ];
}
