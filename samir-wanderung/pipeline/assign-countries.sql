-- Assigns countries geometrically (official OSM admin_level=2 boundaries) after all country imports.
-- Extracts contain a border buffer, so the extract a feature came from is NOT proof of its country.
BEGIN;
-- Trail network: country of the segment's representative point; drop segments outside DE/AT/CH and
-- duplicates of the same OSM way coming from two neighbouring extracts.
WITH located AS (
  SELECT t.id, (SELECT p.code FROM country_boundary_parts p WHERE ST_Intersects(p.geom, ST_PointOnSurface(t.geom)) LIMIT 1) AS code
  FROM trail_segments t WHERE t.source_id LIKE 'osm-%')
UPDATE trail_segments t SET country = l.code FROM located l WHERE t.id = l.id AND l.code IS NOT NULL AND t.country <> l.code;
DELETE FROM trail_segments t WHERE t.source_id LIKE 'osm-%'
  AND NOT EXISTS (SELECT 1 FROM country_boundary_parts p WHERE ST_Intersects(p.geom, ST_PointOnSurface(t.geom)));
DELETE FROM trail_segments a USING trail_segments b
  WHERE a.source_id LIKE 'osm-%' AND b.source_id LIKE 'osm-%' AND a.osm_way_id = b.osm_way_id AND a.id > b.id;
-- Routes: all countries whose boundary the route geometry touches; routes touching none are out of scope.
UPDATE hiking_routes h SET countries = coalesce((SELECT array_agg(DISTINCT p.code ORDER BY p.code) FROM country_boundary_parts p WHERE ST_Intersects(p.geom, h.geom)), '{}');
DELETE FROM hiking_routes WHERE countries = '{}' OR geom IS NULL AND missing_ways = member_ways;
COMMIT;
ANALYZE trail_segments; ANALYZE hiking_routes;
