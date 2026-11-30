# FX3 Photo Studio – Architecture & Roadmap

## 1. Research findings that shaped the design

| Question | Finding | Consequence |
|---|---|---|
| Does Sony's **Camera Remote SDK** run on Android? | No. Sony lists Windows 11, macOS and Linux (x86_64 / ARMv7 / ARMv8) only. The ILME‑FX3 is a supported camera (firmware ≥ 2.00), but not on Android. | The SDK cannot be embedded. Remote control is implemented with the Sony **PTP vendor extension** ("PC Remote" USB mode) as implemented by the open‑source libgphoto2 project. It is labelled **experimental** everywhere until verified on hardware. |
| Does USB‑C on the FX3 give live video to Android? | Not guaranteed. The FX3's USB modes are Mass Storage, MTP and PC Remote. PC‑Remote live view (a JPEG stream on PTP handle `0xFFFFC002`) works on other Sony bodies via libgphoto2, but is unverified for the FX3 on Android. Sony documents UVC "USB streaming" for other camera lines, not for the FX3. | Live view has **two independent paths**: (1) HDMI → UVC capture card (reliable, recommended), (2) experimental PTP live view, off by default. |
| How does Android see a UVC capture card? | Through Camera2 as `LENS_FACING_EXTERNAL`, only when the tablet vendor enabled the external‑camera HAL. | `UvcCaptureAdapter` uses CameraX/Camera2 for the capture card only. It never claims the USB device and is never used to "control" the FX3. |
| RAW (ARW) decoding? | Android has no ARW decoder. ARW is TIFF‑based and embeds a camera‑rendered JPEG preview. | RAW originals are stored untouched; the embedded JPEG is extracted for display, culling, editing and printing. Full demosaicing is documented as unsupported. |

## 2. Module graph

```
                ┌──────────── app (Compose UI, navigation, DI, sharing, printing) ───────────┐
                │                                                                            │
   camera-sony ─┤ camera-uvc   core-imaging   ai (ML Kit)   data (Room/DataStore/files)      │
        │       │     │             │           │              │                            │
   core-usb ────┘     │             └──────┬────┘              │                            │
        │             │                    │                   │                            │
   camera-ptp (pure Kotlin)        domain (pure Kotlin: models, repositories, imaging math,  │
                                   analysis, filters, print layout, RAW parser, share tokens)┘
```

| Module | Type | Responsibility |
|---|---|---|
| `domain` | Kotlin/JVM | Entities, repository interfaces, **reference image pipeline** (`ColorPipeline`, `CpuImageProcessor`), quality analysis (Laplacian blur, exposure, dHash), auto colour, portrait pixel algorithms, filter catalog (22 looks), print layout engine, RAW embedded‑JPEG extractor, share‑token registry. 100 % unit‑testable. |
| `camera-ptp` | Kotlin/JVM | PTP container codec, transaction engine (`PtpSession`), standard operations (`PtpClient`), Sony vendor extension (`SonyRemoteProtocol`). Test fixtures contain `SimulatedPtpCamera`, which is **never packaged** in the APK. |
| `core-usb` | Android lib | `UsbGateway` abstraction + `AndroidUsbGateway` (UsbManager, attach/detach/permission receivers) + `UsbBulkTransport` (bulk/interrupt endpoints). |
| `camera-sony` | Android lib | **`SonyFx3UsbAdapter`** (detection, permission, session, duplicate prevention, disconnect & auto‑reconnect), **`PtpImageTransferAdapter`** (streamed import, ledger dedupe, auto‑import on ObjectAdded), **`CameraRemoteControlAdapter`** (properties, shutter, experimental live view). |
| `camera-uvc` | Android lib | **`UvcCaptureAdapter`** (external Camera2 sources via CameraX, histogram, focus peaking, still capture / frame grab). |
| `core-imaging` | Android lib | Bitmap I/O with EXIF orientation, geometry (crop / straighten / 90° / flip / keystone), **OpenGL ES 3.0 renderer** mirroring the domain pipeline, CPU fallback, MediaStore / SAF export with EXIF copy and GPS stripping. |
| `ai` | Android lib | `PortraitAi` (ML Kit face contours + selfie segmentation, bundled/offline) and `CloudAiClient` (optional, consent‑gated). |
| `data` | Android lib | Room database (9 tables), repositories, `FileStore` (read‑only originals, atomic imports, secure delete), DataStore settings, ZIP backup/restore. |
| `app` | Android app | Compose UI (tablet‑first, adaptive), `AppContainer` (manual DI), `LocalShareServer` (token‑protected LAN HTTP), `PhotoPrintAdapter` (Android Print Framework). |

Feature screens live as packages in `app/ui/*` (home, camera, live, editor, ai, filters, gallery, customers, print, settings, lighting, share). This keeps the Gradle graph small while all business logic stays in the lower modules.

## 3. Key flows

### USB connection state machine (`SonyFx3UsbAdapter`)
```
NoDevice ─attach(PTP)→ [no permission] AwaitingPermission ─granted→ Connecting ─OpenSession+DeviceInfo→ Connected
   ▲                                    └─denied→ PermissionDenied                     │
   │                                                                                     ├─detach→ Disconnected(autoReconnect) ─re‑attach same camera→ Connecting
   └──── attach(Mass Storage) → Error("switch USB mode to MTP / PC Remote")              └─I/O error → reconnect once (if still attached)
```
* "Connected" is only emitted after a real PTP session was opened **and** DeviceInfo was read.
* A mutex plus identity check (`vid:pid:product`) prevents duplicate connections.
* Capabilities shown in the UI come from what the camera reports (storage IDs, supported operations, writable Sony properties) — never assumed.

### Import (`PtpImageTransferAdapter` → `PhotoRepository.importOriginal`)
1. Stream `GetObject` data straight into `tmp/*.part` (256 KB buffers, progress events).
2. On success rename into `originals/yyyy/MM/<name>` (never overwrite), mark read‑only, extract RAW preview, insert DB row.
3. On cable loss the `.part` file is deleted, the event stream reports `Finished(interrupted = true)` and the adapter reconnects; the ledger ensures a re‑run only transfers missing files.

### Non‑destructive editing
`EditDocument { params: EditParams, filterId, filterIntensity }` is stored as JSON per photo. Rendering = decode source (original / RAW preview / AI working base) → geometry → GPU (ES 3.0, two passes) or CPU pipeline. Filters are parameter sets processed by the same pipeline; their curves compose after user curves via LUTs.

### AI
AI raster operations (skin, eyes, lighting, background) produce a **derived working base** file; the original is untouched and "Revert to original" removes the working base. Enhancement and auto colour produce **edit parameters**, so they remain fully adjustable.

## 3b. Release 1.1 additions

```
app ──▶ feature-background (Smart Background Director: ui/ domain/ data/ processing/)
 │            └──▶ domain/background (BackgroundCompositor, BackdropRenderer) + ai (ML Kit segmentation)
 ├──▶ aiconnect (AiCloudService, KeystoreTokenStore, ImageUploadPreparer, CloudBackgroundAdvisor)
 │            └── HTTPS ──▶ backend/ (JDK HttpServer)
 └──▶ ai-core (pure Kotlin, shared with backend)                │
        AiProvider · RecommendationSchema · ResponseValidator    ├── providers/  ClaudeProvider · OpenAiProvider · GeminiProvider
        AiRoutingEngine · MultiAiOrchestrator                    ├── orchestration via ai-core MultiAiOrchestrator
        RecommendationMerger · PricingTable · api DTOs           ├── security/ ClientAuth (SHA-256 tokens) · Redactor
                                                                  ├── usage/ UsageStore (JSONL)  · config/ SecretSource (rotation)
                                                                  └── api/ ApiServer  (+ Dockerfile, docker-compose, Caddy TLS)
```

| Component | Responsibility |
|---|---|
| `ai-core` | Provider abstraction, the structured recommendation contract (+ per‑provider JSON schema dialects), strict validation, routing (manual / automatic / collaboration / fallback **offer**), parallel orchestration, recommendation merging (agreement / single provider / conflict), cost from configured prices only. |
| `backend` | Holds provider keys (env or rotating secret files). Claude via **Messages API** (image content block + forced tool use for structured output), OpenAI via **Responses API** (`input_image` data URL + strict `json_schema`), Gemini via **generateContent** (`inlineData` + `responseSchema`). Enforces client auth and image consent, redacts secrets, records usage. |
| `app/aiconnect` | HTTPS‑only client, Keystore‑encrypted token, local‑only mode, per‑provider consent, upload resizing, usage table (Room v2) and budgets. |
| `feature-background` | Ask → choose → preview → approve workflow; 28 rendered backdrops in 11 categories + imported + AI‑generated; ML Kit segmentation → guided‑filter matte refinement → colour decontamination → lighting match → cast/contact shadow → light wrap → alpha blend; result saved as a new photo. |

## 4. Roadmap

| Phase | Content | Status |
|---|---|---|
| 1 | Domain model, imaging pipeline, analysis, filters, print engine, RAW parser | Done, unit‑tested |
| 2 | PTP stack + Sony extension, USB gateway, connection/import/remote adapters | Done, simulator‑tested |
| 3 | Data layer (Room, DataStore, files, backup) | Done, Robolectric‑tested |
| 4 | GPU renderer, export, UVC capture adapter, on‑device AI | Done, compiled; needs device validation |
| 5 | Compose UI, localisation, printing, sharing, lighting | Done, Robolectric smoke + screenshot tests |
| 6 | **Hardware validation with a real FX3** (see HARDWARE_TEST_PLAN.md) | Pending — requires hardware |
| 6b | Multi‑AI Connection Center, backend, Director, Smart Background Director (1.1.0) | Done; live provider calls pending credentials |
| 7 | Next: userspace UVC driver (libuvc) for tablets without external‑camera HAL; LibRaw‑based RAW development; tethered video controls | Not started |
