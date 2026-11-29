import { lazy, Suspense, useCallback, useEffect, useRef, useState } from 'react';
import { useOfflineMode } from '../core/useModes';
import type { GeoJSONSource, MapLayerMouseEvent } from 'maplibre-gl';
import { useI18n, type TKey } from '../core/i18n';
import { useStore } from '../core/store';
import { MapView } from '../ui/MapView';
import { Btn, ElevationProfile, Empty, ErrorBox, Glass, Spinner, Stat } from '../ui/components';
import { api, apiUrl, ApiError } from '../core/api';
import { cumulativeDistances, type LngLat } from '../engines/route/geo';
import { elevationStats, estimateDifficulty, hikingTimeHours } from '../engines/route/stats';
import { Journeys, uid } from '../engines/storage/db';
import type { MapEngine } from '../engines/map/MapEngine';
import type { Route } from '../engines/route/types';

interface CountryStat { code: string; name: string; routes: number; continuous: number; by_network: Record<string, number> | null; network: Record<string, { km: number; segments: number }> | null; data_timestamp: string | null; imported_at: string | null; bbox: { coordinates: number[][][] } | null }
interface Source { id: string; provider: string; dataset: string; license: string; attribution: string; terms_url: string; version: string }
interface RouteItem { id: number; name: string | null; ref: string | null; network: string | null; countries: string[]; length_m: number; is_continuous: boolean; parts: number; gap_count: number; missing_ways: number; max_sac_scale: string | null; difficulty: string }
interface RouteDetail extends RouteItem { operator: string | null; osmc_symbol: string | null; route_from: string | null; route_to: string | null; roundtrip: string | null; distance_tag: string | null; website: string | null; description: string | null; member_ways: number; member_relations: number; max_gap_m: number; osm_timestamp: string | null; osm_url: string; geometry: { type: 'MultiLineString'; coordinates: LngLat[][] }; source: Source | null; official_overlap_m: { official_class: string; m: number }[]; validation: Record<string, unknown> }
interface Profile { dem_source: string; samples: [number, number | null][]; ascent_m: number | null; descent_m: number | null; min_m: number | null; max_m: number | null; coverage: number }

const NET_COLOR: Record<string, string> = { iwn: '#ff5f6d', nwn: '#ffb347', rwn: '#38d9ff', lwn: '#a3e635', none: '#94a3b8' };
const NET_LABEL: Record<string, string> = { iwn: 'International (iwn)', nwn: 'National (nwn)', rwn: 'Regional (rwn)', lwn: 'Local (lwn)', none: 'No network tag' };

/** Europe Hiking Explorer: OSM route relations + trail network + official swisstopo trails from the PostGIS database. */
const OfflineTrails = lazy(() => import('./OfflineTrails'));
export default function TrailExplorer() {
  const [offline] = useOfflineMode();
  return offline ? <Suspense fallback={<Spinner />}><OfflineTrails /></Suspense> : <TrailExplorerOnline />;
}

function TrailExplorerOnline() {
  const { t, fmt } = useI18n();
  const { go, setActiveJourney, param } = useStore();
  const [engine, setEngine] = useState<MapEngine | null>(null);
  const [meta, setMeta] = useState<{ countries: CountryStat[]; sources: Source[] } | null>(null);
  const [metaErr, setMetaErr] = useState<unknown>(null);
  const [country, setCountry] = useState<'DE' | 'AT' | 'CH'>((['DE', 'AT', 'CH'].includes(param ?? '') ? param : 'CH') as 'DE' | 'AT' | 'CH');
  const [f, setF] = useState({ q: '', network: '', difficulty: '', minKm: '', maxKm: '', continuous: false, inView: false });
  const [list, setList] = useState<{ total: number; items: RouteItem[] } | null>(null);
  const [offset, setOffset] = useState(0);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<unknown>(null);
  const [sel, setSel] = useState<RouteDetail | null>(null);
  const [prof, setProf] = useState<Profile | null>(null);
  const [profBusy, setProfBusy] = useState(false);
  const reqId = useRef(0);

  useEffect(() => { api<{ countries: CountryStat[]; sources: Source[] }>('/api/trails-db/countries').then(setMeta).catch(setMetaErr); }, []);

  const search = useCallback(async (off = 0) => {
    const id = ++reqId.current; setBusy(true); setErr(null);
    const p = new URLSearchParams({ country, limit: '25', offset: String(off) });
    if (f.q) p.set('q', f.q); if (f.network) p.set('network', f.network); if (f.difficulty) p.set('difficulty', f.difficulty);
    if (f.minKm) p.set('minKm', f.minKm); if (f.maxKm) p.set('maxKm', f.maxKm); if (f.continuous) p.set('continuous', 'true');
    if (f.inView && engine) p.set('bbox', engine.bounds().map((x) => x.toFixed(5)).join(','));
    try { const r = await api<{ total: number; items: RouteItem[] }>(`/api/trails-db/routes?${p}`); if (id === reqId.current) { setList(r); setOffset(off); } }
    catch (e) { if (id === reqId.current) setErr(e); } finally { if (id === reqId.current) setBusy(false); }
  }, [country, f, engine]);
  useEffect(() => { const h = setTimeout(() => search(0), 300); return () => clearTimeout(h); }, [search]);

  // Vector tiles from PostGIS: routes (by network), raw trail network (z12+), official swisstopo trails (z10+).
  useEffect(() => {
    if (!engine) return;
    const m = engine.map;
    const tiles = `${location.origin}${apiUrl('/api/trails-db/tiles/{z}/{x}/{y}.mvt').replace(location.origin, '')}`;
    if (!m.getSource('trails-db')) {
      m.addSource('trails-db', { type: 'vector', tiles: [tiles.startsWith('http') ? tiles : location.origin + tiles], minzoom: 5, maxzoom: 15, attribution: '© OpenStreetMap contributors (ODbL) · swisstopo' });
      m.addLayer({ id: 'tdb-network', type: 'line', source: 'trails-db', 'source-layer': 'network', minzoom: 12, paint: { 'line-color': ['match', ['get', 'kind'], 'track', '#8b7355', 'footway', '#cbd5e1', '#e2e8f0'], 'line-width': 1, 'line-opacity': 0.55, 'line-dasharray': [2, 1] } });
      m.addLayer({ id: 'tdb-official', type: 'line', source: 'trails-db', 'source-layer': 'official', minzoom: 10, paint: { 'line-color': ['match', ['get', 'official_class'], 'Wanderweg', '#f5c400', 'Bergwanderweg', '#e4002b', 'Alpinwanderweg', '#2b7bd6', '#f5c400'], 'line-width': 2, 'line-opacity': 0.8 } });
      m.addLayer({ id: 'tdb-routes', type: 'line', source: 'trails-db', 'source-layer': 'routes', layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': ['match', ['get', 'network'], 'iwn', NET_COLOR.iwn, 'nwn', NET_COLOR.nwn, 'rwn', NET_COLOR.rwn, 'lwn', NET_COLOR.lwn, NET_COLOR.none], 'line-width': ['interpolate', ['linear'], ['zoom'], 6, 1.2, 12, 2.5, 15, 4], 'line-opacity': 0.9 } });
      m.addSource('tdb-selected', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
      m.addLayer({ id: 'tdb-selected-glow', type: 'line', source: 'tdb-selected', paint: { 'line-color': '#14d3c8', 'line-width': 12, 'line-blur': 8, 'line-opacity': 0.6 } });
      m.addLayer({ id: 'tdb-selected', type: 'line', source: 'tdb-selected', paint: { 'line-color': '#e9fffd', 'line-width': 3.5 } });
      m.on('click', 'tdb-routes', (e: MapLayerMouseEvent) => { const id = e.features?.[0]?.properties?.id; if (id) open(Number(id)); });
      m.on('mouseenter', 'tdb-routes', () => (m.getCanvas().style.cursor = 'pointer'));
      m.on('mouseleave', 'tdb-routes', () => (m.getCanvas().style.cursor = ''));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [engine]);

  // Fly to the selected country.
  useEffect(() => {
    const c = meta?.countries.find((x) => x.code === country);
    if (!engine || !c?.bbox) return;
    const ring = c.bbox.coordinates[0];
    engine.map.fitBounds([[Math.min(...ring.map((p) => p[0])), Math.min(...ring.map((p) => p[1]))], [Math.max(...ring.map((p) => p[0])), Math.max(...ring.map((p) => p[1]))]], { padding: 30, duration: 1500, pitch: 0 });
  }, [engine, meta, country]);

  const open = async (id: number) => {
    setSel(null); setProf(null); setErr(null);
    try {
      const d = await api<RouteDetail>(`/api/trails-db/routes/${id}`); setSel(d);
      (engine?.map.getSource('tdb-selected') as GeoJSONSource | undefined)?.setData({ type: 'Feature', properties: {}, geometry: d.geometry });
      engine?.fitLine(d.geometry.coordinates.flat(), { padding: 60, pitch: 55 });
      setProfBusy(true);
      api<Profile>(`/api/trails-db/routes/${id}/profile`).then(setProf).catch(() => setProf(null)).finally(() => setProfBusy(false));
    } catch (e) { setErr(e); }
  };

  /** Cinematic mode needs one continuous line: use the reconstructed geometry if continuous, else the longest part (stated in the UI). */
  const toCinematic = async () => {
    if (!sel) return;
    const parts = sel.geometry.coordinates;
    const coords = parts.length === 1 ? parts[0] : parts.reduce((a, b) => (cumulativeDistances(b).at(-1)! > cumulativeDistances(a).at(-1)! ? b : a));
    const cum = cumulativeDistances(coords);
    const total = cum.at(-1)!;
    // Elevation from the DEM profile when it covers the same single line; else unknown.
    const elevation = prof && parts.length === 1 ? prof.samples.map(([d, h]) => ({ d: Math.min(d, total), h })) : [{ d: 0, h: null }, { d: total, h: null }];
    const st = elevationStats(elevation);
    const route: Route = { id: `osm${sel.id}`, label: 'main', coords, cum, distanceKm: total / 1000, valhallaTimeS: 0, elevation, ascent: st.ascent, descent: st.descent, minEle: st.min, maxEle: st.max,
      elevationCoverage: st.coverage, hikingHours: hikingTimeHours(total / 1000, st.ascent, st.descent), difficulty: estimateDifficulty({ distanceKm: total / 1000, ascentM: st.ascent, maxSac: sel.max_sac_scale ? ['hiking', 'mountain_hiking', 'demanding_mountain_hiking', 'alpine_hiking', 'demanding_alpine_hiking', 'difficult_alpine_hiking'].indexOf(sel.max_sac_scale) + 1 : null }),
      maxSac: null, surfaces: [], waypointDistances: [0, total], maneuvers: [], provider: 'valhalla', computedAt: new Date().toISOString() };
    const j = await Journeys.put({ id: uid('j'), kind: 'planned', name: `${sel.name ?? sel.ref ?? 'OSM route'} (OSM relation ${sel.id})${parts.length > 1 ? ' — longest continuous part' : ''}`, createdAt: new Date().toISOString(), route });
    setActiveJourney(j); go('cinematic');
  };

  const c = meta?.countries.find((x) => x.code === country);
  const total = (k: string) => c?.network?.[k]?.km ?? 0;

  return (
    <div className="flex flex-col lg:flex-row lg:h-screen">
      <aside className="lg:w-[440px] p-3 md:p-4 space-y-3 order-2 lg:order-1 lg:overflow-y-auto scrollbar-thin">
        <Glass className="p-4 space-y-3">
          <h1 className="font-display text-xl text-white">{t('nav.trails')}</h1>
          <div className="flex gap-1" role="tablist" aria-label="Country">
            {(['DE', 'AT', 'CH'] as const).map((cc) => <button key={cc} role="tab" aria-selected={country === cc} data-testid={`country-${cc}`} className={`btn btn-chip ${country === cc ? 'is-active' : ''}`} onClick={() => { setCountry(cc); setSel(null); }}>{cc === 'DE' ? 'Deutschland' : cc === 'AT' ? 'Österreich' : 'Schweiz'}</button>)}
          </div>
          {metaErr != null && (metaErr instanceof ApiError && metaErr.code === 'trail_db_unavailable' ? <p className="text-sm text-amber-200" role="alert">The trail database is not available on this server (PostgreSQL/PostGIS not configured). See docs/DATA_IMPORT_REPORT.md.</p> : <ErrorBox error={metaErr} />)}
          {c && (
            <div className="grid grid-cols-2 gap-2 text-xs" data-testid="country-stats">
              <Stat label="Hiking route relations" value={c.routes.toLocaleString()} note={`${c.continuous.toLocaleString()} continuous geometry`} />
              <Stat label="Path / footway network" value={`${(total('path') + total('footway')).toLocaleString()} km`} note="OSM ways — not verified routes" />
              {c.code === 'CH' && <Stat label="Official signed trails" value={`${(total('official_wanderweg') + total('official_bergwanderweg') + total('official_alpinwanderweg')).toLocaleString()} km`} note="swisstopo swissTLM3D" />}
              <Stat label="OSM data as of" value={c.data_timestamp ? new Date(c.data_timestamp).toLocaleString() : '–'} />
            </div>
          )}
        </Glass>
        <Glass className="p-3 space-y-2">
          <input className="field" placeholder="Search name or reference (e.g. E5, Via Alpina, 02)" value={f.q} onChange={(e) => setF({ ...f, q: e.target.value })} aria-label="Search routes" data-testid="trail-search" />
          <div className="grid grid-cols-2 gap-2 text-xs">
            <select className="field" value={f.network} onChange={(e) => setF({ ...f, network: e.target.value })} aria-label="Network"><option value="">All networks</option>{['iwn', 'nwn', 'rwn', 'lwn', 'none'].map((n) => <option key={n} value={n}>{NET_LABEL[n]}</option>)}</select>
            <select className="field" value={f.difficulty} onChange={(e) => setF({ ...f, difficulty: e.target.value })} aria-label={t('planner.difficulty')}><option value="">All difficulties</option>{['easy', 'moderate', 'hard', 'alpine', 'unknown'].map((d) => <option key={d} value={d}>{d === 'unknown' ? 'No sac_scale data' : t(`planner.diff.${d}` as TKey)}</option>)}</select>
            <input className="field" type="number" min={0} placeholder="min km" value={f.minKm} onChange={(e) => setF({ ...f, minKm: e.target.value })} aria-label="Minimum km" />
            <input className="field" type="number" min={0} placeholder="max km" value={f.maxKm} onChange={(e) => setF({ ...f, maxKm: e.target.value })} aria-label="Maximum km" />
          </div>
          <div className="flex flex-wrap gap-3 text-xs">
            <label className="flex items-center gap-1"><input type="checkbox" checked={f.continuous} onChange={(e) => setF({ ...f, continuous: e.target.checked })} /> continuous geometry only</label>
            <label className="flex items-center gap-1"><input type="checkbox" checked={f.inView} onChange={(e) => setF({ ...f, inView: e.target.checked })} /> in map view</label>
          </div>
          <p className="text-[10px] text-slate-500">Difficulty = highest OSM <code>sac_scale</code> on member ways (mapper data, estimate — not an official rating).</p>
        </Glass>
        {err != null && <ErrorBox error={err} />}
        {sel ? (
          <Glass className="p-4 space-y-2" as="section" aria-label="Route details" data-testid="trail-detail">
            <Btn variant="chip" onClick={() => setSel(null)}>←</Btn>
            <h2 className="font-display text-lg text-white">{sel.name ?? sel.ref ?? `Relation ${sel.id}`}</h2>
            <div className="flex flex-wrap gap-1 text-[10px]">
              {sel.ref && <span className="badge border-white/20">ref {sel.ref}</span>}
              <span className="badge" style={{ borderColor: NET_COLOR[sel.network ?? 'none'], color: NET_COLOR[sel.network ?? 'none'] }}>{NET_LABEL[sel.network ?? 'none'] ?? sel.network}</span>
              <span className="badge border-white/20">{sel.countries.join(' · ')}</span>
              <span className="badge border-aqua-400/50 text-aqua-300">OSM route=hiking relation</span>
            </div>
            <div className="grid grid-cols-2 gap-2">
              <Stat label={t('planner.distance')} value={`${fmt(sel.length_m / 1000, 1)} km`} note="sum of reconstructed geometry" />
              <Stat label={t('planner.difficulty')} value={sel.difficulty === 'unknown' ? t('common.unknown') : t(`planner.diff.${sel.difficulty}` as TKey)} note={sel.max_sac_scale ? `sac_scale ${sel.max_sac_scale}` : 'no sac_scale tags'} />
              <Stat label="Geometry" value={sel.is_continuous ? '✓ continuous' : `${sel.parts} parts`} note={`${sel.gap_count} gaps${sel.gap_count ? ` (max ${sel.max_gap_m} m)` : ''} · ${sel.missing_ways} missing ways`} />
              <Stat label="Members" value={`${sel.member_ways} ways`} note={sel.member_relations ? `${sel.member_relations} sub-relations` : undefined} />
              {prof && <><Stat label={t('planner.ascent')} value={prof.ascent_m != null ? `${prof.ascent_m} m` : t('common.unknown')} note="DEM" /><Stat label={t('planner.maxEle')} value={prof.max_m != null ? `${prof.max_m} m` : t('common.unknown')} note={`min ${prof.min_m ?? '?'} m`} /></>}
            </div>
            {(sel.route_from || sel.route_to) && <p className="text-xs text-slate-300">{sel.route_from} → {sel.route_to}</p>}
            {sel.official_overlap_m?.length > 0 && <p className="text-xs text-yellow-200">Overlaps official swisstopo trails: {sel.official_overlap_m.map((o) => `${o.official_class} ${(o.m / 1000).toFixed(1)} km`).join(' · ')}</p>}
            {profBusy ? <Spinner label="DEM profile…" /> : prof ? <ElevationProfile samples={prof.samples.map(([d, h]) => ({ d, h }))} height={90} /> : <p className="text-xs text-slate-500">{t('planner.profile')}: {t('common.unknown')}</p>}
            {prof && <p className="text-[10px] text-slate-500">{prof.dem_source} · coverage {Math.round(prof.coverage * 100)}%{sel.parts > 1 ? ' · profile spans all parts in order (gaps not interpolated)' : ''}</p>}
            {sel.distance_tag && <p className="text-[10px] text-slate-500">Mapper "distance" tag: {sel.distance_tag} (unverified)</p>}
            <div className="flex flex-wrap gap-2">
              <a className="btn btn-ghost" href={apiUrl(`/api/trails-db/routes/${sel.id}/export.gpx`)} data-testid="dl-gpx">GPX</a>
              <a className="btn btn-ghost" href={apiUrl(`/api/trails-db/routes/${sel.id}/export.geojson`)} data-testid="dl-geojson">GeoJSON</a>
              <a className="btn btn-ghost" href={apiUrl(`/api/trails-db/routes/${sel.id}/export.gpkg`)}>GeoPackage</a>
              <Btn variant="primary" onClick={toCinematic} data-testid="trail-cinematic">▶ {t('nav.cinematic')}</Btn>
            </div>
            {!sel.is_continuous && <p className="text-[11px] text-amber-200">This route's OSM geometry is not one continuous line. Cinematic mode uses its longest continuous part only; no gaps are bridged with invented geometry.</p>}
            <p className="text-[10px] text-slate-500">Source: <a className="underline" href={sel.osm_url} target="_blank" rel="noreferrer">OSM relation {sel.id}</a> · {sel.source?.attribution} · {sel.source?.license}{sel.osm_timestamp ? ` · last edited ${new Date(sel.osm_timestamp).toLocaleDateString()}` : ''}. A mapped route is not proof that a trail is open or safe.</p>
          </Glass>
        ) : (
          <Glass className="p-2" data-testid="trail-results">
            <div className="flex justify-between px-2 py-1 text-xs text-slate-400"><span>{list ? `${list.total.toLocaleString()} routes` : ''}</span>{busy && <Spinner />}</div>
            {list && list.items.length === 0 ? <Empty>{t('common.empty')}</Empty> : (
              <ul className="divide-y divide-white/5">{list?.items.map((r) => (
                <li key={r.id}><button className="w-full text-start p-2 rounded-lg hover:bg-white/5" onClick={() => open(r.id)} data-testid="trail-item">
                  <div className="flex justify-between gap-2 text-sm"><span className="text-white truncate">{r.name ?? r.ref ?? `Relation ${r.id}`}</span><span className="text-xs shrink-0" style={{ color: NET_COLOR[r.network ?? 'none'] }}>{r.network ?? '–'}</span></div>
                  <div className="text-xs text-slate-400">{r.ref ? `${r.ref} · ` : ''}{fmt(r.length_m / 1000, 1)} km · {r.countries.join('/')} · {r.is_continuous ? 'continuous' : `${r.parts} parts`} · {r.difficulty}</div>
                </button></li>))}</ul>
            )}
            {list && list.total > offset + 25 && <div className="flex gap-2 p-2">{offset > 0 && <Btn onClick={() => search(offset - 25)}>←</Btn>}<Btn onClick={() => search(offset + 25)}>→ {offset + 26}–{Math.min(list.total, offset + 50)}</Btn></div>}
          </Glass>
        )}
        <Glass className="p-3 text-[11px] text-slate-400 space-y-1">
          <div className="flex flex-wrap gap-2">{Object.entries(NET_LABEL).map(([k, v]) => <span key={k} className="flex items-center gap-1"><span className="inline-block w-4 h-1 rounded" style={{ background: NET_COLOR[k] }} />{v}</span>)}</div>
          <div><span className="inline-block w-4 h-1 rounded bg-[#f5c400]" /> <span className="inline-block w-4 h-1 rounded bg-[#e4002b]" /> <span className="inline-block w-4 h-1 rounded bg-[#2b7bd6]" /> official swisstopo Wanderweg / Bergwanderweg / Alpinwanderweg (CH, zoom ≥ 10) · dashed grey: OSM path/footway/track network (zoom ≥ 12, not verified routes)</div>
          {meta?.sources.map((s) => <div key={s.id}>{s.attribution} — {s.license} ({s.dataset}, {s.version ? new Date(s.version).toLocaleDateString() : ''})</div>)}
        </Glass>
      </aside>
      <div className="lg:flex-1 shrink-0 order-1 lg:order-2 h-[55vh] lg:h-auto"><MapView className="h-full" center={[9.5, 47.3]} zoom={6} pitch={0} mode="terrain" onReady={setEngine} /></div>
    </div>
  );
}
