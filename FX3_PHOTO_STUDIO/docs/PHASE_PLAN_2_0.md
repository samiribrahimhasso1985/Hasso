# FX3 Photo Studio 2.0 – Phase 1 (Bestandsaufnahme) & Phase 2 (Plan)

## Phase 1 – bestehende Architektur (Stand 1.1.0, Commit 0f055fa)

| Modul | Typ | Inhalt | Zeilen |
|---|---|---|---|
| `app` | Android App | Compose‑UI (15 Ziele), manuelle DI (`AppContainer`), QR‑LAN‑Server, Druck, AI‑Connection‑Center, Director | ~4 600 |
| `domain` | Kotlin/JVM | Modelle, Repository‑Schnittstellen, Bild‑Pipeline, Analyse, Filter, Druck‑Layout, RAW, Hintergrund‑Compositing | ~2 300 |
| `camera-ptp` | Kotlin/JVM | PTP + Sony‑Erweiterung (Simulator nur in Test‑Fixtures) | ~720 |
| `core-usb`, `camera-sony`, `camera-uvc` | Android | USB‑Gateway, FX3‑Adapter (Verbindung, Import, Remote), UVC‑Capture‑Karte | ~1 060 |
| `core-imaging` | Android | GPU (GLES 3)/CPU‑Renderer, Geometrie, Export | ~560 |
| `ai` | Android | ML Kit Gesicht + Segmentierung (offline) | ~240 |
| `data` | Android | Room v2, DataStore, Dateiablage, Backup/Restore | ~900 |
| `ai-core` | Kotlin/JVM | Multi‑AI‑Vertrag, Routing, Orchestrator, Merger | ~700 |
| `backend` | JVM‑Server | Claude/OpenAI/Gemini‑Provider, Sicherheit, Nutzung | ~730 |
| `feature-background` | Android | Smart Background Director | ~750 |

## Phase 2 – Plan & Architekturentscheidungen

**Modulnamen.** Bestehende, getestete Module werden nicht umbenannt (Erhalt der Historie, kein Risiko für funktionierenden
Code). Zuordnung zur geforderten Liste:

| Gefordert | Umsetzung |
|---|---|
| core | `domain` (reines Kotlin) |
| core-database | `data` (Room, DataStore) |
| core-image-processing | `core-imaging` + Algorithmen in `domain` |
| core-camera / camera-sony / camera-uvc / camera-ptp / core-usb | bestehende Module |
| core-network | `ai-core` (Vertrag) + `app/aiconnect` (HTTPS‑Client) |
| feature-ai-multibrain | `ai-core` + `backend` + AI‑Connection‑Center |
| feature-background | bestehend |
| **neu:** core-ui, core-security, feature-booking, feature-invoices, feature-delivery, feature-backup, feature-editor (Batch), feature-passport, feature-family, feature-product, feature-restoration, feature-upscaler, feature-greenscreen, feature-pose | neue Gradle‑Module |
| feature-home/camera/gallery/customers/print/settings/lighting/ai/ai-director | bleiben vorerst als Pakete in `app` (funktionieren, getestet); Auslagerung ist ein späterer, rein mechanischer Schritt |

**DI.** Hilt wird Kompositionswurzel (`@HiltAndroidApp`, `@AndroidEntryPoint`, `@HiltWorker`). Die bestehenden Singletons
werden über ein Hilt‑Modul bereitgestellt, damit funktionierender Code nicht umgeschrieben werden muss.

**Hintergrundarbeit.** WorkManager für Batch‑Editor‑Warteschlange, Termin‑Erinnerungen und geplante Backups.

**Datenbank.** Room v3 mit Migration 2→3: Buchungen, Sitzungstypen, Leistungen, Rechnungen, Positionen, Zahlungen,
persistente Freigaben (Passwort‑Hash, Ablauf, Download‑Recht, Widerruf), Kundenauswahl/Retusche‑Wünsche,
Workflow‑Fortschritt je Sitzung, Batch‑Jobs, Druckhistorie, LUTs.

**Ehrlichkeitsregeln.** Keine Behauptung von Hardware‑, Rechts‑ (Rechnung/Passfoto) oder Cloud‑Funktion ohne Test.
Hochskalierung/Restaurierung kennzeichnen rekonstruierte Details. Kein Compositing verschiedener Fotos ohne Hinweis.

**Reihenfolge.** P3 Kern (Hilt, WorkManager, core‑ui, core‑security, DB v3, Rate‑Limits) → P4 Director (lokaler Analysator,
Pose‑Coach, finale Aufbereitung) → P5 Editor (LUT/Color‑Match, Beauty, Batch) → P6 Buchung, Rechnung, Auslieferung,
Kundenauswahl, Sitzungs‑Workflow → P7 Passfoto, Familie, Produkt, Restaurierung, Upscaler, Greenscreen → P8 Druckhistorie,
Backup → P9 Tests → P10 APK.

## Nachtrag: 23 zusätzlich freigegebene Module – Einordnung (ohne Doppelfunktionen)

| Modul | Baut auf / Zuordnung | Hardware-/Fähigkeitsstatus |
|---|---|---|
| AI Exposure Guard | Live-Histogramm + Clipping (camera-uvc) + `StudioAnalyzer` | Live nur über UVC-Karte bzw. experimentelles PTP-Live-View |
| AI Focus Assistant | Fokus-Peaking + Laplace-Schärfe auf Gesicht (vorhanden) | wie oben |
| Live Client Monitor | LAN-Server (QR-Freigabe) streamt Live-Frames an ein Kundentablet | **unverifiziert**, abhängig von Live-Quelle |
| AI Shooting Planner | Buchung + Sitzungstyp + Pose/Licht-Bibliothek + Multi-AI | – |
| AI Photo Style Transfer | LUT/Color-Match (lokal) + optional Cloud-Bildmodell | Cloud braucht Schlüssel |
| Virtual Studio | Smart Background Director + Greenscreen | – |
| AI Magazine Cover | Vorlagen-Layout (Text/Grafik) auf Foto, Export als neues Bild | – |
| Creative Photo Composer | Collagen/Mehrfachkomposition, **Kennzeichnung als Komposit** | – |
| Customer Touch Screen | Kunden-Modus (eingeschränkte UI, Bildschirm-Fixierung) | – |
| AI Photo Album Designer | Seitenlayouts + PDF-Export (wie Rechnungs-PDF) | – |
| Photo Wall Preview | Foto auf Wandfoto perspektivisch einsetzen (Homographie) | – |
| Customer Approval Portal | = Kundenauswahl/Freigabe (feature-delivery) – **keine Dublette** | – |
| Studio Inventory / Equipment Health | neue Tabellen (Inventar, Wartung, Auslösezähler soweit lesbar) | Kamera-Zähler nur wenn per PTP gemeldet |
| Studio Profit Analyzer | = Umsatzberichte (feature-invoices) + Kosten | – |
| Employee Workspace | Rollen & Berechtigungen (Admin/Fotograf/Assistenz), PIN | – |
| Studio Activity Log | Audit-Log-Tabelle, alle Module schreiben hinein | – |
| Smart Storage Manager | Speicherstatistik + Backup-Status (vorhanden) erweitern | – |
| Multi-Camera Sync | mehrere PTP-Verbindungen + Zeitstempel-Abgleich | **nicht verifiziert** – kein zweites Gerät |
| Remote Studio | gesicherter Fernzugriff über Backend | **nicht verifiziert** |
| 360° Photo Studio | Drehteller-Serien-Workflow (Bildfolge + Viewer) | Drehteller-Steuerung **nicht verfügbar** |
| Photo to Video | Diashow-Video (MediaCodec/MediaMuxer, H.264) | – |
| FX3 Smart Studio Brain | = MultiAiOrchestrator + Workflow-Empfehlungen – **keine Dublette** | Cloud braucht Schlüssel |
