/** Device video library: rendered MP4s are stored in OPFS (videos/<id>.mp4) so they play without internet. */
import { VideosDb, uid } from '../storage/db';

async function dir() { const root = await navigator.storage.getDirectory(); return root.getDirectoryHandle('videos', { create: true }); }

export async function saveVideo(blob: Blob, meta: { name: string; codec: string; durationS: number }) {
  const id = uid('vid'); const file = `${id}.mp4`;
  const fh = await (await dir()).getFileHandle(file, { create: true }); const w = await fh.createWritable(); await w.write(blob); await w.close();
  await navigator.storage.persist?.().catch(() => false);
  const rec = { id, name: meta.name, createdAt: new Date().toISOString(), bytes: blob.size, codec: meta.codec, durationS: meta.durationS, file };
  await VideosDb.put(rec); return rec;
}
export const listVideos = () => VideosDb.list();
export async function videoBlobUrl(file: string) { return URL.createObjectURL(await (await (await dir()).getFileHandle(file)).getFile()); }
export async function removeVideo(id: string, file: string) { try { await (await dir()).removeEntry(file); } catch { /* gone */ } await VideosDb.remove(id); }
