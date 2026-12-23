import { setRequestLocale } from 'next-intl/server';
import { pageMetadata } from '@/lib/seo';
import { DonorHero } from '@/components/sections/DonorHero';
import { DonorDemo } from '@/components/sections/DonorDemo';
import { DonorJourney } from '@/components/sections/DonorJourney';
import { DonorSteps } from '@/components/sections/DonorSteps';

export async function generateMetadata({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  return pageMetadata({ locale, namespace: 'metadata.donors', path: '/donateurs' });
}

export default async function DonorsPage({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  setRequestLocale(locale);

  return (
    <main>
      <DonorHero />
      <DonorDemo />
      <DonorJourney />
      <DonorSteps />
    </main>
  );
}
