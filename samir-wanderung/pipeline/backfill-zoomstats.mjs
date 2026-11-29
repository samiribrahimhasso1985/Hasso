// One-off: adds zoomStats (and a missing areaKm2) to manifests of packages built before the builder recorded them.
// Vector tiles are re-gzipped like the builder does, so sizes match what the package stores.
import { readFileSync, writeFileSync, readdirSync, existsSync, openSync, readSync, fstatSync } from 'node:fs';
import { join } from 'node:path';
import { gzipSync } from 'node:zlib';
import { PMTiles } from 'pmtiles';
import { tileCover, areaKm2, LEVELS } from './build-package.mjs';

class NodeFileSource {
  constructor(path) { this.path = path; this.fd = openSync(path, 'r'); this.size = fstatSync(this.fd).size; }
  getKey() { return this.path; }
  async getBytes(offset, length) { const len = Math.min(length, this.size - offset); const b = Buffer.alloc(len); readSync(this.fd, b, 0, len, offset); return { data: b.buffer.slice(b.byteOffset, b.byteOffset + len) }; }
}
const PKG = join(process.env.TRAIL_DATA || '/home/user/trail-data', 'packages');
for (const id of readdirSync(PKG)) {
  const mf = join(PKG, id, 'manifest.json'); if (!existsSync(mf)) continue;
  const m = JSON.parse(readFileSync(mf, 'utf8'));
  if (m.zoomStats && Number.isFinite(m.areaKm2)) continue;
  const L = LEVELS[m.level]; const zoomStats = {};
  for (const [kind, file, maxZ, gz] of [['vector', 'vector.pmtiles', m.zoom.vector[1], true], ['dem', 'dem.pmtiles', L.demMax, false]]) {
    const pm = new PMTiles(new NodeFileSource(join(PKG, id, file))); const by = {};
    for (const [z, x, y] of tileCover(m.polygon, maxZ)) {
      const t = await pm.getZxy(z, x, y); if (!t?.data) continue;
      const n = gz ? gzipSync(Buffer.from(t.data)).length : t.data.byteLength; const s = by[z] ??= [0, 0]; s[0]++; s[1] += n;
    }
    zoomStats[kind] = by;
  }
  m.zoomStats = zoomStats; if (!Number.isFinite(m.areaKm2)) m.areaKm2 = Math.round(areaKm2(m.polygon) * 10) / 10;
  writeFileSync(mf, JSON.stringify(m, null, 2)); console.log(id, m.areaKm2, 'km²', JSON.stringify(zoomStats.vector));
}
