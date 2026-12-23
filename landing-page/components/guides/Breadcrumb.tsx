import { Fragment } from 'react';
import { Link } from '@/i18n/navigation';

export interface BreadcrumbItem {
  label: string;
  /** Omitted on the last item: the current page. */
  href?: string;
}

/**
 * Breadcrumb trail, on the mockup's `.breadcrumb` classes (`.sep`, `.current`). Its structured data
 * counterpart (`BreadcrumbList`) is built by the page with the same items.
 */
export function Breadcrumb({ items, label }: { items: BreadcrumbItem[]; label: string }) {
  return (
    <nav className="breadcrumb" aria-label={label}>
      {items.map((item, i) => (
        <Fragment key={item.label}>
          {i > 0 && <span className="sep" aria-hidden="true">›</span>}
          {item.href ? (
            <Link href={item.href}>{item.label}</Link>
          ) : (
            <span className="current" aria-current="page">{item.label}</span>
          )}
        </Fragment>
      ))}
    </nav>
  );
}
