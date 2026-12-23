import type { Metadata } from 'next';
import { NextIntlClientProvider } from 'next-intl';
import { getMessages } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { routing } from '@/i18n/routing';
import { AuthProvider } from '@/providers/AuthProvider';
import { ConditionalGoogleOAuth } from '@/providers/ConditionalGoogleOAuth';
import { Toast } from '@/components/ui';
import { Nunito_Sans, Lora, Inter, Syne, DM_Sans } from 'next/font/google';
import '@/styles/globals.css';

const nunitoSans = Nunito_Sans({
  subsets: ['latin'],
  weight: ['400', '600', '700', '800', '900'],
  variable: '--font-nunito-sans',
});

const lora = Lora({
  subsets: ['latin'],
  weight: ['400', '500', '600'],
  style: ['italic'],
  variable: '--font-lora',
});

const inter = Inter({
  subsets: ['latin'],
  weight: ['300', '400', '500', '600', '700'],
  variable: '--font-inter',
});

const syne = Syne({
  subsets: ['latin'],
  weight: ['400', '600', '700'],
  variable: '--font-syne',
});

const dmSans = DM_Sans({
  subsets: ['latin'],
  weight: ['400', '500', '600'],
  variable: '--font-dm-sans',
});

export const metadata: Metadata = {
  // Makes the share image URL absolute, as social networks require. Same origin source as the GTM export
  // route; falls back to production.
  metadataBase: new URL(process.env.NEXT_PUBLIC_APP_URL || 'https://app.common-link.org'),
  title: 'CommonLink',
  description: 'Plateforme de philanthropie transparente',
  // Link previews (a donation page /lp shared on LinkedIn or WhatsApp): og:title and og:description are
  // filled by Next from each page's title and description. Same image as the landing page (public/).
  openGraph: {
    siteName: 'CommonLink',
    type: 'website',
    images: [
      {
        url: '/og-image.png',
        width: 1200,
        height: 630,
        alt: "CommonLink — La transparence sur l'usage des dons, euro par euro.",
      },
    ],
  },
  twitter: { card: 'summary_large_image' },
  // The app is never meant for search engines: only the landing page (www) is. Pages that set their own
  // `robots` (/lp, /embed, /report) stay noindex as well.
  robots: { index: false, follow: false },
};

interface LocaleLayoutProps {
  children: React.ReactNode;
  params: Promise<{ locale: string }>;
}

export default async function LocaleLayout({ children, params }: LocaleLayoutProps) {
  const { locale } = await params;

  if (!routing.locales.includes(locale as 'fr' | 'en')) {
    notFound();
  }

  const messages = await getMessages();

  return (
    <html lang={locale} className={`${nunitoSans.variable} ${lora.variable} ${inter.variable} ${syne.variable} ${dmSans.variable}`}>
      <body>
        <NextIntlClientProvider messages={messages}>
          <ConditionalGoogleOAuth>
            <AuthProvider>
              {children}
              <Toast />
            </AuthProvider>
          </ConditionalGoogleOAuth>
        </NextIntlClientProvider>
      </body>
    </html>
  );
}
