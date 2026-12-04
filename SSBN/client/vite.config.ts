import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// base "./" so the same build loads from file:// (Electron) and from the
// Android WebView (Capacitor).
export default defineConfig({ plugins: [react()], base: "./" });
