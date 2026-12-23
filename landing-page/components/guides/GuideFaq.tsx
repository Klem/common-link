import { Fragment } from 'react';
import type { GuideFaqItem } from '@/lib/guides';

/**
 * Questions and answers of a guide's front matter. The `FAQPage` structured data is built from the
 * same items: Google requires the marked-up text to be the displayed text.
 */
export function GuideFaq({ title, items }: { title: string; items: GuideFaqItem[] }) {
  return (
    <>
      <h2>{title}</h2>
      {items.map((item) => (
        <Fragment key={item.question}>
          <h3>{item.question}</h3>
          <p>{item.answer}</p>
        </Fragment>
      ))}
    </>
  );
}
