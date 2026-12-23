import fs from 'node:fs';
import path from 'node:path';
import matter from 'gray-matter';
import type { createFormatter } from 'next-intl';
import { CampaignCause } from '@/lib/causes';

/**
 * Guides: one Markdown file per guide in `content/guides/<slug>.md`, published by committing it.
 *
 * Every file is validated when it is read, i.e. at build time: a missing field, an unknown cause or
 * an out-of-range length fails the build with the file name, instead of publishing a broken page.
 */

const GUIDES_DIR = path.join(process.cwd(), 'content', 'guides');

/** Lowercase words joined by hyphens. A dot would make the middleware skip the locale rewrite (404). */
const SLUG_PATTERN = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const DATE_PATTERN = /^\d{4}-\d{2}-\d{2}$/;

/** Length rules of a published guide (SEO plan, lot 3.2). The layout appends « — CommonLink » to `metaTitle`. */
export const GUIDE_LIMITS = {
  metaTitle: { min: 37, max: 47 },
  description: { min: 140, max: 160 },
  /** Google truncates longer `Article` headlines. */
  title: { min: 1, max: 110 },
} as const;

export interface GuideFaqItem {
  question: string;
  answer: string;
}

export interface Guide {
  /** File name without `.md`; URL `/guides/<slug>`. */
  slug: string;
  /** Page heading (H1) and `Article` headline. */
  title: string;
  /** Search result title, without the « — CommonLink » suffix added by the layout. */
  metaTitle: string;
  description: string;
  /** First publication, `YYYY-MM-DD`. */
  published: string;
  /** Last update, `YYYY-MM-DD`: sitemap `lastModified` and `Article.dateModified`. */
  updated: string;
  /** Review statement shown under the title, e.g. « Relu par l'expert-comptable de CommonLink ». */
  reviewedBy: string;
  /** Cause of the related projects block, or `null` for the most recent campaigns. */
  cause: CampaignCause | null;
  /** A draft is only rendered with `GUIDES_PREVIEW=1`, and then never indexed. */
  draft: boolean;
  faq: GuideFaqItem[];
  /** Markdown body, sections in `##` / `###`. */
  body: string;
}

/**
 * Drafts are rendered only when `GUIDES_PREVIEW=1`, a local-only switch (never set on Vercel) to
 * proofread a guide before publishing it. Even then a draft is `noindex` and stays out of the
 * sitemap and the footer.
 */
export function previewDrafts(): boolean {
  return process.env.GUIDES_PREVIEW === '1';
}

class GuideError extends Error {
  constructor(file: string, message: string) {
    super(`[guides] content/guides/${file}: ${message}`);
  }
}

function requireString(data: Record<string, unknown>, key: string, file: string): string {
  const value = data[key];
  if (typeof value !== 'string' || value.trim() === '') {
    throw new GuideError(file, `\`${key}\` is required (non-empty text)`);
  }
  return value.trim();
}

/** gray-matter parses an unquoted `2027-01-28` as a `Date` (UTC midnight), a quoted one as a string. */
function requireDate(data: Record<string, unknown>, key: string, file: string): string {
  const value = data[key];
  const date = value instanceof Date && !Number.isNaN(value.getTime())
    ? value.toISOString().slice(0, 10)
    : typeof value === 'string' && DATE_PATTERN.test(value) ? value : null;
  if (date === null || Number.isNaN(Date.parse(`${date}T00:00:00Z`))) {
    throw new GuideError(file, `\`${key}\` must be a date written YYYY-MM-DD`);
  }
  return date;
}

function requireLength(value: string, key: keyof typeof GUIDE_LIMITS, file: string): void {
  const { min, max } = GUIDE_LIMITS[key];
  if (value.length < min || value.length > max) {
    throw new GuideError(file, `\`${key}\` is ${value.length} characters long, expected ${min} to ${max}`);
  }
}

function parseCause(value: unknown, file: string): CampaignCause | null {
  if (value === null || value === undefined) return null;
  if (typeof value === 'string' && (Object.values(CampaignCause) as string[]).includes(value)) {
    return value as CampaignCause;
  }
  throw new GuideError(file, `\`cause\` must be null or one of ${Object.values(CampaignCause).join(', ')}`);
}

function parseFaq(value: unknown, file: string): GuideFaqItem[] {
  if (value === null || value === undefined) return [];
  if (!Array.isArray(value)) throw new GuideError(file, '`faq` must be a list of `q` / `a` items');
  return value.map((item, i) => {
    const q = (item as Record<string, unknown>)?.q;
    const a = (item as Record<string, unknown>)?.a;
    if (typeof q !== 'string' || !q.trim() || typeof a !== 'string' || !a.trim()) {
      throw new GuideError(file, `\`faq\` item ${i + 1} needs a non-empty \`q\` and \`a\``);
    }
    return { question: q.trim(), answer: a.trim() };
  });
}

function parseGuide(file: string): Guide {
  const slug = file.slice(0, -'.md'.length);
  if (!SLUG_PATTERN.test(slug)) {
    throw new GuideError(file, 'the file name must be lowercase words joined by hyphens (a-z, 0-9, -)');
  }
  const source = fs.readFileSync(path.join(GUIDES_DIR, file), 'utf8');
  // gray-matter picks its parser from the opening line, and `---js` evaluates the front matter as
  // JavaScript at build time: plain YAML only.
  if (!/^---\r?\n/.test(source)) {
    throw new GuideError(file, 'the file must start with a plain `---` line (YAML front matter)');
  }
  const { data, content } = matter(source);

  if (typeof data.draft !== 'boolean') throw new GuideError(file, '`draft` must be true or false');
  const guide: Guide = {
    slug,
    title: requireString(data, 'title', file),
    metaTitle: requireString(data, 'metaTitle', file),
    description: requireString(data, 'description', file),
    published: requireDate(data, 'published', file),
    updated: requireDate(data, 'updated', file),
    reviewedBy: requireString(data, 'reviewedBy', file),
    cause: parseCause(data.cause, file),
    draft: data.draft,
    faq: parseFaq(data.faq, file),
    body: content.trim(),
  };
  if (guide.updated < guide.published) throw new GuideError(file, '`updated` is earlier than `published`');
  // Drafts are work in progress: lengths are enforced once the guide is published.
  if (!guide.draft) {
    requireLength(guide.title, 'title', file);
    requireLength(guide.metaTitle, 'metaTitle', file);
    requireLength(guide.description, 'description', file);
    if (!guide.body) throw new GuideError(file, 'the body is empty');
  }
  return guide;
}

let cache: Guide[] | null = null;

/** Every guide file, drafts included, most recently updated first. Read once per production process. */
function loadGuides(): Guide[] {
  if (cache && process.env.NODE_ENV === 'production') return cache;
  const files = fs.existsSync(GUIDES_DIR)
    ? fs.readdirSync(GUIDES_DIR).filter((f) => f.endsWith('.md')).sort()
    : [];
  cache = files
    .map(parseGuide)
    .sort((a, b) => b.updated.localeCompare(a.updated) || a.slug.localeCompare(b.slug));
  return cache;
}

/** Guides to render: published ones, plus drafts when {@link previewDrafts} is on. */
export function getAllGuides(): Guide[] {
  return loadGuides().filter((g) => !g.draft || previewDrafts());
}

/** Published guides only, whatever the preview switch: sitemap and footer. */
export function getPublishedGuides(): Guide[] {
  return loadGuides().filter((g) => !g.draft);
}

export function hasPublishedGuides(): boolean {
  return getPublishedGuides().length > 0;
}

/**
 * Long French date of a guide (« 28 janvier 2027 »). Front matter dates are calendar days: read and
 * formatted in UTC so that no time zone shifts them by one day.
 */
export function formatGuideDate(format: ReturnType<typeof createFormatter>, date: string): string {
  return format.dateTime(new Date(`${date}T00:00:00Z`), { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' });
}

/** A renderable guide by slug (see {@link getAllGuides}), or `undefined`. */
export function getGuide(slug: string): Guide | undefined {
  return getAllGuides().find((g) => g.slug === slug);
}
