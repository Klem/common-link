import { setRequestLocale } from 'next-intl/server';
import { pageMetadata } from '@/lib/seo';
import { OFFICIAL_PROFILES } from '@/lib/constants';
import { ORGANIZATION } from '@/lib/jsonLd';
import { JsonLd } from '@/components/seo/JsonLd';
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
  ...ORGANIZATION,
  description: "CommonLink est une plateforme française de dons en ligne pour les associations. Les paiements effectués depuis la plateforme sont publiés sur la page de la campagne, avec leur montant.",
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
      <JsonLd data={organizationJsonLd} />
      <Hero />
      <Why />
      <Campaigns />
      <AssoTeaser />
      <Trust />
      <Partners />
    </main>
  );
}
