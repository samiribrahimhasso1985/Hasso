/**
 * Offline package storage + downloader.
 * Files are stored in the Origin Private File System (OPFS): packages/<id>/<file>. OPFS persists across app
 * restarts in Chromium-based runtimes (Chrome/Edge, Android WebView in the APK, Electron desktop).
 * Downloads are resumable (HTTP Range), pausable, cancellable, and every file is SHA-256 verified.
 */
import { apiBase } from '../../core/api';
import { PackagesDb, type OfflinePackageRecord } from '../storage/db';
import type { PackageManifest } from './packageTypes';

export const opfsAvailable = () => typeof navigator !== 'undefined' && !!navigator.storage?.getDirectory;

async function pkgDir(id: string, create = true) {
  const root = await navigator.storage.getDirectory();
  const pk = await root.getDirectoryHandle('packages', { create });
  return pk.getDirectoryHandle(id, { create });
}

export async function packageFile(id: string, name: string): Promise<File> {
  return (await (await pkgDir(id, false)).getFileHandle(name)).getFile();
}

async function sha256Hex(blob: Blob): Promise<string> {
  const d = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer());
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

export interface DownloadState { id: string; file: string; fileIndex: number; fileCount: number; bytes: number; total: number; status: OfflinePackageRecord['status'] }

const controllers = new Map<string, AbortController>();

/** Start (or resume) downloading a server-built package into OPFS. */
export async function downloadPackage(serverPkgId: string, onProgress: (s: DownloadState) => void): Promise<OfflinePackageRecord> {
  if (!opfsAvailable()) throw new Error('opfs_unavailable');
  const server = apiBase() || location.origin;
  const base = `${apiBase()}/api/offline/packages/${serverPkgId}/files/`;
  const manifest: PackageManifest = await (await fetch(`${base}manifest.json`)).json();
  const total = manifest.files.reduce((a, f) => a + f.bytes, 0);
  const est = await navigator.storage.estimate();
  if (est.quota != null && est.usage != null && est.quota - est.usage < total * 1.1) throw new Error('insufficient_storage');
  await navigator.storage.persist?.().catch(() => false); // ask the browser not to evict offline maps
  let rec: OfflinePackageRecord = (await PackagesDb.get(manifest.id)) ?? { id: manifest.id, name: manifest.name, server, status: 'downloading', manifest, downloadedBytes: 0, totalBytes: total, verifiedAt: null, createdAt: new Date().toISOString(), updatedAt: new Date().toISOString() };
  rec = { ...rec, status: 'downloading', manifest, totalBytes: total, error: undefined }; await PackagesDb.put(rec);
  const ctl = new AbortController(); controllers.set(manifest.id, ctl);
  const dir = await pkgDir(manifest.id);
  try {
    let doneBefore = 0;
    for (let i = 0; i < manifest.files.length; i++) {
      const f = manifest.files[i];
      const fh = await dir.getFileHandle(f.name, { create: true });
      let have = (await fh.getFile()).size;
      if (have > f.bytes) { await (await fh.createWritable()).close(); have = 0; } // corrupt/oversized → restart file
      if (have < f.bytes) {
        const res = await fetch(base + f.name, { headers: have ? { range: `bytes=${have}-` } : {}, signal: ctl.signal });
        if (!(res.status === 206 || (res.status === 200 && have === 0))) throw new Error(`http_${res.status}`);
        const w = await fh.createWritable({ keepExistingData: true }); await w.seek(have);
        const reader = res.body!.getReader();
        try {
          for (;;) {
            const { done, value } = await reader.read(); if (done) break;
            await w.write(value); have += value.byteLength;
            onProgress({ id: manifest.id, file: f.name, fileIndex: i, fileCount: manifest.files.length, bytes: doneBefore + have, total, status: 'downloading' });
          }
        } finally { await w.close(); }
      }
      doneBefore += f.bytes;
      rec = { ...rec, downloadedBytes: doneBefore }; await PackagesDb.put(rec);
    }
    // Verify integrity of every file before declaring the package ready.
    rec = { ...rec, status: 'verifying' }; await PackagesDb.put(rec);
    for (let i = 0; i < manifest.files.length; i++) {
      const f = manifest.files[i];
      onProgress({ id: manifest.id, file: f.name, fileIndex: i, fileCount: manifest.files.length, bytes: total, total, status: 'verifying' });
      const file = await (await dir.getFileHandle(f.name)).getFile();
      if (file.size !== f.bytes || (await sha256Hex(file)) !== f.sha256) {
        await dir.removeEntry(f.name); throw new Error(`integrity_failed:${f.name}`);
      }
    }
    const mf = await dir.getFileHandle('manifest.json', { create: true }); const w = await mf.createWritable(); await w.write(JSON.stringify(manifest)); await w.close();
    rec = { ...rec, status: 'ready', verifiedAt: new Date().toISOString(), downloadedBytes: total }; await PackagesDb.put(rec);
    return rec;
  } catch (e) {
    const paused = (e as Error).name === 'AbortError';
    rec = { ...rec, status: paused ? 'paused' : 'failed', error: paused ? undefined : String((e as Error).message) }; await PackagesDb.put(rec);
    throw e;
  } finally { controllers.delete(manifest.id); }
}

export function pauseDownload(id: string) { controllers.get(id)?.abort(); }

/** Re-checks size + SHA-256 of all files of a stored package (works offline). */
export async function verifyPackage(id: string): Promise<{ ok: boolean; bad: string[] }> {
  const rec = await PackagesDb.get(id); if (!rec) return { ok: false, bad: ['missing_record'] };
  const bad: string[] = [];
  for (const f of rec.manifest.files) {
    try { const file = await packageFile(id, f.name); if (file.size !== f.bytes || (await sha256Hex(file)) !== f.sha256) bad.push(f.name); } catch { bad.push(f.name); }
  }
  await PackagesDb.put({ ...rec, status: bad.length ? 'failed' : 'ready', verifiedAt: bad.length ? rec.verifiedAt : new Date().toISOString(), error: bad.length ? `integrity_failed:${bad.join(',')}` : undefined });
  return { ok: !bad.length, bad };
}

/** Deletes a package's files and registry entry. Journeys, tracks and videos are separate and untouched. */
export async function deletePackage(id: string) {
  pauseDownload(id);
  try { const root = await navigator.storage.getDirectory(); const pk = await root.getDirectoryHandle('packages'); await pk.removeEntry(id, { recursive: true }); } catch { /* already gone */ }
  await PackagesDb.remove(id);
}

/** Bytes per category for the storage dashboard (from manifests of stored packages). */
export async function storageBreakdown() {
  const pkgs = await PackagesDb.list();
  const cat = { vector: 0, terrain: 0, trails: 0, graph: 0, search: 0, assets: 0, imagery: 0 };
  for (const p of pkgs) for (const f of p.manifest.files) {
    if (p.status !== 'ready') continue;
    if (f.name === 'vector.pmtiles') cat.vector += f.bytes; else if (f.name === 'dem.pmtiles') cat.terrain += f.bytes;
    else if (f.name.startsWith('trails')) cat.trails += f.bytes; else if (f.name.startsWith('graph')) cat.graph += f.bytes;
    else if (f.name.startsWith('search')) cat.search += f.bytes; else cat.assets += f.bytes;
  }
  const est = navigator.storage?.estimate ? await navigator.storage.estimate() : {};
  const persisted = navigator.storage?.persisted ? await navigator.storage.persisted() : false;
  return { packages: pkgs, categories: cat, usage: est.usage ?? null, quota: est.quota ?? null, persisted };
}

export async function readGzipJson<T>(id: string, name: string): Promise<T> {
  const file = await packageFile(id, name);
  const stream = file.stream().pipeThrough(new DecompressionStream('gzip'));
  return JSON.parse(await new Response(stream).text()) as T;
}
