import { Fragment } from 'react';
import { notFound } from 'next/navigation';
import { getFormatter, getTranslations, setRequestLocale } from 'next-intl/server';
import { Link } from '@/i18n/navigation';
import { pageMetadata } from '@/lib/seo';
import { formatGuideDate, getAllGuides, hasPublishedGuides } from '@/lib/guides';
import { Breadcrumb } from '@/components/guides/Breadcrumb';

export async function generateMetadata({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  // Only drafts (local preview): nothing here may be indexed.
  return pageMetadata({ locale, namespace: 'metadata.guides', path: '/guides', noindex: !hasPublishedGuides() });
}

/**
 * Guides index, on the legal pages' template (`.legal-hero`, `.legal-body`). Answers 404 as long as
 * no guide is published, so that an empty section is never indexed nor linked.
 */
export default async function GuidesPage({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  setRequestLocale(locale);

  const guides = getAllGuides();
  if (guides.length === 0) notFound();

  const t = await getTranslations({ locale, namespace: 'guides' });
  const format = await getFormatter({ locale });

  return (
    <main>
      <div className="legal-page">
        <div className="legal-hero">
          <div className="max-w">
            <Breadcrumb label={t('breadcrumbLabel')} items={[{ label: t('home'), href: '/' }, { label: t('title') }]} />
            <h1>{t('title')}</h1>
            <p className="legal-meta">{t('intro')}</p>
          </div>
        </div>

        <div className="legal-body">
          {guides.map((guide) => (
            <Fragment key={guide.slug}>
              <h2>
                <Link href={`/guides/${guide.slug}`} className="legal-link">{guide.title}</Link>
              </h2>
              <p>{guide.description}</p>
              <p className="legal-meta">
                {t('updatedOn', { date: formatGuideDate(format, guide.updated) })}
                {guide.draft && ` · ${t('draft')}`}
              </p>
            </Fragment>
          ))}
        </div>
      </div>
    </main>
  );
}
