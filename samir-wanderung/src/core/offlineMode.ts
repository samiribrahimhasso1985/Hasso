/**
 * OFFLINE MODE. Active when the user switches it on, or automatically when the device reports no network.
 * While active, a fetch guard blocks every request that would leave the device, so no online service is
 * called silently (local files, blob:, data: and the app's own bundled assets remain allowed).
 */
const listeners = new Set<(on: boolean) => void>();
export const blockedRequests: { url: string; at: string }[] = [];

export function userOfflineMode(): boolean { try { return localStorage.getItem('sw.offlineMode') === '1'; } catch { return false; } }
export function isOffline(): boolean { return userOfflineMode() || (typeof navigator !== 'undefined' && navigator.onLine === false); }
export function setUserOfflineMode(on: boolean) {
  try { on ? localStorage.setItem('sw.offlineMode', '1') : localStorage.removeItem('sw.offlineMode'); } catch { /* ignore */ }
  listeners.forEach((l) => l(isOffline()));
}
export function onOfflineChange(fn: (on: boolean) => void) { listeners.add(fn); return () => listeners.delete(fn); }

let guarded = false;
export function installFetchGuard() {
  if (guarded || typeof window === 'undefined') return; guarded = true;
  const orig = window.fetch.bind(window);
  window.fetch = (input: RequestInfo | URL, init?: RequestInit) => {
    if (isOffline()) {
      const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
      const u = new URL(url, location.href);
      const local = u.protocol === 'blob:' || u.protocol === 'data:' || (u.origin === location.origin && !u.pathname.startsWith('/api/'));
      if (!local) {
        blockedRequests.push({ url: u.origin + u.pathname, at: new Date().toISOString() });
        return Promise.reject(new TypeError('blocked_by_offline_mode'));
      }
    }
    return orig(input, init);
  };
  addEventListener('online', () => listeners.forEach((l) => l(isOffline())));
  addEventListener('offline', () => listeners.forEach((l) => l(isOffline())));
}
