import { useEffect, useRef, useState, type ReactNode } from 'react';
import { MapEngine, webglSupported, type MapMode } from '../engines/map/MapEngine';
import { useI18n } from '../core/i18n';
import { useStore } from '../core/store';
import type { LngLat } from '../engines/route/geo';
import { useOfflineMode, useTheme } from '../core/useModes';
import { setUserOfflineMode } from '../core/offlineMode';
import { autoStyle, NoOfflinePackageError } from '../engines/map/autoStyle';

/**
 * React wrapper around MapEngine. Creates one map per mount and destroys it on unmount
 * (removes WebGL context, listeners and markers).
 */
export function MapView({ onReady, className = '', center, zoom, pitch, mode = 'terrain', preserveDrawingBuffer, children, showControls = true }: {
  onReady?: (e: MapEngine) => void | (() => void); className?: string; center?: LngLat; zoom?: number; pitch?: number; mode?: MapMode;
  preserveDrawingBuffer?: boolean; children?: ReactNode; showControls?: boolean;
}) {
  const ref = useRef<HTMLDivElement>(null);
  const engineRef = useRef<MapEngine | null>(null);
  const { t } = useI18n();
  const { settings } = useStore();
  const [terrainErr, setTerrainErr] = useState(false);
  const [noGl] = useState(() => !webglSupported());
  const [m, setM] = useState<MapMode>(mode);
  const [offline] = useOfflineMode();
  const [theme] = useTheme();
  const [offlineState, setOfflineState] = useState<'none' | 'nopkg' | string>('none');
  const [suggestOffline, setSuggestOffline] = useState(false);

  useEffect(() => {
    if (noGl || !ref.current) return;
    let engine: MapEngine | null = null;
    let cleanup: void | (() => void);
    let alive = true;
    (async () => {
      // OFFLINE: render only from a downloaded, verified package (OPFS) — never from the network.
      let o: Awaited<ReturnType<typeof autoStyle>>;
      try { o = await autoStyle(center); } catch (e) { if (e instanceof NoOfflinePackageError) { if (alive) setOfflineState('nopkg'); return; } throw e; }
      if (!alive || !ref.current) return;
      setOfflineState(o.offline ? o.packageName ?? '' : 'none');
      engine = new MapEngine({ container: ref.current, center: o.center, zoom, pitch, preserveDrawingBuffer, lowPower: settings.lowPower, style: o.style, offline: o.offline, theme: o.theme });
      engineRef.current = engine;
      engine.setTerrainErrorHandler(() => setTerrainErr(true));
      if (!o.offline) {
        // Device says "online" but the map cannot load (no internet behind Wi-Fi, captive portal…):
        // if a downloaded package exists, offer Offline Mode instead of showing an empty map.
        // Style may still come from the HTTP cache, so count load errors (style, tiles, terrain) instead.
        const e0 = engine; let errors = 0; let asked = false;
        const check = async () => {
          if (!alive || asked) return; asked = true;
          const { PackagesDb } = await import('../engines/storage/db');
          if (alive && (await PackagesDb.list()).some((p) => p.status === 'ready')) setSuggestOffline(true);
        };
        e0.map.on('error', () => { if (++errors >= 3) void check(); });
        setTimeout(() => { if (!e0.map.isStyleLoaded()) void check(); }, 10000);
      }
      await engine.ready();
      if (!alive) return;
      engine.setMode(settings.lowPower ? 'flat' : mode === 'satellite' && offline ? 'terrain' : mode);
      cleanup = onReady?.(engine);
    })().catch((e) => { console.error(e); if (alive) setOfflineState('error'); });
    return () => { alive = false; if (typeof cleanup === 'function') cleanup(); engine?.destroy(); engineRef.current = null; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [noGl, offline, theme]);

  const setMode = (x: MapMode) => { setM(x); engineRef.current?.setMode(x); };

  if (noGl) return <div className={`map-fallback relative ${className}`}><p>{t('map.webglMissing')}</p>{children}</div>;
  return (
    <div className={`${/\b(absolute|fixed)\b/.test(className) ? '' : 'relative '}${className}`}>
      <div ref={ref} className="absolute inset-0" data-testid="map" />
      {showControls && (
        <div className="absolute top-3 end-3 z-10 flex flex-col gap-1.5">
          <div className="glass p-1 flex flex-col gap-1" role="group" aria-label="Map mode">
            {(offline ? ['terrain', 'flat'] as MapMode[] : ['terrain', 'satellite', 'flat'] as MapMode[]).map((x) => (
              <button key={x} className={`btn btn-chip text-xs ${m === x ? 'is-active' : ''}`} aria-pressed={m === x} onClick={() => setMode(x)}>
                {x === 'terrain' ? t('map.mode.terrain') : x === 'satellite' ? t('map.mode.satellite') : '2D'}
              </button>
            ))}
          </div>
          <div className="glass p-1 flex flex-col gap-1">
            <button className="btn btn-chip" aria-label={t('map.zoomIn')} onClick={() => engineRef.current?.map.zoomIn()}>＋</button>
            <button className="btn btn-chip" aria-label={t('map.zoomOut')} onClick={() => engineRef.current?.map.zoomOut()}>－</button>
            <button className="btn btn-chip" aria-label={t('map.fullscreen')} onClick={() => ref.current?.parentElement?.requestFullscreen?.()}>⛶</button>
          </div>
        </div>
      )}
      {!offline && suggestOffline && <div className="absolute inset-x-3 top-14 z-20 glass p-3 text-xs text-amber-100 flex items-center gap-2" role="alert" data-testid="suggest-offline">
        <span className="flex-1">{t('offline.suggest')}</span>
        <button className="btn btn-chip" data-testid="suggest-offline-on" onClick={() => setUserOfflineMode(true)}>{t('offline.modeOn')}</button></div>}
      {offline && offlineState === 'nopkg' && <div className="absolute inset-0 z-10 grid place-items-center p-6 text-center bg-ink-950/80" data-testid="offline-no-package"><div className="glass p-4 max-w-sm text-sm text-amber-100">{t('offline.noPackage')}</div></div>}
      {offline && offlineState === 'error' && <div className="absolute inset-0 z-10 grid place-items-center p-6 text-center bg-ink-950/80"><div className="glass p-4 max-w-sm text-sm text-red-200">{t('offline.packageError')}</div></div>}
      {offline && offlineState !== 'none' && offlineState !== 'nopkg' && offlineState !== 'error' && <div className="absolute top-3 start-3 z-10 glass px-2 py-1 text-[11px] text-amber-200" data-testid="offline-map-badge">● {t('offline.modeOn')} · {offlineState}</div>}
      {terrainErr && <div className="absolute bottom-10 start-3 z-10 glass px-3 py-2 text-xs text-amber-200">{t('map.terrainMissing')}</div>}
      {children}
    </div>
  );
}
