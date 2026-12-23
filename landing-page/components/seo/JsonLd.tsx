import { serializeJsonLd } from '@/lib/jsonLd';

/** Structured data block (schema.org), serialized safely by {@link serializeJsonLd}. */
export function JsonLd({ data }: { data: object }) {
  return (
    <script
      type="application/ld+json"
      // eslint-disable-next-line react/no-danger
      dangerouslySetInnerHTML={{ __html: serializeJsonLd({ '@context': 'https://schema.org', ...data }) }}
    />
  );
}
