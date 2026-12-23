import type { Metadata } from 'next';
import { getTranslations } from 'next-intl/server';
import type { Guide } from '@/lib/guides';

/** Production origin of the landing page: base of every canonical and Open Graph URL. */
export const SITE_URL = 'https://www.common-link.org';

export const SITE_NAME = 'CommonLink';

/**
 * Open Graph fields shared by every page, share image included. A page's `openGraph` replaces the
 * layout's one instead of merging with it, so {@link pageMetadata} spreads this object into each
 * page's own. The image is referenced explicitly from `public/` for the same reason: a file-convention
 * `opengraph-image.png` is dropped by every page that sets its own `openGraph`.
 */
export const BASE_OPEN_GRAPH = {
  siteName: SITE_NAME,
  locale: 'fr_FR',
  type: 'website' as const,
  images: [
    {
      url: '/og-image.png',
      width: 1200,
      height: 630,
      alt: "CommonLink — La transparence sur l'usage des dons, euro par euro.",
    },
  ],
} satisfies NonNullable<Metadata['openGraph']>;

interface PageMetadataOptions {
  locale: string;
  /** Messages namespace holding the page's `title` and `description`, e.g. `metadata.donors`. */
  namespace: string;
  /** Path of the page, relative to {@link SITE_URL}: canonical URL and `og:url`. */
  path: string;
  /** Skip the layout's `%s — CommonLink` title template (home page, whose title already starts with the brand). */
  absoluteTitle?: boolean;
  /** Keep the page out of search engines (guides index rendered with drafts only, in local preview). */
  noindex?: boolean;
}

const NOINDEX = { index: false, follow: false } as const;

/**
 * Builds a landing page's metadata from its `title` and `description` messages: canonical URL and
 * complete Open Graph block. `og:title` and `og:description` are left out on purpose: Next fills
 * them from the resolved page title (template applied) and description.
 */
export async function pageMetadata({ locale, namespace, path, absoluteTitle = false, noindex = false }: PageMetadataOptions): Promise<Metadata> {
  const t = await getTranslations({ locale, namespace });
  const title = t('title');
  return {
    title: absoluteTitle ? { absolute: title } : title,
    description: t('description'),
    alternates: { canonical: path },
    openGraph: { ...BASE_OPEN_GRAPH, url: path },
    ...(noindex && { robots: NOINDEX }),
  };
}

/**
 * Metadata of a guide page, from its front matter: `metaTitle` (the layout appends « — CommonLink »),
 * canonical `/guides/<slug>`, Open Graph `article` with its publication and update dates. A draft
 * (rendered only in local preview) is never indexable.
 */
export function guideMetadata(guide: Guide): Metadata {
  const path = `/guides/${guide.slug}`;
  return {
    title: guide.metaTitle,
    description: guide.description,
    alternates: { canonical: path },
    openGraph: {
      ...BASE_OPEN_GRAPH,
      type: 'article',
      url: path,
      publishedTime: guide.published,
      modifiedTime: guide.updated,
    },
    ...(guide.draft && { robots: NOINDEX }),
  };
}
