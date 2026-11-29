/** React hooks for OFFLINE MODE and the Day/Night map theme (both persisted locally, no account needed). */
import { useEffect, useState } from 'react';
import { isOffline, onOfflineChange, setUserOfflineMode, userOfflineMode } from './offlineMode';

export type Theme = 'day' | 'night';
const themeListeners = new Set<(t: Theme) => void>();
export function getTheme(): Theme { try { return localStorage.getItem('sw.theme') === 'day' ? 'day' : 'night'; } catch { return 'night'; } }
export function setTheme(t: Theme) {
  try { localStorage.setItem('sw.theme', t); } catch { /* ignore */ }
  document.documentElement.dataset.mapTheme = t;
  themeListeners.forEach((l) => l(t));
}

export function useTheme(): [Theme, (t: Theme) => void] {
  const [t, set] = useState(getTheme);
  useEffect(() => { themeListeners.add(set); return () => { themeListeners.delete(set); }; }, []);
  return [t, setTheme];
}

/** [effective offline (user switch OR no network), user switch, setter] */
export function useOfflineMode(): [boolean, boolean, (on: boolean) => void] {
  const [s, set] = useState(() => ({ eff: isOffline(), user: userOfflineMode() }));
  useEffect(() => onOfflineChange(() => set({ eff: isOffline(), user: userOfflineMode() })) as () => void, []);
  return [s.eff, s.user, setUserOfflineMode];
}
