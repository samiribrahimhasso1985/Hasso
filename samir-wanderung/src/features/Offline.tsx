/**
 * OFFLINE MAP MANAGER
 * SELECT REGION → DETAIL LEVEL → ESTIMATE SIZE → DOWNLOAD → VERIFY PACKAGE → READY
 *
 * A package is built by the SSBN server from licensed sources (OpenFreeMap vector tiles, Terrarium DEM,
 * OSM trail data from PostGIS, an OSM foot-routing graph, a search index, map styles/fonts) and then
 * downloaded file by file into the device's Origin Private File System, with resumable HTTP Range
 * requests and SHA-256 verification. Nothing here relies on the browser HTTP cache or a service worker.
 */
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { GeoJSONSource, MapMouseEvent } from 'maplibre-gl';
import { useI18n, type TKey } from '../core/i18n';
import { api, isStandalone } from '../core/api';
import { useOfflineMode } from '../core/useModes';
import { MapView } from '../ui/MapView';
import { Btn, Empty, ErrorBox, Glass } from '../ui/components';
import { Journeys, PackagesDb, Regions, type OfflinePackageRecord, type OfflineRegion } from '../engines/storage/db';
import { deletePackage, downloadPackage, opfsAvailable, pauseDownload, storageBreakdown, verifyPackage, type DownloadState } from '../engines/offline/packageStore';
import { getActivePackageId, setActivePackageId } from '../engines/offline/localMap';
import { deleteRegion } from '../engines/offline/OfflineEngine';
import type { MapEngine } from '../engines/map/MapEngine';

type Level = 'basic' | 'standard' | 'detailed';
type Ring = [number, number][];
interface Estimate {
  level: Level; levelLabel: string; areaKm2: number; maxAreaKm2: number; allowed: boolean;
  tiles: { vector: number; dem: number }; zoom: { vector: number; dem: number };
  bytes: { vector: number; dem: number; trailsGraphSearch: number; assets: number; total: number };
  method: string; warning: string | null;
}
interface BuildInfo { id: string; progress: { step: string; done: number; total: number; error?: string } | null; manifest: unknown; building: boolean }
interface Country { code: string; name: string; data_timestamp: string | null; bbox: { coordinates: Ring[] } | null }

const STEPS: TKey[] = ['offline.step.select', 'offline.step.level', 'offline.step.estimate', 'offline.step.download', 'offline.step.verify', 'offline.step.ready'];
const LEVELS: { id: Level; label: string; desc: string }[] = [
  { id: 'basic', label: 'Basic', desc: 'Map z≤12 · terrain z≤10 · ≤ 20,000 km²' },
  { id: 'standard', label: 'Standard', desc: 'Map z≤14 · terrain z≤12 · ≤ 3,000 km²' },
  { id: 'detailed', label: 'Detailed', desc: 'Map z≤14 · terrain z≤13 · ≤ 800 km²' },
];
export const fmtBytes = (b: number | null | undefined) => b == null ? '?' : b >= 1e9 ? `${(b / 1e9).toFixed(2)} GB` : b >= 1e6 ? `${(b / 1e6).toFixed(1)} MB` : `${Math.max(0, Math.round(b / 1e3))} kB`;
const closeRing = (r: Ring): Ring => (r.length && (r[0][0] !== r.at(-1)![0] || r[0][1] !== r.at(-1)![1]) ? [...r, r[0]] : r);
const bboxRing = ([w, s, e, n]: [number, number, number, number]): Ring => [[w, s], [e, s], [e, n], [w, n], [w, s]];

export default function Offline() {
  const { t } = useI18n();
  const [offline] = useOfflineMode();
  const [engine, setEngine] = useState<MapEngine | null>(null);
  const [drawMode, setDrawMode] = useState<'none' | 'rect' | 'poly'>('none');
  const [draft, setDraft] = useState<Ring>([]);
  const [ring, setRing] = useState<Ring | null>(null);
  const [level, setLevel] = useState<Level>('standard');
  const [name, setName] = useState('');
  const [est, setEst] = useState<Estimate | null>(null);
  const [estErr, setEstErr] = useState<unknown>(null);
  const [build, setBuild] = useState<BuildInfo | null>(null);
  const [dl, setDl] = useState<DownloadState | null>(null);
  const [err, setErr] = useState<unknown>(null);
  const [pkgs, setPkgs] = useState<OfflinePackageRecord[]>([]);
  const [storage, setStorage] = useState<Awaited<ReturnType<typeof storageBreakdown>> | null>(null);
  const [journeyCount, setJourneyCount] = useState(0);
  const [legacy, setLegacy] = useState<OfflineRegion[]>([]);
  const [countries, setCountries] = useState<Country[]>([]);
  const [notes, setNotes] = useState<Record<string, string>>({});
  const [activeId, setActive] = useState(getActivePackageId());
  const [readyId, setReadyId] = useState<string | null>(null);
  const alive = useRef(true);
  const [builder, setBuilder] = useState<{ available: boolean; missing: string[] } | null>(null);

  const refresh = useCallback(async () => {
    const [p, s, j, l] = await Promise.all([PackagesDb.list(), storageBreakdown().catch(() => null), Journeys.list(), Regions.list()]);
    if (!alive.current) return;
    setPkgs(p.sort((a, b) => b.createdAt.localeCompare(a.createdAt))); setStorage(s); setJourneyCount(j.length); setLegacy(l);
  }, []);
  useEffect(() => { alive.current = true; refresh(); return () => { alive.current = false; }; }, [refresh]);
  useEffect(() => {
    if (offline) return;
    // Android standalone mode has no SSBN server: packages can only be built by a configured server.
    if (isStandalone()) { setBuilder({ available: false, missing: ['SSBN server'] }); return; }
    api<{ builder: { available: boolean; missing: string[] } }>('/api/offline/capabilities').then((r) => setBuilder(r.builder)).catch(() => setBuilder(null));
  }, [offline]);
  useEffect(() => { if (!offline) api<{ countries: Country[] }>('/api/trails-db/countries').then((r) => setCountries(r.countries)).catch(() => setCountries([])); }, [offline]);

  // ---- Map layers: selection, draft, coverage of downloaded packages
  useEffect(() => {
    if (!engine) return;
    const m = engine.map;
    const empty = { type: 'FeatureCollection', features: [] } as GeoJSON.FeatureCollection;
    for (const id of ['ssbn-coverage', 'ssbn-sel', 'ssbn-draft']) if (!m.getSource(id)) m.addSource(id, { type: 'geojson', data: empty });
    if (!m.getLayer('ssbn-coverage-fill')) {
      m.addLayer({ id: 'ssbn-coverage-fill', type: 'fill', source: 'ssbn-coverage', paint: { 'fill-color': '#14d3c8', 'fill-opacity': 0.08 } });
      m.addLayer({ id: 'ssbn-coverage-line', type: 'line', source: 'ssbn-coverage', paint: { 'line-color': '#14d3c8', 'line-width': 1.5, 'line-dasharray': [2, 2] } });
      m.addLayer({ id: 'ssbn-sel-fill', type: 'fill', source: 'ssbn-sel', paint: { 'fill-color': '#f5b342', 'fill-opacity': 0.12 } });
      m.addLayer({ id: 'ssbn-sel-line', type: 'line', source: 'ssbn-sel', paint: { 'line-color': '#f5b342', 'line-width': 2.5 } });
      m.addLayer({ id: 'ssbn-draft-line', type: 'line', source: 'ssbn-draft', paint: { 'line-color': '#f5b342', 'line-width': 2, 'line-dasharray': [1, 1] } });
      m.addLayer({ id: 'ssbn-draft-pt', type: 'circle', source: 'ssbn-draft', paint: { 'circle-radius': 4, 'circle-color': '#f5b342' } });
    }
  }, [engine]);
  useEffect(() => {
    const src = engine?.map.getSource('ssbn-coverage') as GeoJSONSource | undefined;
    src?.setData({ type: 'FeatureCollection', features: pkgs.filter((p) => p.status === 'ready').map((p) => ({ type: 'Feature', properties: { name: p.name }, geometry: p.manifest.polygon })) });
  }, [engine, pkgs]);
  useEffect(() => {
    (engine?.map.getSource('ssbn-sel') as GeoJSONSource | undefined)?.setData({ type: 'FeatureCollection', features: ring ? [{ type: 'Feature', properties: {}, geometry: { type: 'Polygon', coordinates: [ring] } }] : [] });
  }, [engine, ring]);
  useEffect(() => {
    const feats: GeoJSON.Feature[] = draft.map((c) => ({ type: 'Feature', properties: {}, geometry: { type: 'Point', coordinates: c } }));
    if (draft.length > 1) feats.push({ type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: draft } });
    (engine?.map.getSource('ssbn-draft') as GeoJSONSource | undefined)?.setData({ type: 'FeatureCollection', features: feats });
  }, [engine, draft]);

  // ---- Drawing
  useEffect(() => {
    if (!engine || drawMode === 'none') return;
    const m = engine.map; m.getCanvas().style.cursor = 'crosshair';
    const onClick = (e: MapMouseEvent) => {
      const p: [number, number] = [+e.lngLat.lng.toFixed(6), +e.lngLat.lat.toFixed(6)];
      setDraft((d) => {
        if (drawMode === 'rect' && d.length === 1) {
          const [a] = d; setRing(bboxRing([Math.min(a[0], p[0]), Math.min(a[1], p[1]), Math.max(a[0], p[0]), Math.max(a[1], p[1])]));
          setDrawMode('none'); return [];
        }
        return d.length >= 199 ? d : [...d, p];
      });
    };
    m.on('click', onClick);
    return () => { m.off('click', onClick); m.getCanvas().style.cursor = ''; };
  }, [engine, drawMode]);
  const finishPolygon = () => { if (draft.length >= 3) setRing(closeRing(draft)); setDraft([]); setDrawMode('none'); };
  const useView = () => { if (engine) { setRing(bboxRing(engine.bounds())); setDraft([]); setDrawMode('none'); } };
  const clearSel = () => { setRing(null); setDraft([]); setDrawMode('none'); setEst(null); };

  // ---- Estimate (server computes tile counts for the exact polygon and level)
  useEffect(() => {
    setEst(null); setEstErr(null);
    if (!ring || offline) return;
    const ctl = new AbortController();
    const h = setTimeout(() => api<Estimate>('/api/offline/estimate', { method: 'POST', body: { polygon: { type: 'Polygon', coordinates: [ring] }, level }, signal: ctl.signal }).then(setEst).catch((e) => { if ((e as Error).name !== 'AbortError') setEstErr(e); }), 250);
    return () => { clearTimeout(h); ctl.abort(); };
  }, [ring, level, offline]);

  // ---- Build on server, then download to device
  const runDownload = async (serverId: string) => {
    setErr(null); setReadyId(null);
    try {
      const rec = await downloadPackage(serverId, (s) => alive.current && setDl(s));
      setReadyId(rec.id);
      if (!getActivePackageId()) { setActivePackageId(rec.id); setActive(rec.id); }
    } catch (e) { if ((e as Error).name !== 'AbortError') setErr(e); }
    finally { if (alive.current) setDl(null); refresh(); }
  };
  const startBuild = async () => {
    if (!ring || !est?.allowed) return;
    if (est.warning && !confirm(`${est.warning}\n${fmtBytes(est.bytes.total)}`)) return;
    setErr(null); setReadyId(null);
    try {
      const pkgName = name.trim() || `SSBN ${LEVELS.find((l) => l.id === level)!.label} · ${new Date().toLocaleDateString()}`;
      const r = await api<{ id: string }>('/api/offline/packages', { method: 'POST', body: { name: pkgName, polygon: { type: 'Polygon', coordinates: [ring] }, level } });
      setBuild({ id: r.id, progress: { step: 'queued', done: 0, total: 0 }, manifest: null, building: true });
      for (;;) {
        await new Promise((res) => setTimeout(res, 1500));
        if (!alive.current) return;
        const i = await api<BuildInfo>(`/api/offline/packages/${r.id}`);
        setBuild(i);
        if (i.progress?.step === 'failed') throw new Error(i.progress.error ?? 'build_failed');
        if (i.progress?.step === 'done' && i.manifest) break;
      }
      setBuild(null);
      await runDownload(r.id);
    } catch (e) { setErr(e); setBuild(null); }
  };

  const step = readyId ? 5 : dl?.status === 'verifying' ? 4 : dl || build ? 3 : est ? 2 : ring ? 1 : 0;
  const totalStorage = useMemo(() => storage ? Object.values(storage.categories).reduce((a, b) => a + b, 0) : 0, [storage]);
  const canDownload = !!ring && !!est?.allowed && !build && !dl && !offline && opfsAvailable() && builder?.available !== false;

  return (
    <div className="flex flex-col lg:flex-row lg:h-screen">
      <aside className="lg:w-[440px] p-3 md:p-4 space-y-3 order-2 lg:order-1 lg:overflow-y-auto scrollbar-thin">
        <Glass className="p-4 space-y-3">
          <h1 className="font-display text-xl text-white">{t('offline.manager')}</h1>
          <ol className="flex flex-wrap gap-1 text-[10px] tracking-wide" aria-label="Workflow" data-testid="offline-steps">
            {STEPS.map((k, i) => <li key={k} aria-current={i === step ? 'step' : undefined} className={`px-2 py-1 rounded-full border ${i < step ? 'border-aqua-500/40 text-aqua-300' : i === step ? 'border-amber-300 text-amber-200' : 'border-white/10 text-slate-500'}`}>{i + 1}. {t(k).toUpperCase()}</li>)}
          </ol>
          {!opfsAvailable() && <p className="text-xs text-red-300">This browser has no Origin Private File System — offline packages cannot be stored here.</p>}
          {offline && <p className="text-xs text-amber-200" role="status">{t('offline.needOnline')}</p>}
          {!offline && builder && !builder.available && <p className="text-xs text-amber-200" role="status" data-testid="builder-unavailable">{t('offline.builderUnavailable').replace('{m}', builder.missing.join(', '))}</p>}

          {/* 1. SELECT REGION */}
          <section aria-label={t('offline.step.select')} className="space-y-2">
            <div className="flex flex-wrap gap-1">
              <Btn variant="chip" onClick={useView} disabled={!engine}>{t('offline.sel.view')}</Btn>
              <Btn variant="chip" className={drawMode === 'rect' ? 'is-active' : ''} onClick={() => { setDraft([]); setDrawMode('rect'); }} disabled={!engine}>▭ {t('offline.sel.rect')}</Btn>
              <Btn variant="chip" className={drawMode === 'poly' ? 'is-active' : ''} onClick={() => { setDraft([]); setDrawMode('poly'); }} disabled={!engine}>⬠ {t('offline.sel.poly')}</Btn>
              {drawMode === 'poly' && <Btn variant="chip" onClick={finishPolygon} disabled={draft.length < 3}>✓ {t('offline.sel.finish')}</Btn>}
              {(ring || draft.length > 0) && <Btn variant="chip" onClick={clearSel}>✕ {t('offline.sel.clear')}</Btn>}
            </div>
            {drawMode !== 'none' && <p className="text-[11px] text-slate-400">{t(drawMode === 'rect' ? 'offline.sel.hintRect' : 'offline.sel.hintPoly')}</p>}
            {countries.length > 0 && (
              <label className="text-xs flex items-center gap-2">{t('offline.country')}
                <select className="field w-auto" defaultValue="" onChange={(e) => { const c = countries.find((x) => x.code === e.target.value); const r = c?.bbox?.coordinates[0]; if (r && engine) { const xs = r.map((p) => p[0]), ys = r.map((p) => p[1]); engine.map.fitBounds([[Math.min(...xs), Math.min(...ys)], [Math.max(...xs), Math.max(...ys)]], { padding: 20 }); } }}>
                  <option value="" disabled>—</option>{countries.map((c) => <option key={c.code} value={c.code}>{c.name} ({c.code})</option>)}
                </select>
              </label>
            )}
            <p className="text-[11px] text-slate-500">Whole countries exceed the per-package limit; zoom in and draw the hiking area you need.</p>
          </section>

          {/* 2. DETAIL LEVEL */}
          <section aria-label={t('offline.step.level')} className="grid grid-cols-3 gap-1" role="radiogroup">
            {LEVELS.map((l) => (
              <button key={l.id} role="radio" aria-checked={level === l.id} onClick={() => setLevel(l.id)} data-testid={`level-${l.id}`}
                className={`text-start rounded-xl border p-2 ${level === l.id ? 'border-aqua-400 bg-aqua-500/10' : 'border-white/10 hover:border-white/30'}`}>
                <div className="text-sm text-white">{l.label}</div><div className="text-[10px] text-slate-400 leading-tight">{l.desc}</div>
              </button>))}
          </section>

          {/* 3. ESTIMATE */}
          {ring && !offline && (
            <section aria-label={t('offline.step.estimate')} className="text-xs space-y-1" data-testid="offline-estimate">
              {!est && !estErr && <p className="text-slate-400">…</p>}
              {estErr != null && <ErrorBox error={estErr} />}
              {est && <>
                <p className={est.allowed ? 'text-slate-200' : 'text-red-300'}>{est.areaKm2.toLocaleString()} km² {est.allowed ? '' : `> ${est.maxAreaKm2.toLocaleString()} km² — ${t('offline.tooBig')}`}</p>
                <p className="text-lg text-white font-display" data-testid="estimate-total">≈ {fmtBytes(est.bytes.total)}</p>
                <ul className="text-slate-400 grid grid-cols-2 gap-x-3">
                  <li>Map tiles: {est.tiles.vector.toLocaleString()} · {fmtBytes(est.bytes.vector)}</li>
                  <li>Terrain tiles: {est.tiles.dem.toLocaleString()} · {fmtBytes(est.bytes.dem)}</li>
                  <li>Trails/graph/search: {fmtBytes(est.bytes.trailsGraphSearch)}</li>
                  <li>Styles/fonts: {fmtBytes(est.bytes.assets)}</li>
                </ul>
                <p className="text-[10px] text-slate-500">Estimate: {est.method}. Real size is shown after the build.</p>
                {est.warning && <p className="text-amber-300">⚠ {est.warning}</p>}
                {storage?.quota != null && storage.usage != null && est.bytes.total > storage.quota - storage.usage && <p className="text-red-300">Not enough free browser storage ({fmtBytes(storage.quota - storage.usage)} available).</p>}
              </>}
            </section>
          )}

          <label className="block text-xs">{t('offline.name')}<input className="field mt-1" value={name} maxLength={80} onChange={(e) => setName(e.target.value)} placeholder="e.g. Schafberg & Wolfgangsee" /></label>

          {/* 4. DOWNLOAD */}
          <button className="w-full rounded-2xl py-3 font-display tracking-[0.2em] text-ink-950 bg-aqua-400 hover:bg-aqua-300 disabled:opacity-40 disabled:cursor-not-allowed" disabled={!canDownload} onClick={startBuild} data-testid="download-map">
            ⇣ {t('offline.downloadMap')}
          </button>
          {build && <div className="text-xs text-slate-300" data-testid="build-progress">{t('offline.building')}: {build.progress?.step}{build.progress?.total ? ` ${build.progress.done}/${build.progress.total}` : ''}
            {build.progress?.total ? <div className="h-1.5 mt-1 rounded bg-white/10 overflow-hidden"><div className="h-full bg-amber-300" style={{ width: `${(100 * build.progress.done) / build.progress.total}%` }} /></div> : null}</div>}
          {dl && (
            <div data-testid="dl-progress">
              <div className="h-2 rounded bg-white/10 overflow-hidden"><div className={`h-full ${dl.status === 'verifying' ? 'bg-amber-300' : 'bg-aqua-400'}`} style={{ width: `${(100 * dl.bytes) / (dl.total || 1)}%` }} /></div>
              <p className="text-xs text-slate-300 mt-1">{dl.status === 'verifying' ? t('offline.step.verify') : t('offline.progress')} · {dl.file} ({dl.fileIndex + 1}/{dl.fileCount}) · {fmtBytes(dl.bytes)} / {fmtBytes(dl.total)}</p>
              {dl.status === 'downloading' && <div className="flex gap-1 mt-1"><Btn variant="chip" onClick={() => pauseDownload(dl.id)}>❚❚ {t('offline.pause')}</Btn><Btn variant="danger" onClick={async () => { pauseDownload(dl.id); await deletePackage(dl.id); refresh(); }}>{t('common.cancel')}</Btn></div>}
            </div>
          )}
          {readyId && <p className="text-sm text-aqua-300" role="status" data-testid="package-ready">✓ {t('offline.step.ready')} — {pkgs.find((p) => p.id === readyId)?.name}</p>}
          {err != null && <ErrorBox error={err} />}
          <p className="text-[10px] text-slate-500">{t('offline.policy')}</p>
        </Glass>

        {/* Packages */}
        <Glass className="p-4">
          <h2 className="font-display text-white mb-2">{t('offline.packages')}</h2>
          {pkgs.length === 0 ? <Empty>{t('common.empty')}</Empty> : <ul className="divide-y divide-white/5" data-testid="package-list">{pkgs.map((p) => (
            <li key={p.id} className="py-2 text-sm space-y-1">
              <div className="flex justify-between gap-2"><span className="truncate text-white">{p.name}{activeId === p.id && <span className="ms-2 text-[10px] text-aqua-300">● {t('offline.active')}</span>}</span><span className="text-xs text-slate-400 shrink-0">{fmtBytes(p.totalBytes)}</span></div>
              <div className="text-[11px] text-slate-400">
                <span className={p.status === 'ready' ? 'text-aqua-300' : p.status === 'failed' ? 'text-red-300' : 'text-amber-300'}>{p.status}</span>
                {' · '}{p.manifest.levelLabel} · {p.manifest.areaKm2} km² · {p.manifest.counts.routes} routes · {p.manifest.counts.graphEdges.toLocaleString()} graph edges
                {p.status !== 'ready' && ` · ${fmtBytes(p.downloadedBytes)} done`}
                <br />OSM data: {p.manifest.countries.map((c) => `${c.code} ${c.osmDataTimestamp?.slice(0, 10) ?? '?'}`).join(', ') || '—'} · verified {p.verifiedAt ? new Date(p.verifiedAt).toLocaleString() : '—'}
                {p.error && <><br /><span className="text-red-300">{p.error}</span></>}
                {notes[p.id] && <><br /><span className="text-slate-200">{notes[p.id]}</span></>}
              </div>
              <div className="flex flex-wrap gap-1">
                <Btn variant="chip" onClick={() => { const [w, s, e, n] = p.manifest.bbox; engine?.map.fitBounds([[w, s], [e, n]], { padding: 30 }); }}>⌖ {t('offline.coverage')}</Btn>
                {p.status === 'ready' && activeId !== p.id && <Btn variant="chip" onClick={() => { setActivePackageId(p.id); setActive(p.id); }}>{t('offline.use')}</Btn>}
                {(p.status === 'paused' || p.status === 'failed' || p.status === 'downloading') && !dl && !offline && <Btn variant="chip" onClick={() => runDownload(p.id)}>▶ {t('offline.resume')}</Btn>}
                <Btn variant="chip" onClick={async () => { setNotes((n) => ({ ...n, [p.id]: '…' })); const r = await verifyPackage(p.id); setNotes((n) => ({ ...n, [p.id]: r.ok ? '✓ SHA-256 OK (all files)' : `✗ ${r.bad.join(', ')}` })); refresh(); }}>{t('offline.verify')}</Btn>
                {!offline && p.status === 'ready' && <Btn variant="chip" onClick={async () => { try { const r = await api<{ updateAvailable: boolean }>(`/api/offline/packages/${p.id}/update-check`); setNotes((n) => ({ ...n, [p.id]: r.updateAvailable ? t('offline.updateAvail') : t('offline.updateNone') })); } catch (e) { setNotes((n) => ({ ...n, [p.id]: String((e as Error).message) })); } }}>{t('offline.updateCheck')}</Btn>}
                <Btn variant="chip" onClick={async () => { if (confirm(t('offline.deleteConfirm'))) { await deletePackage(p.id); if (activeId === p.id) { setActivePackageId(null); setActive(null); } refresh(); } }}>✕</Btn>
              </div>
            </li>))}</ul>}
        </Glass>

        {/* Storage dashboard */}
        <Glass className="p-4 text-xs space-y-1" data-testid="storage-dashboard">
          <h2 className="font-display text-white text-sm mb-1">{t('offline.dashboard')}</h2>
          {storage ? <>
            <p className="text-slate-200">Offline maps: <b>{fmtBytes(totalStorage)}</b> in {storage.packages.filter((p) => p.status === 'ready').length} ready package(s)</p>
            <ul className="grid grid-cols-2 gap-x-3 text-slate-400">
              <li>Vector map: {fmtBytes(storage.categories.vector)}</li><li>Terrain (DEM): {fmtBytes(storage.categories.terrain)}</li>
              <li>Trail database: {fmtBytes(storage.categories.trails)}</li><li>Routing graph: {fmtBytes(storage.categories.graph)}</li>
              <li>Search index: {fmtBytes(storage.categories.search)}</li><li>Styles/fonts: {fmtBytes(storage.categories.assets)}</li>
              <li>Imagery: {fmtBytes(storage.categories.imagery)} (not licensed for offline)</li>
            </ul>
            <p className="text-slate-400">Browser storage used: {fmtBytes(storage.usage)} / quota {fmtBytes(storage.quota)} · available {storage.quota != null && storage.usage != null ? fmtBytes(storage.quota - storage.usage) : '?'} · persistent: {storage.persisted ? 'yes' : 'no (browser may evict under pressure)'}</p>
            <p className="text-slate-400">Last package update: {pkgs[0]?.updatedAt ? new Date(pkgs[0].updatedAt).toLocaleString() : '—'} · Journeys stored: {journeyCount} (never deleted with map packages)</p>
          </> : <p className="text-slate-500">…</p>}
        </Glass>

        {legacy.length > 0 && (
          <Glass className="p-4 text-xs">
            <h2 className="text-slate-300 mb-1">{t('offline.legacy')}</h2>
            <ul>{legacy.map((r) => <li key={r.id} className="flex justify-between gap-2 py-0.5"><span className="truncate">{r.name}</span><span>{fmtBytes(r.bytes)} <button className="btn btn-chip text-[10px]" onClick={async () => { await deleteRegion(r); refresh(); }}>✕</button></span></li>)}</ul>
          </Glass>
        )}
      </aside>
      <div className="lg:flex-1 shrink-0 order-1 lg:order-2 h-[50vh] lg:h-auto">
        <MapView className="h-full" center={[13.43439, 47.77614]} zoom={9} pitch={0} mode="flat" onReady={setEngine} />
      </div>
    </div>
  );
}
