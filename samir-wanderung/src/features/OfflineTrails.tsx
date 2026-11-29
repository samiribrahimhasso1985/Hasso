/** Trail explorer in OFFLINE MODE: routes and trail network from the downloaded package (trails.geojson.gz), DEM profile from the package. */
import { useEffect, useMemo, useState } from 'react';
import type { GeoJSONSource } from 'maplibre-gl';
import { useI18n } from '../core/i18n';
import { MapView } from '../ui/MapView';
import { Btn, ElevationProfile, Empty, Glass, Stat } from '../ui/components';
import { cumulativeDistances, resample, type LngLat } from '../engines/route/geo';
import { elevationStats } from '../engines/route/stats';
import { activePackage, localElevation } from '../engines/offline/localMap';
import { readGzipJson } from '../engines/offline/packageStore';
import { download, toGPX } from '../engines/gps/gpx';
import type { MapEngine } from '../engines/map/MapEngine';
import type { OfflinePackageRecord } from '../engines/storage/db';

interface Props { id: number; ref: string | null; name: string | null; layer: 'route' | 'network'; network?: string; length_m?: number; clipped?: boolean; is_continuous?: boolean; max_sac_scale?: string | null; osmc?: string | null; highway?: string; sac_scale?: string | null }
type F = GeoJSON.Feature<GeoJSON.LineString | GeoJSON.MultiLineString, Props>;
const lines = (g: F['geometry']): LngLat[][] => (g.type === 'LineString' ? [g.coordinates as LngLat[]] : (g.coordinates as LngLat[][]));

export default function OfflineTrails() {
  const { t } = useI18n();
  const [pkg, setPkg] = useState<OfflinePackageRecord | null | undefined>(undefined);
  const [fc, setFc] = useState<F[]>([]);
  const [q, setQ] = useState('');
  const [sel, setSel] = useState<F | null>(null);
  const [profile, setProfile] = useState<{ d: number; h: number | null }[] | null>(null);
  const [engine, setEngine] = useState<MapEngine | null>(null);

  useEffect(() => { activePackage().then(async (p) => { setPkg(p); if (p) setFc((await readGzipJson<{ features: F[] }>(p.id, 'trails.geojson.gz')).features); }); }, []);
  const routes = useMemo(() => fc.filter((f) => f.properties.layer === 'route' && (!q || `${f.properties.name ?? ''} ${f.properties.ref ?? ''}`.toLowerCase().includes(q.toLowerCase())))
    .sort((a, b) => (b.properties.length_m ?? 0) - (a.properties.length_m ?? 0)), [fc, q]);

  useEffect(() => {
    if (!engine || !fc.length) return;
    const m = engine.map;
    if (!m.getSource('pkg-trails')) {
      m.addSource('pkg-trails', { type: 'geojson', data: { type: 'FeatureCollection', features: fc } });
      m.addSource('pkg-sel', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
      m.addLayer({ id: 'pkg-network', type: 'line', source: 'pkg-trails', filter: ['==', ['get', 'layer'], 'network'], paint: { 'line-color': '#c9a46a', 'line-width': 1, 'line-opacity': 0.7 } });
      m.addLayer({ id: 'pkg-routes', type: 'line', source: 'pkg-trails', filter: ['==', ['get', 'layer'], 'route'], paint: { 'line-color': '#e0457b', 'line-width': 2.2, 'line-opacity': 0.85 } });
      m.addLayer({ id: 'pkg-sel', type: 'line', source: 'pkg-sel', paint: { 'line-color': '#14d3c8', 'line-width': 5 } });
    }
  }, [engine, fc]);

  const select = async (f: F) => {
    setSel(f); setProfile(null);
    (engine?.map.getSource('pkg-sel') as GeoJSONSource | undefined)?.setData({ type: 'FeatureCollection', features: [f] });
    const longest = lines(f.geometry).sort((a, b) => b.length - a.length)[0];
    if (engine && longest?.length) engine.fitLine(longest, { padding: 60 });
    if (!pkg || !longest) return;
    const s = resample(longest, 150); const z = pkg.manifest.zoom.dem[1];
    const hs = await Promise.all(s.coords.map(([lon, lat]) => localElevation(pkg.id, lon, lat, z).catch(() => null)));
    setProfile(s.dists.map((d, i) => ({ d, h: hs[i] == null ? null : Math.round(hs[i]!) })));
  };

  if (pkg === null) return <div className="page"><Glass className="p-4 text-sm text-amber-100">{t('offline.noPackage')}</Glass></div>;
  const st = profile ? elevationStats(profile) : null;
  const p = sel?.properties;
  const geomKm = sel ? lines(sel.geometry).reduce((a, l) => a + (cumulativeDistances(l).at(-1) ?? 0), 0) / 1000 : 0;

  return (
    <div className="flex flex-col lg:flex-row lg:h-screen">
      <aside className="lg:w-[420px] p-3 md:p-4 space-y-3 order-2 lg:order-1 lg:overflow-y-auto scrollbar-thin">
        <Glass className="p-4 space-y-2">
          <h1 className="font-display text-xl text-white">{t('nav.trails')} <span className="badge text-amber-200">{t('offline.modeOn')}</span></h1>
          <p className="text-xs text-slate-400">{pkg?.name} · {routes.length} OSM hiking route relations inside the downloaded area · © OpenStreetMap contributors (ODbL)</p>
          <input className="field" placeholder="Name or ref…" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search routes" />
          {routes.length === 0 ? <Empty>{t('common.empty')}</Empty> : (
            <ul className="divide-y divide-white/5 max-h-[40vh] overflow-y-auto scrollbar-thin" data-testid="offline-trails">
              {routes.map((f) => <li key={f.properties.id}><button className={`w-full text-start py-1.5 text-sm ${sel?.properties.id === f.properties.id ? 'text-aqua-300' : 'text-slate-200'}`} onClick={() => select(f)}>
                {f.properties.name ?? f.properties.ref ?? `relation ${f.properties.id}`} <span className="text-[11px] text-slate-500">{f.properties.network} · {((f.properties.length_m ?? 0) / 1000).toFixed(1)} km</span></button></li>)}
            </ul>)}
        </Glass>
        {sel && p && (
          <Glass className="p-4 space-y-2" data-testid="offline-trail-detail">
            <h2 className="font-display text-white">{p.name ?? p.ref ?? `relation ${p.id}`}</h2>
            <div className="grid grid-cols-2 gap-2">
              <Stat label="Network" value={p.network ?? '–'} />
              <Stat label="Ref" value={p.ref ?? '–'} />
              <Stat label="Full length (OSM)" value={`${((p.length_m ?? 0) / 1000).toFixed(1)} km`} />
              <Stat label="Inside package" value={`${geomKm.toFixed(1)} km`} note={p.clipped ? 'clipped at package boundary' : undefined} />
              <Stat label="Max SAC scale" value={p.max_sac_scale ?? '–'} />
              <Stat label="Continuity" value={p.is_continuous ? 'continuous' : 'gaps in OSM'} />
              {st && <Stat label="Ascent / descent" value={`${st.ascent} / ${st.descent} m`} note="package DEM" />}
            </div>
            {profile && <ElevationProfile samples={profile} />}
            <p className="text-[11px] text-slate-500">OSM relation/{p.id}. Elevation sampled offline from the package DEM (Terrarium, z{pkg?.manifest.zoom.dem[1]}).</p>
            <Btn onClick={() => download(`ssbn-route-${p.id}.gpx`, toGPX({ name: p.name ?? p.ref ?? String(p.id), route: lines(sel.geometry).sort((a, b) => b.length - a.length)[0] }), 'application/gpx+xml')}>GPX</Btn>
          </Glass>
        )}
      </aside>
      <div className="lg:flex-1 shrink-0 order-1 lg:order-2 h-[50vh] lg:h-auto"><MapView className="h-full" zoom={12} pitch={40} onReady={setEngine} /></div>
    </div>
  );
}
