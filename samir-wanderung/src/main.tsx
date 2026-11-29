import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import 'maplibre-gl/dist/maplibre-gl.css';
import '@fontsource/inter/400.css';
import '@fontsource/inter/500.css';
import '@fontsource/inter/600.css';
import '@fontsource/space-grotesk/500.css';
import '@fontsource/space-grotesk/700.css';
import '@fontsource/noto-sans-arabic/400.css';
import '@fontsource/noto-sans-arabic/600.css';
import './index.css';
import App from './App';
import { I18nProvider } from './core/i18n';
import { StoreProvider } from './core/store';
import { registerSW } from 'virtual:pwa-register';

import { isDesktopApp, isNativeApp } from './core/api';
import { installFetchGuard } from './core/offlineMode';
import { getTheme } from './core/useModes';

// OFFLINE MODE: block every request that would leave the device while offline mode is active.
installFetchGuard();
document.documentElement.dataset.mapTheme = getTheme();

// Service worker only for the web/PWA build; the Android and desktop shells ship the files locally.
if (!isNativeApp() && !isDesktopApp()) registerSW({ immediate: true });

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <I18nProvider>
      <StoreProvider>
        <App />
      </StoreProvider>
    </I18nProvider>
  </StrictMode>,
);
