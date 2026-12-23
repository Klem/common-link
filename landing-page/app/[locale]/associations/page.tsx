import { setRequestLocale } from 'next-intl/server';
import { pageMetadata } from '@/lib/seo';
import { AssociationHero } from '@/components/sections/AssociationHero';
import { AssociationTime } from '@/components/sections/AssociationTime';
import { AssociationChannel } from '@/components/sections/AssociationChannel';
import { AssociationDonors } from '@/components/sections/AssociationDonors';
import { AssociationAutonomy } from '@/components/sections/AssociationAutonomy';
import { AssociationCta } from '@/components/sections/AssociationCta';

export async function generateMetadata({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  return pageMetadata({ locale, namespace: 'metadata.associations', path: '/associations' });
}

export default async function AssociationsPage({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  setRequestLocale(locale);

  return (
    <main>
      <AssociationHero />
      <AssociationTime />
      <AssociationChannel />
      <AssociationDonors />
      <AssociationAutonomy />
      <AssociationCta />
    </main>
  );
}
