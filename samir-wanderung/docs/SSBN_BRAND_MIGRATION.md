# SSBN — Brand migration

**Name:** SSBN · **Description:** SMART 3D HIKING & NAVIGATION · **Tagline:** EXPLORE. NAVIGATE. EXPERIENCE.

Former name: “SAMIR WANDERUNG”. The rename was done **without destructive changes** to stored user data.

## What was changed

| Surface | Where | Status |
|---|---|---|
| Browser title, meta description | `index.html` | done |
| Splash screen (logo, name, description, tagline; pure HTML/CSS, works offline) | `index.html` `#root` placeholder | done |
| Navigation logo + tagline | `src/App.tsx` | done |
| About section (logo, description, tagline, version, data sources, privacy note) | `src/features/Settings.tsx` | done |
| Tagline / description in 4 languages (en, de, ar, ku) | `src/core/i18n/*.ts` (`brand.tagline`, `brand.description`) | done |
| PWA manifest (`name`, `short_name`, `description`) | `vite.config.ts` | done |
| Desktop metadata (`productName`, `appId com.ssbn.desktop`, copyright, artifact names) | `package.json` (electron-builder) | done |
| Android app name / id (`com.ssbn.app`) | `capacitor.config.ts`, `android/` | done (earlier rename) |
| Video intro (wordmark + description + tagline) and outro brand line | `src/engines/video/SceneRenderer.ts` | done |
| README and docs | `README.md`, `docs/*` | done |
| Fonts | Google Fonts replaced by bundled `@fontsource` files (no third-party request at start-up, works offline) | done |

## Compatibility rules followed

* **IndexedDB:** the new database is `ssbn` (version 2). On first start `migrateLegacyDb()` (`src/engines/storage/db.ts`) **copies** every record from the legacy database `samir-wanderung` into `ssbn` and records `kv['migration.legacyDb']`. The legacy database is **not deleted**, so a downgrade or a failed migration loses nothing. Records that already exist in `ssbn` are skipped (idempotent).
* **Schema upgrade is incremental:** version 1 → 2 only *adds* the stores `packages` (offline map packages) and `videos` (device video library).
* **localStorage keys** keep their `sw.*` prefix (`sw.settings`, `sw.apiBase`, `sw.offlineMode`, `sw.theme`, `sw.activePackage`), so settings survive the rename.
* **Server:** the social database file, cookie names and API paths are unchanged.
* **Internal identifiers** (component names, test ids, cache names such as `sw-offline-tiles-v1`) were not renamed, so existing caches and tests stay valid.
* **Directory name:** the source folder is still `samir-wanderung/` to avoid breaking build scripts, CI paths and existing clones.

## Not changed / known gaps

* The app icon is the existing mountain/route mark (`public/icon.svg`); no new logo artwork was commissioned.
* Store listings (Play Store, Microsoft Store) do not exist; nothing to rename there.
