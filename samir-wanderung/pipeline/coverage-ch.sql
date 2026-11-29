-- Coverage of the official Swiss hiking-trail network (swisstopo swissTLM3D) by SSBN's OSM data.
-- Deterministic sample of 3000 swisstopo segments; midpoint within 15 m / 30 m of OSM network or OSM hiking relations.
WITH s AS (SELECT id, geom, official_class FROM trail_segments WHERE source_id LIKE 'swisstopo%' ORDER BY md5(id::text) LIMIT 3000),
p AS (SELECT official_class, ST_LineInterpolatePoint(geom, 0.5) mid FROM s),
q AS (SELECT official_class,
  EXISTS (SELECT 1 FROM trail_segments o WHERE o.geom && ST_Expand(p.mid, 0.0003) AND o.source_id LIKE 'osm-%' AND ST_DWithin(o.geom::geography, p.mid::geography, 15)) net15,
  EXISTS (SELECT 1 FROM trail_segments o WHERE o.geom && ST_Expand(p.mid, 0.0005) AND o.source_id LIKE 'osm-%' AND ST_DWithin(o.geom::geography, p.mid::geography, 30)) net30,
  EXISTS (SELECT 1 FROM hiking_routes h WHERE h.geom && ST_Expand(p.mid, 0.0003) AND ST_DWithin(h.geom::geography, p.mid::geography, 15)) rel15 FROM p)
SELECT coalesce(official_class, 'ALL') AS class, count(*) AS sample,
  round(100.0 * avg(net15::int), 1) AS network_15m, round(100.0 * avg(net30::int), 1) AS network_30m,
  round(100.0 * avg(rel15::int), 1) AS relation_15m, round(100.0 * avg((net15 OR rel15)::int), 1) AS either_15m
FROM q GROUP BY ROLLUP(official_class) ORDER BY 1;
