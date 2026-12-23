import { notFound } from 'next/navigation';
import { getFormatter, getTranslations, setRequestLocale } from 'next-intl/server';
import { guideMetadata, SITE_URL } from '@/lib/seo';
import { formatGuideDate, getAllGuides, getGuide } from '@/lib/guides';
import { ORGANIZATION } from '@/lib/jsonLd';
import { JsonLd } from '@/components/seo/JsonLd';
import { Breadcrumb } from '@/components/guides/Breadcrumb';
import { GuideBody } from '@/components/guides/GuideBody';
import { GuideFaq } from '@/components/guides/GuideFaq';
import { RelatedProjects } from '@/components/guides/RelatedProjects';

interface GuidePageProps {
  params: Promise<{ locale: string; slug: string }>;
}

/** Only the guides read at build time exist: any other slug is a 404. */
export const dynamicParams = false;

export function generateStaticParams() {
  return getAllGuides().map((guide) => ({ slug: guide.slug }));
}

export async function generateMetadata({ params }: GuidePageProps) {
  const { slug } = await params;
  const guide = getGuide(slug);
  if (!guide) notFound();
  return guideMetadata(guide);
}

/**
 * A guide (`content/guides/<slug>.md`), on the legal pages' template: breadcrumb, title, update date
 * and review statement, Markdown body, FAQ, related projects. Structured data: `BreadcrumbList`,
 * `Article`, and `FAQPage` when the guide has questions.
 */
export default async function GuidePage({ params }: GuidePageProps) {
  const { locale, slug } = await params;
  setRequestLocale(locale);

  const guide = getGuide(slug);
  if (!guide) notFound();

  const t = await getTranslations({ locale, namespace: 'guides' });
  const format = await getFormatter({ locale });
  const url = `${SITE_URL}/guides/${guide.slug}`;

  const breadcrumb = [
    { label: t('home'), href: '/' },
    { label: t('title'), href: '/guides' },
    { label: guide.title },
  ];

  return (
    <main>
      <JsonLd
        data={{
          '@type': 'BreadcrumbList',
          itemListElement: breadcrumb.map((item, i) => ({
            '@type': 'ListItem',
            position: i + 1,
            name: item.label,
            item: item.href ? `${SITE_URL}${item.href}` : url,
          })),
        }}
      />
      <JsonLd
        data={{
          '@type': 'Article',
          headline: guide.title,
          description: guide.description,
          datePublished: guide.published,
          dateModified: guide.updated,
          inLanguage: 'fr-FR',
          image: `${SITE_URL}/og-image.png`,
          author: ORGANIZATION,
          publisher: ORGANIZATION,
          mainEntityOfPage: url,
        }}
      />
      {guide.faq.length > 0 && (
        <JsonLd
          data={{
            '@type': 'FAQPage',
            mainEntity: guide.faq.map((item) => ({
              '@type': 'Question',
              name: item.question,
              acceptedAnswer: { '@type': 'Answer', text: item.answer },
            })),
          }}
        />
      )}

      <div className="legal-page">
        <div className="legal-hero">
          <div className="max-w">
            <Breadcrumb label={t('breadcrumbLabel')} items={breadcrumb} />
            <h1>{guide.title}</h1>
            <p className="legal-meta">
              {t('updatedOn', { date: formatGuideDate(format, guide.updated) })} · {guide.reviewedBy}
              {guide.draft && ` · ${t('draft')}`}
            </p>
          </div>
        </div>

        <div className="legal-body">
          <GuideBody markdown={guide.body} />
          {guide.faq.length > 0 && <GuideFaq title={t('faqTitle')} items={guide.faq} />}
          <RelatedProjects cause={guide.cause} />
        </div>
      </div>
    </main>
  );
}
