// Fetches real European hiking trails (Wikidata class Q2143825 "hiking trail" incl. subclasses) with WGS84
// coordinates and writes a dated snapshot to src/data/europe-hiking.json. Every record keeps its Q-ID.
// Usage: node scripts/fetch-europe-hiking.mjs   (NODE_USE_ENV_PROXY=1 behind a proxy)
import { writeFileSync } from 'node:fs';
const query = `SELECT ?item ?label ?enLabel ?coord ?countryLabel ?iso ?length ?links ?image WHERE {
  ?item wdt:P31/wdt:P279* wd:Q2143825; wdt:P625 ?coord; wdt:P17 ?country; wikibase:sitelinks ?links.
  ?country wdt:P30 wd:Q46.
  OPTIONAL { ?country wdt:P297 ?iso. }
  OPTIONAL { ?item wdt:P2043 ?length. }
  OPTIONAL { ?item wdt:P18 ?image. }
  OPTIONAL { ?item rdfs:label ?enLabel. FILTER(LANG(?enLabel) = "en") }
  OPTIONAL { ?item rdfs:label ?label. FILTER(LANG(?label) = "mul") }
  OPTIONAL { ?country rdfs:label ?countryLabel. FILTER(LANG(?countryLabel) = "en") }
}`;
const r = await fetch('https://query.wikidata.org/sparql?format=json&query=' + encodeURIComponent(query), {
  headers: { accept: 'application/sparql-results+json', 'user-agent': 'SSBN-data/0.1 (+https://github.com/samiribrahimhasso1985/Hasso)' },
});
if (!r.ok) throw new Error('wikidata ' + r.status);
const rows = (await r.json()).results.bindings;
const byId = new Map(); let rejected = 0;
for (const b of rows) {
  const id = b.item.value.split('/').pop();
  const m = b.coord.value.match(/^Point\(([-\d.eE]+) ([-\d.eE]+)\)$/);
  if (!m) { rejected++; continue; }
  const lon = +m[1], lat = +m[2];
  // WGS84 sanity + geographic Europe envelope (excludes mis-tagged or overseas coordinates).
  if (!(lat >= 34 && lat <= 72 && lon >= -25 && lon <= 45)) { rejected++; continue; }
  const name = b.enLabel?.value ?? b.label?.value;
  if (!name || /^Q\d+$/.test(name)) { rejected++; continue; }
  const cur = byId.get(id);
  if (cur) { if (b.countryLabel && !cur.countries.includes(b.countryLabel.value)) cur.countries.push(b.countryLabel.value); continue; }
  byId.set(id, { id, name, lon: +lon.toFixed(6), lat: +lat.toFixed(6), countries: b.countryLabel ? [b.countryLabel.value] : [], iso: b.iso?.value?.toLowerCase() ?? null,
    lengthKm: b.length ? Math.round(+b.length.value * 10) / 10 : null, links: +b.links.value, image: b.image?.value ?? null });
}
const items = [...byId.values()].sort((a, b) => b.links - a.links);
writeFileSync('src/data/europe-hiking.json', JSON.stringify({ source: 'Wikidata (CC0), class Q2143825 hiking trail incl. subclasses, countries on continent Q46 (Europe)', fetchedAt: new Date().toISOString(), crs: 'WGS84 (EPSG:4326) decimal degrees', note: 'Coordinate = Wikidata P625 (often trailhead or representative point), not the trail geometry.', count: items.length, rejected, items }));
console.log('items', items.length, 'rejected', rejected, 'countries', new Set(items.flatMap((i) => i.countries)).size);
console.log(items.slice(0, 8).map((i) => `${i.name} (${i.countries.join('/')}) ${i.lengthKm ?? '?'} km`).join('\n'));
