import { Suspense } from 'react';
import QontoConnectionPanel from '@/components/admin/QontoConnectionPanel';

/**
 * Curator "Qonto" page (`/admin/qonto`): CommonLink's own Qonto connection. Also the landing page of the API's OAuth
 * callback (`?qonto=connected|error`), read with `useSearchParams`, hence the Suspense boundary.
 */
export default function QontoPage() {
  return (
    <Suspense fallback={null}>
      <QontoConnectionPanel />
    </Suspense>
  );
}
