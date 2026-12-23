const createNextIntlPlugin = require('next-intl/plugin');

const withNextIntl = createNextIntlPlugin('./i18n/request.ts');

/** @type {import('next').NextConfig} */
const nextConfig = {
  // Guides are read from disk (`lib/guides.ts`) by their pages and by the footer of every page. A page
  // revalidated on Vercel (ISR, e.g. /projets) runs in a serverless function that only ships the files
  // traced for it: without this, the guides would vanish from it after the first revalidation.
  outputFileTracingIncludes: {
    '/**': ['./content/guides/**/*'],
  },
};

module.exports = withNextIntl(nextConfig);
