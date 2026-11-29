export interface PackageFile { name: string; bytes: number; sha256: string }
export interface PackageManifest {
  format: 'ssbn-offline-package'; version: number; id: string; name: string; level: string; levelLabel: string; createdAt: string;
  polygon: { type: 'Polygon'; coordinates: [number, number][][] }; bbox: [number, number, number, number]; areaKm2: number;
  zoom: { vector: [number, number]; dem: [number, number] };
  countries: { code: string; osmDataTimestamp: string | null }[];
  counts: { vectorTiles: number; demTiles: number; routes: number; trailSegments: number; graphNodes: number; graphEdges: number; searchEntries: number };
  files: PackageFile[];
  sources: { data: string; provider: string; license: string; attribution: string }[];
  excluded: string[];
}
