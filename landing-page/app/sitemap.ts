import type { MetadataRoute } from 'next';

const BASE_URL = 'https://www.common-link.org';

/**
 * The site is French only (`locales = ['fr']`): no hreflang alternates, they pointed Google to `/en` pages that
 * do not exist. No `lastModified` either: a build date changes on every deploy and Google learns to ignore it;
 * it is only set where the real modification date is known (guides, SEO lot 4).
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
  return routes.map(({ path, priority }) => ({
    url: `${BASE_URL}${path}`,
    priority,
  }));
}
