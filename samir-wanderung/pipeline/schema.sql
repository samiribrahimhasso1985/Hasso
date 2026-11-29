-- SSBN Wanderwege data engine — PostgreSQL 16 + PostGIS schema.
-- All geometries are stored in WGS84 (EPSG:4326). Original IDs and source metadata are preserved.
CREATE EXTENSION IF NOT EXISTS postgis;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE IF NOT EXISTS data_sources (
  id            text PRIMARY KEY,                  -- e.g. 'osm-switzerland', 'swisstopo-tlm3d-wanderwege'
  provider      text NOT NULL,
  dataset       text NOT NULL,
  url           text,
  license       text NOT NULL,
  attribution   text NOT NULL,
  terms_url     text,
  crs_original  text,
  version       text,                              -- extract timestamp / dataset release
  notes         text,
  updated_at    timestamptz DEFAULT now()
);

CREATE TABLE IF NOT EXISTS countries (
  code              char(2) PRIMARY KEY,           -- ISO 3166-1 alpha-2
  name              text NOT NULL,
  extract_name      text NOT NULL,                 -- 'germany', 'austria', 'switzerland'
  osm_source_id     text REFERENCES data_sources(id),
  extract_url       text,
  replication_url   text,
  extract_md5       text,
  replication_seq   bigint,
  data_timestamp    timestamptz,                   -- OSM data timestamp of the imported extract
  bbox              geometry(Polygon, 4326),
  imported_at       timestamptz
);

CREATE TABLE IF NOT EXISTS import_jobs (
  id            bigserial PRIMARY KEY,
  country       char(2) REFERENCES countries(code),
  source_id     text REFERENCES data_sources(id),
  kind          text NOT NULL CHECK (kind IN ('full', 'update', 'official', 'gpx', 'geojson', 'gpkg')),
  status        text NOT NULL DEFAULT 'running' CHECK (status IN ('running', 'done', 'failed')),
  started_at    timestamptz NOT NULL DEFAULT now(),
  finished_at   timestamptz,
  stats         jsonb NOT NULL DEFAULT '{}',
  error         text
);

CREATE TABLE IF NOT EXISTS update_history (
  id            bigserial PRIMARY KEY,
  country       char(2) REFERENCES countries(code),
  job_id        bigint REFERENCES import_jobs(id),
  from_seq      bigint,
  to_seq        bigint,
  from_ts       timestamptz,
  to_ts         timestamptz,
  method        text NOT NULL,                     -- 'full-reimport' | 'replication-diff'
  summary       jsonb NOT NULL DEFAULT '{}',
  applied_at    timestamptz NOT NULL DEFAULT now()
);

-- Trail network (OSM ways and official swisstopo segments). NOT all of these are hiking routes.
CREATE TABLE IF NOT EXISTS trail_segments (
  id              bigserial PRIMARY KEY,
  source_id       text NOT NULL REFERENCES data_sources(id),
  osm_way_id      bigint,                          -- OSM way id (source = osm-*)
  external_id     text,                            -- e.g. swisstopo uuid
  country         char(2) NOT NULL REFERENCES countries(code),
  kind            text NOT NULL,                   -- path | footway | track | foot_designated | official_wanderweg | ...
  official_class  text,                            -- swisstopo: Wanderweg | Bergwanderweg | Alpinwanderweg (official signalisation)
  name            text,
  ref             text,
  highway         text,
  foot            text,
  access          text,
  surface         text,
  tracktype       text,
  smoothness      text,
  sac_scale       text,
  trail_visibility text,
  in_hiking_route boolean NOT NULL DEFAULT false,
  tags            jsonb,                           -- complete original tags (OSM)
  geom            geometry(LineString, 4326) NOT NULL,
  length_m        double precision NOT NULL,
  osm_version     int,
  osm_timestamp   timestamptz,
  UNIQUE (source_id, osm_way_id),
  UNIQUE (source_id, external_id)
);
CREATE INDEX IF NOT EXISTS trail_segments_geom ON trail_segments USING gist (geom);
CREATE INDEX IF NOT EXISTS trail_segments_country_kind ON trail_segments (country, kind);
CREATE INDEX IF NOT EXISTS trail_segments_way ON trail_segments (osm_way_id);

-- Normalised, hiking-relevant attributes (one row per key) for filtering and statistics.
CREATE TABLE IF NOT EXISTS trail_attributes (
  segment_id  bigint NOT NULL REFERENCES trail_segments(id) ON DELETE CASCADE,
  key         text NOT NULL,
  value       text NOT NULL,
  PRIMARY KEY (segment_id, key)
);
CREATE INDEX IF NOT EXISTS trail_attributes_kv ON trail_attributes (key, value);

-- Named hiking routes = OSM relations type=route + route=hiking (signposted/mapped routes).
CREATE TABLE IF NOT EXISTS hiking_routes (
  osm_relation_id   bigint PRIMARY KEY,
  source_id         text NOT NULL REFERENCES data_sources(id),
  countries         char(2)[] NOT NULL,
  name              text,
  ref               text,
  network           text,                          -- iwn | nwn | rwn | lwn | NULL
  operator          text,
  osmc_symbol       text,
  route_from        text,
  route_to          text,
  roundtrip         text,
  distance_tag      text,                          -- mapper-provided 'distance' tag (unverified)
  website           text,
  description       text,
  tags              jsonb NOT NULL,
  geom              geometry(MultiLineString, 4326),   -- reconstructed from ordered member ways
  length_m          double precision,
  member_ways       int NOT NULL,
  member_relations  int NOT NULL DEFAULT 0,
  missing_ways      int NOT NULL DEFAULT 0,       -- members not present in the extract
  parts             int,                          -- number of continuous pieces after ordering
  gap_count         int,
  max_gap_m         double precision,
  is_continuous     boolean,
  max_sac_scale     text,
  validation        jsonb NOT NULL DEFAULT '{}',
  osm_version       int,
  osm_timestamp     timestamptz,
  imported_at       timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS hiking_routes_geom ON hiking_routes USING gist (geom);
CREATE INDEX IF NOT EXISTS hiking_routes_name_trgm ON hiking_routes USING gin (name gin_trgm_ops);
CREATE INDEX IF NOT EXISTS hiking_routes_ref_trgm ON hiking_routes USING gin (ref gin_trgm_ops);
CREATE INDEX IF NOT EXISTS hiking_routes_network ON hiking_routes (network);
CREATE INDEX IF NOT EXISTS hiking_routes_countries ON hiking_routes USING gin (countries);

-- Ordered members of each route (OSM order), with the orientation used for reconstruction.
CREATE TABLE IF NOT EXISTS route_segments (
  route_id     bigint NOT NULL REFERENCES hiking_routes(osm_relation_id) ON DELETE CASCADE,
  seq          int NOT NULL,
  member_type  char(1) NOT NULL,                  -- w | r | n
  member_id    bigint NOT NULL,
  role         text,
  reversed     boolean,                           -- way geometry reversed to connect to the previous member
  gap_before_m double precision,                  -- distance from previous member end (NULL for first)
  present      boolean NOT NULL,                  -- member geometry available in the extract
  PRIMARY KEY (route_id, seq)
);
CREATE INDEX IF NOT EXISTS route_segments_member ON route_segments (member_type, member_id);

-- DEM elevation profiles (computed on demand from terrain tiles, cached).
CREATE TABLE IF NOT EXISTS elevation_profiles (
  route_id     bigint PRIMARY KEY REFERENCES hiking_routes(osm_relation_id) ON DELETE CASCADE,
  dem_source   text NOT NULL,
  samples      jsonb NOT NULL,                    -- [[distance_m, elevation_m|null], ...]
  ascent_m     int, descent_m int, min_m int, max_m int,
  coverage     real,
  computed_at  timestamptz NOT NULL DEFAULT now()
);

-- User-imported tracks (GPX / GeoJSON / GeoPackage). Never shown as official routes.
CREATE TABLE IF NOT EXISTS imported_tracks (
  id          bigserial PRIMARY KEY,
  job_id      bigint REFERENCES import_jobs(id),
  name        text,
  source_note text NOT NULL,                      -- origin + licence statement provided at import
  geom        geometry(MultiLineString, 4326) NOT NULL,
  length_m    double precision,
  imported_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS imported_tracks_geom ON imported_tracks USING gist (geom);
