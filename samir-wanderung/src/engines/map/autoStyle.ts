/** Style options for a new MapEngine: online theme style, or (OFFLINE MODE) the local style of a downloaded package. */
import type { StyleSpecification } from 'maplibre-gl';
import { isOffline } from '../../core/offlineMode';
import { getTheme } from '../../core/useModes';
import type { LngLat } from '../route/geo';

export class NoOfflinePackageError extends Error { constructor() { super('no_offline_package'); } }

export async function autoStyle(center?: LngLat): Promise<{ style?: StyleSpecification; offline: boolean; theme: 'day' | 'night'; center?: LngLat; packageName?: string }> {
  const theme = getTheme();
  if (!isOffline()) return { offline: false, theme, center };
  const L = await import('../offline/localMap');
  const pkg = (await L.packageFor(center)) ?? (await L.activePackage());
  if (!pkg) throw new NoOfflinePackageError();
  const [w, s, e, n] = pkg.manifest.bbox;
  const c = !center || center[0] < w || center[0] > e || center[1] < s || center[1] > n ? [(w + e) / 2, (s + n) / 2] as LngLat : center;
  return { style: await L.offlineStyle(pkg, theme), offline: true, theme, center: c, packageName: pkg.name };
}
