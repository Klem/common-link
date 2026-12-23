import { setRequestLocale } from 'next-intl/server';
import { pageMetadata } from '@/lib/seo';
import { Tarifs } from '@/components/sections/Tarifs';

export async function generateMetadata({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  return pageMetadata({ locale, namespace: 'metadata.tarifs', path: '/tarifs' });
}

export default async function TarifsPage({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  setRequestLocale(locale);

  return (
    <main>
      <Tarifs />
    </main>
  );
}
