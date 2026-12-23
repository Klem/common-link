import { setRequestLocale } from 'next-intl/server';
import { pageMetadata, SITE_URL } from '@/lib/seo';
import { OFFICIAL_PROFILES } from '@/lib/constants';
import { Hero } from '@/components/sections/Hero';
import { Why } from '@/components/sections/Why';
import { Campaigns } from '@/components/sections/Campaigns';
import { AssoTeaser } from '@/components/sections/AssoTeaser';
import { Trust } from '@/components/sections/Trust';
import { Partners } from '@/components/sections/Partners';

export async function generateMetadata({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  return pageMetadata({ locale, namespace: 'metadata.landing', path: '/', absoluteTitle: true });
}

const organizationJsonLd = {
  '@context': 'https://schema.org',
  '@type': 'Organization',
  name: 'CommonLink',
  url: `${SITE_URL}/`,
  logo: `${SITE_URL}/logo-medium.png`,
  description: "Plateforme de dons qui publie chaque paiement effectué par les associations, avec son destinataire et son montant.",
  address: {
    '@type': 'PostalAddress',
    streetAddress: '1047 Chemin des Impiniers',
    postalCode: '06220',
    addressLocality: 'Vallauris',
    addressCountry: 'FR',
  },
  sameAs: OFFICIAL_PROFILES,
};

export default async function HomePage({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  setRequestLocale(locale);

  return (
    <main>
      <script
        type="application/ld+json"
        // eslint-disable-next-line react/no-danger
        dangerouslySetInnerHTML={{ __html: JSON.stringify(organizationJsonLd) }}
      />
      <Hero />
      <Why />
      <Campaigns />
      <AssoTeaser />
      <Trust />
      <Partners />
    </main>
  );
}
