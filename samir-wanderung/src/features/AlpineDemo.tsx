import { useEffect, useMemo, useRef, useState } from 'react';
import { useI18n, type TKey } from '../core/i18n';
import { useStore } from '../core/store';
import { MapView } from '../ui/MapView';
import { AttributionList, Btn, ElevationProfile, ErrorBox, Glass, PlaceSearch, Spinner, Stat } from '../ui/components';
import { WeatherPanel } from '../ui/WeatherPanel';
import { ALPINE_DEMOS, checkDemoPoints, validateDemoRoute, loadEuropeTrails, type AlpineDemo, type EuropeTrailSnapshot, type RouteValidation } from '../data/alpineDemo';
import { calculateRoutes, ROUTE_TYPES } from '../engines/route/RouteEngine';
import { formatDuration } from '../engines/route/stats';
import { CinematicJourney, type JourneyFrameInfo } from '../engines/animation/CinematicJourney';
import type { CameraMode } from '../engines/animation/controllers';
import type { PlaybackSnapshot } from '../engines/animation/PlaybackController';
import { Journeys, uid } from '../engines/storage/db';
import type { MapEngine } from '../engines/map/MapEngine';
import type { Place, Route, RouteType } from '../engines/route/types';
import { ApiError } from '../core/api';

const ERR_TEXT: Record<string, string> = {
  start_outside_demo_area: 'The start point is outside this demo area (max. 25 km). Demo routes never connect different destinations or countries.',
  destination_outside_demo_area: 'The destination is outside this demo area (max. 25 km).',
  invalid_coordinates: 'Invalid coordinates (WGS84 decimal degrees required).',
  no_route: 'Routing data unavailable: Valhalla found no foot/hiking path between these points.',
  route_does_not_reach_destination: 'Routing data unavailable: the nearest mapped path ends too far from the destination, so no route is shown.',
  route_does_not_start_at_start: 'Routing data unavailable: no mapped path near the start point.',
  route_leaves_demo_area: 'The computed route leaves the demo area and was rejected.',
  no_elevation: 'Elevation data unavailable for this route, so it is not shown as a verified hiking route.',
};

/** Alpine demo: Feldberg (DE), Oeschinensee (CH), Schafberg (AT) + Europe-wide real hiking trail layer. */
export default function AlpineDemoPage() {
  const { t, fmt } = useI18n();
  const { param, go, setActiveJourney, settings, setPlan } = useStore();
  const [demo, setDemo] = useState<AlpineDemo>(() => ALPINE_DEMOS.find((d) => d.id === param) ?? ALPINE_DEMOS[0]);
  const [engine, setEngine] = useState<MapEngine | null>(null);
  const [start, setStart] = useState<Place>(() => ({ name: demo.trailheads[0].name, coord: demo.trailheads[0].coord, origin: 'geocoder', detail: demo.trailheads[0].osm }));
  const [dest, setDest] = useState<Place>(() => ({ name: demo.name, coord: demo.destination, origin: 'atlas' }));
  const [type, setType] = useState<RouteType>('standard');
  const [route, setRoute] = useState<Route | null>(null);
  const [validation, setValidation] = useState<RouteValidation | null>(null);
  const [err, setErr] = useState<string | unknown>(null);
  const [busy, setBusy] = useState(false);
  const [picking, setPicking] = useState<'start' | 'dest' | null>(null);
  const cj = useRef<CinematicJourney | null>(null);
  const [snap, setSnap] = useState<PlaybackSnapshot | null>(null);
  const [info, setInfo] = useState<JourneyFrameInfo | null>(null);
  const [cam, setCam] = useState<CameraMode>('aerial');

  // Switch demo → reset everything to that demo's real trailhead and destination.
  const select = (d: AlpineDemo) => {
    setDemo(d); setRoute(null); setValidation(null); setErr(null);
    setStart({ name: d.trailheads[0].name, coord: d.trailheads[0].coord, origin: 'geocoder', detail: d.trailheads[0].osm });
    setDest({ name: d.name, coord: d.destination, origin: 'atlas' });
    engine?.flyTo(d.destination, 13, { pitch: 65, duration: settings.reducedMotion ? 0 : 2500 });
  };

  useEffect(() => {
    if (!engine) return;
    engine.clearMarkers();
    engine.addMarker(start.coord, 'start', 'A');
    engine.addMarker(dest.coord, 'end', 'B');
    if (!route) engine.setRoutes([]);
  }, [engine, start, dest, route]);

  useEffect(() => {
    if (!engine || !picking) return;
    engine.map.getCanvas().style.cursor = 'crosshair';
    const off = engine.onClick(({ lngLat }) => {
      const p: Place = { name: `${lngLat[1].toFixed(5)}, ${lngLat[0].toFixed(5)}`, coord: lngLat, origin: 'map' };
      picking === 'start' ? setStart(p) : setDest(p);
      setPicking(null); setRoute(null);
    });
    return () => { off(); engine.map.getCanvas().style.cursor = ''; };
  }, [engine, picking]);

  // Cinematic preview on this map (simulation of the validated route).
  useEffect(() => {
    if (!engine || !route) return;
    engine.setRoutes([route], route.id);
    const j = new CinematicJourney(engine, route, { reducedMotion: settings.reducedMotion });
    j.camera.setMode('aerial');
    cj.current = j; setCam('aerial');
    const off = j.playback.onUi((s) => { setSnap(s); setInfo(j.info); });
    return () => { off(); j.destroy(); cj.current = null; setSnap(null); };
  }, [engine, route, settings.reducedMotion]);

  const calculate = async () => {
    setErr(null); setRoute(null); setValidation(null);
    const pre = checkDemoPoints(demo, start.coord, dest.coord);
    if (pre) { setErr(pre); return; }
    setBusy(true);
    try {
      const rs = await calculateRoutes({ points: [start, dest], type, roundTrip: false });
      const v = validateDemoRoute(demo, rs[0], start.coord, dest.coord);
      setValidation(v);
      if (!v.ok) { setErr(v.reason!); return; }
      setRoute(rs[0]);
      engine?.fitLine(rs[0].coords, { padding: 60 });
    } catch (e) { setErr(e instanceof ApiError && e.code === 'no_route' ? 'no_route' : e); }
    finally { setBusy(false); }
  };

  const saveJourney = async () => {
    if (!route) return null;
    const j = await Journeys.put({ id: uid('j'), kind: 'planned', name: `${demo.name} (${demo.country}): ${start.name} → ${dest.name}`, createdAt: new Date().toISOString(), request: { points: [start, dest], type, roundTrip: false }, route });
    setActiveJourney(j); return j;
  };

  const errText = typeof err === 'string' ? ERR_TEXT[err] ?? err : null;
  const p = cj.current?.playback;

  return (
    <div className="page space-y-4">
      <header className="flex flex-wrap items-end justify-between gap-2">
        <div>
          <h1 className="font-display text-2xl text-white">{t('nav.alpine')}</h1>
          <p className="text-xs text-slate-400">Three real Alpine hiking destinations · WGS84 coordinates · routes from Valhalla on OpenStreetMap · DEM elevation</p>
        </div>
      </header>

      <div className="grid gap-3 md:grid-cols-3" role="list" aria-label="Alpine demo destinations">
        {ALPINE_DEMOS.map((d) => (
          <Glass key={d.id} as="section" className={`p-4 space-y-2 ${demo.id === d.id ? 'ring-1 ring-aqua-400' : ''}`} data-testid={`demo-card-${d.id}`} role="listitem">
            <div className="flex items-start justify-between gap-2">
              <div>
                <h2 className="font-display text-lg text-white">{d.name}</h2>
                <div className="text-xs text-slate-300">{d.country} · {d.region}</div>
              </div>
              <span className="badge border-aqua-400/50 text-aqua-300">{d.category}</span>
            </div>
            <div className="font-mono text-xs text-slate-400" dir="ltr">{d.destination[1].toFixed(6)}, {d.destination[0].toFixed(6)} (WGS84)</div>
            <div className="flex flex-wrap gap-2">
              <Btn variant={demo.id === d.id ? 'primary' : 'ghost'} onClick={() => select(d)} data-testid={`demo-select-${d.id}`}>{demo.id === d.id ? '✓ ' : ''}{t('common.open')}</Btn>
              <Btn onClick={() => go('world', `${d.destination[0]},${d.destination[1]},${d.name}`)} data-testid={`demo-globe-${d.id}`}>◍ Fly from globe</Btn>
            </div>
          </Glass>
        ))}
      </div>

      <div className="grid gap-4 lg:grid-cols-[400px_1fr]">
        <div className="space-y-3 order-2 lg:order-1">
          <Glass className="p-4 space-y-3" as="section" aria-label="Route">
            <h2 className="font-display text-white">{demo.name}: {t('planner.title')}</h2>
            <div>
              <div className="field-label">Real trailheads (OpenStreetMap)</div>
              <div className="flex flex-wrap gap-1">{demo.trailheads.map((th) => (
                <button key={th.osm} className={`btn btn-chip text-xs ${start.coord === th.coord ? 'is-active' : ''}`} onClick={() => { setStart({ name: th.name, coord: th.coord, origin: 'geocoder', detail: th.osm }); setRoute(null); }}>{th.name}</button>
              ))}</div>
            </div>
            <PlaceSearch id="demo-start" label={t('home.start')} value={start} onChange={(x) => { if (x) { setStart(x); setRoute(null); } }} onPickOnMap={() => setPicking('start')} />
            <PlaceSearch id="demo-dest" label={t('home.destination')} value={dest} onChange={(x) => { if (x) { setDest(x); setRoute(null); } }} onPickOnMap={() => setPicking('dest')} allowGps={false} />
            {picking && <p className="text-xs text-aqua-300" role="status">⌖ {t('planner.pickHint')}</p>}
            <select className="field" value={type} onChange={(e) => setType(e.target.value as RouteType)} aria-label={t('planner.routeType')}>
              {ROUTE_TYPES.map((x) => <option key={x} value={x}>{t(`planner.type.${x}` as TKey)}</option>)}
            </select>
            <Btn variant="primary" className="w-full" onClick={calculate} disabled={busy} data-testid="demo-calculate">{busy ? <Spinner label={t('planner.calculating')} /> : t('planner.calculate')}</Btn>
            {errText && <p className="text-sm text-amber-200 border border-amber-300/30 rounded-lg p-2" role="alert" data-testid="demo-error">{errText}{validation && !validation.ok && ` (start gap ${Math.round(validation.startGapM)} m, end gap ${Math.round(validation.endGapM)} m)`}</p>}
            {err != null && !errText && <ErrorBox error={err} onRetry={calculate} />}
          </Glass>

          {route && validation?.ok && (
            <Glass className="p-4 space-y-3" as="section" aria-label={t('planner.details')} data-testid="demo-route">
              <div className="flex items-center gap-2"><h2 className="font-display text-white">{t('planner.details')}</h2><span className="badge border-aqua-400/50 text-aqua-300">✓ validated</span></div>
              <div className="grid grid-cols-2 gap-2">
                <Stat label={t('planner.distance')} value={`${fmt(route.distanceKm, 2)} km`} />
                <Stat label={t('planner.duration')} value={formatDuration(route.hikingHours)} note={`${t('common.estimate')} (DIN 33466)`} />
                <Stat label={t('planner.ascent')} value={`${route.ascent} m`} />
                <Stat label={t('planner.descent')} value={`${route.descent} m`} />
                <Stat label={t('planner.minEle')} value={route.minEle != null ? `${route.minEle} m` : t('common.unknown')} />
                <Stat label={t('planner.maxEle')} value={route.maxEle != null ? `${route.maxEle} m` : t('common.unknown')} />
                <Stat label={t('planner.difficulty')} value={t(`planner.diff.${route.difficulty}` as TKey)} note={route.maxSac != null ? `OSM sac_scale max ${route.maxSac} · estimate` : 'estimate'} />
                <Stat label="Validation" value={`${Math.round(validation.endGapM)} m`} note="route end ↔ destination" />
              </div>
              <ElevationProfile samples={route.elevation} height={100} marker={info?.state.distance ?? null} />
              <p className="text-xs text-amber-200/90">{t('planner.safety')}</p>
            </Glass>
          )}
          <WeatherPanel coord={demo.destination} hours={route?.hikingHours ?? 4} />
        </div>

        <div className="order-1 lg:order-2 space-y-3">
          <Glass className="overflow-hidden">
            <MapView className="h-[55vh] lg:h-[62vh]" center={demo.destination} zoom={13} pitch={62} mode="terrain" onReady={setEngine} showControls={cam === 'free' || !route}>
              {route && <div className="absolute top-3 start-3 z-10"><span className="badge badge-sim" data-testid="demo-sim-label">{t('cine.label')}</span></div>}
            </MapView>
          </Glass>
          {route && (
            <Glass className="p-3 space-y-2" as="section" aria-label="Route preview">
              <div className="flex flex-wrap items-center gap-2">
                <span className="badge badge-sim">{t('cine.label')}</span>
                <Btn variant="primary" onClick={() => p?.toggle()} disabled={!snap} data-testid="demo-play">{snap?.playing ? `❚❚ ${t('cine.pause')}` : `▶ ${t('cine.play')}`}</Btn>
                <Btn onClick={() => p?.restart()} disabled={!snap}>↺</Btn>
                {(['aerial', 'follow', 'free'] as CameraMode[]).map((m) => (
                  <button key={m} className={`btn btn-chip text-xs ${cam === m ? 'is-active' : ''}`} aria-pressed={cam === m} data-testid={`demo-cam-${m}`} onClick={() => { setCam(m); cj.current?.setCameraMode(m); }}>{t(`cine.cam.${m}` as TKey)}</button>
                ))}
                <span className="text-xs text-slate-300 ms-auto" data-testid="demo-progress">{info ? Math.round((info.state.distance / route.cum.at(-1)!) * 100) : 0}% · {info ? fmt(info.remainingM / 1000, 2) : '–'} km</span>
              </div>
              <input type="range" className="w-full accent-aqua-400" min={0} max={snap?.duration ?? 1} step={0.05} value={snap?.time ?? 0} onChange={(e) => p?.seek(+e.target.value)} aria-label="Timeline" dir="ltr" />
              <div className="flex flex-wrap gap-2">
                <Btn onClick={async () => { await saveJourney(); go('cinematic'); }} data-testid="demo-open-cinematic">▶ {t('nav.cinematic')} (full screen)</Btn>
                <Btn variant="ghost" className="border-orange-400/50" onClick={async () => { await saveJourney(); go('live'); }} data-testid="demo-live">
                  <span className="badge badge-live">LIVE GPS</span> {t('live.title')}
                </Btn>
              </div>
              <p className="text-[11px] text-slate-400">{t('cine.notGps')} Live GPS navigation uses your real device position and is useful only on location at the trailhead.</p>
            </Glass>
          )}
          <Glass className="p-3"><AttributionList ids={['valhalla', 'nominatim', 'openfreemap', 'terrarium', 'openmeteo']} /></Glass>
        </div>
      </div>

      <EuropeTrails onPlan={(name, coord) => { setPlan((c) => { const pts = [...c.points]; pts[pts.length - 1] = { name, coord, origin: 'atlas' }; return { ...c, points: pts }; }); go('planner'); }} onGlobe={(name, coord) => go('world', `${coord[0]},${coord[1]},${name}`)} />
    </div>
  );
}

/** Europe-wide list of real hiking trails (Wikidata snapshot) with country filter. */
function EuropeTrails({ onPlan, onGlobe }: { onPlan: (n: string, c: [number, number]) => void; onGlobe: (n: string, c: [number, number]) => void }) {
  const [data, setData] = useState<EuropeTrailSnapshot | null>(null);
  const [country, setCountry] = useState('');
  const [q, setQ] = useState('');
  const [limit, setLimit] = useState(30);
  useEffect(() => { loadEuropeTrails().then(setData); }, []);
  const countries = useMemo(() => data ? [...new Set(data.items.flatMap((i) => i.countries))].sort() : [], [data]);
  const list = useMemo(() => (data?.items ?? []).filter((i) => (!country || i.countries.includes(country)) && (!q || i.name.toLowerCase().includes(q.toLowerCase()))), [data, country, q]);
  return (
    <Glass className="p-4 space-y-3" as="section" aria-label="Hiking trails in Europe" data-testid="europe-trails">
      <div className="flex flex-wrap items-end justify-between gap-2">
        <div>
          <h2 className="font-display text-lg text-white">Hiking trails across Europe {data && <span className="text-sm text-slate-400">({data.count} · {countries.length} countries)</span>}</h2>
          {data && <p className="text-[11px] text-slate-500">{data.source}. Snapshot {new Date(data.fetchedAt).toLocaleDateString()}. {data.note}</p>}
        </div>
        <div className="flex flex-wrap gap-2">
          <select className="field w-auto max-w-full" value={country} onChange={(e) => { setCountry(e.target.value); setLimit(30); }} aria-label="Country"><option value="">All countries</option>{countries.map((c) => <option key={c}>{c}</option>)}</select>
          <input className="field w-44" placeholder="Search" value={q} onChange={(e) => { setQ(e.target.value); setLimit(30); }} aria-label="Search trails" />
        </div>
      </div>
      {!data ? <Spinner /> : (
        <>
          <ul className="grid grid-cols-1 gap-1 sm:grid-cols-2 lg:grid-cols-3">{list.slice(0, limit).map((i) => (
            <li key={i.id} className="min-w-0 rounded-lg border border-white/5 p-2 text-sm flex justify-between gap-2">
              <div className="min-w-0"><div className="text-white truncate">{i.name}</div>
                <div className="text-xs text-slate-400 truncate">{i.countries.join(', ')}{i.lengthKm ? ` · ${i.lengthKm} km` : ''} · <a className="hover:text-aqua-300" href={`https://www.wikidata.org/wiki/${i.id}`} target="_blank" rel="noreferrer">{i.id}</a></div></div>
              <div className="flex gap-1 shrink-0"><button className="btn btn-chip text-xs" aria-label={`Globe: ${i.name}`} onClick={() => onGlobe(i.name, [i.lon, i.lat])}>◍</button><button className="btn btn-chip text-xs" aria-label={`Plan: ${i.name}`} onClick={() => onPlan(i.name, [i.lon, i.lat])}>⇢</button></div>
            </li>))}</ul>
          {list.length > limit && <Btn onClick={() => setLimit(limit + 60)}>+ {list.length - limit}</Btn>}
        </>
      )}
    </Glass>
  );
}
