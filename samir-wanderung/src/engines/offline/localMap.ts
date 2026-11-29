/**
 * Offline rendering for MapLibre: PMTiles read directly from OPFS files (no network), plus local sprites,
 * glyphs and styles from the package's assets file. Terrain uses the package's DEM PMTiles.
 */
import maplibregl, { type StyleSpecification } from 'maplibre-gl';
import { PMTiles, Protocol, FileSource } from 'pmtiles';
import { PackagesDb, type OfflinePackageRecord } from '../storage/db';
import { packageFile, readGzipJson } from './packageStore';

const protocol = new Protocol();
let installed = false;
interface Assets { styles: Record<'day' | 'night', StyleSpecification>; sprites: Record<string, string>; glyphs: Record<string, string> }
const assetsCache = new Map<string, Assets>();
let activeAssets: Assets | null = null;

function install() {
  if (installed) return; installed = true;
  maplibregl.addProtocol('pmtiles', protocol.tile);
  // ssbnasset://sprite/<original url> and ssbnasset://glyphs/<fontstack>/<range>
  maplibregl.addProtocol('ssbnasset', async (params) => {
    const a = activeAssets; if (!a) throw new Error('no offline assets');
    const path = params.url.slice('ssbnasset://'.length);
    let b64: string | undefined;
    if (path.startsWith('glyphs/')) {
      const [, fontstack, range] = path.match(/^glyphs\/(.+)\/(\d+-\d+)\.pbf$/) ?? [];
      // Fontstacks may list several fonts; use the first one we have.
      for (const font of decodeURIComponent(fontstack ?? '').split(',')) { b64 = a.glyphs[`${font.trim()}/${range}`]; if (b64) break; }
      if (!b64) return { data: new ArrayBuffer(0) };
    } else if (path.startsWith('sprite/')) b64 = a.sprites[decodeURIComponent(path.slice('sprite/'.length))];
    if (!b64) throw new Error('asset not in package: ' + path);
    const bin = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
    if (params.type === 'json') return { data: JSON.parse(new TextDecoder().decode(bin)) };
    return { data: bin.buffer };
  });
}

export async function loadAssets(id: string): Promise<Assets> {
  let a = assetsCache.get(id);
  if (!a) { a = await readGzipJson<Assets>(id, 'assets.json.gz'); assetsCache.set(id, a); }
  return a;
}

/** Builds a fully local MapLibre style for a downloaded package. */
export async function offlineStyle(pkg: OfflinePackageRecord, theme: 'day' | 'night'): Promise<StyleSpecification> {
  install();
  const assets = await loadAssets(pkg.id); activeAssets = assets;
  const vfile = await packageFile(pkg.id, 'vector.pmtiles');
  const dfile = await packageFile(pkg.id, 'dem.pmtiles');
  // Unique File names per package so the protocol cache keys do not collide.
  const vKey = `${pkg.id}-vector`, dKey = `${pkg.id}-dem`;
  protocol.add(new PMTiles(new FileSource(new File([vfile], vKey))));
  protocol.add(new PMTiles(new FileSource(new File([dfile], dKey))));
  const base = structuredClone(assets.styles[theme]);
  const sources: StyleSpecification['sources'] = {};
  for (const [name, src] of Object.entries(base.sources)) {
    if (src.type === 'vector') sources[name] = { type: 'vector', url: `pmtiles://${vKey}`, attribution: '© OpenFreeMap © OpenMapTiles © OpenStreetMap contributors (offline package)' };
    // Drop any other remote source (e.g. raster overlays) — nothing online may be requested offline.
  }
  const sprite = Array.isArray(base.sprite) ? base.sprite.map((s) => ({ id: s.id, url: `ssbnasset://sprite/${encodeURIComponent(s.url)}` })) : base.sprite ? `ssbnasset://sprite/${encodeURIComponent(base.sprite)}` : undefined;
  return {
    ...base,
    sources: { ...sources, 'pkg-dem': { type: 'raster-dem', url: `pmtiles://${dKey}`, encoding: 'terrarium', tileSize: 256 } as never },
    layers: base.layers.filter((l) => !('source' in l) || (l.source && sources[l.source as string])),
    sprite: sprite as StyleSpecification['sprite'],
    glyphs: 'ssbnasset://glyphs/{fontstack}/{range}.pbf',
  };
}

/** The ready package that covers a point (or the most recently verified one). */
export async function packageFor(point?: [number, number]): Promise<OfflinePackageRecord | null> {
  const ready = (await PackagesDb.list()).filter((p) => p.status === 'ready');
  if (point) { const hit = ready.find((p) => { const [w, s, e, n] = p.manifest.bbox; return point[0] >= w && point[0] <= e && point[1] >= s && point[1] <= n; }); if (hit) return hit; }
  return ready.sort((a, b) => (b.verifiedAt ?? '').localeCompare(a.verifiedAt ?? ''))[0] ?? null;
}

let activeId: string | null = null;
export const getActivePackageId = () => activeId ?? (typeof localStorage !== 'undefined' ? localStorage.getItem('sw.activePackage') : null);
export function setActivePackageId(id: string | null) { activeId = id; try { id ? localStorage.setItem('sw.activePackage', id) : localStorage.removeItem('sw.activePackage'); } catch { /* ignore */ } }
export async function activePackage(): Promise<OfflinePackageRecord | null> {
  const id = getActivePackageId(); const p = id ? await PackagesDb.get(id) : undefined;
  return p?.status === 'ready' ? p : packageFor();
}

/** DEM elevation from the package's terrarium PMTiles (works offline). */
const demTiles = new Map<string, ImageData | null>();
const demPm = new Map<string, PMTiles>();
export async function localElevation(pkgId: string, lon: number, lat: number, z: number): Promise<number | null> {
  const n = 2 ** z; const xf = ((lon + 180) / 360) * n; const r = (lat * Math.PI) / 180;
  const yf = ((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * n;
  const x = Math.floor(xf), y = Math.floor(yf); const key = `${pkgId}/${z}/${x}/${y}`;
  if (!demTiles.has(key)) {
    let pm = demPm.get(pkgId);
    if (!pm) { pm = new PMTiles(new FileSource(new File([await packageFile(pkgId, 'dem.pmtiles')], `${pkgId}-dem-sample`))); demPm.set(pkgId, pm); }
    const t = await pm.getZxy(z, x, y);
    if (!t?.data) demTiles.set(key, null);
    else { const bmp = await createImageBitmap(new Blob([t.data], { type: 'image/png' })); const c = new OffscreenCanvas(256, 256); const g = c.getContext('2d')!; g.drawImage(bmp, 0, 0); demTiles.set(key, g.getImageData(0, 0, 256, 256)); }
  }
  const img = demTiles.get(key); if (!img) return null;
  const px = Math.min(255, Math.floor((xf % 1) * 256)), py = Math.min(255, Math.floor((yf % 1) * 256)); const i = (py * 256 + px) * 4;
  return img.data[i] * 256 + img.data[i + 1] + img.data[i + 2] / 256 - 32768;
}
