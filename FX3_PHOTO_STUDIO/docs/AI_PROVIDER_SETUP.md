# AI Connection Center – Provider Setup (Claude · ChatGPT · Gemini)

FX3 Photo Studio talks to cloud AI **only through your own FX3 AI backend** (`backend/`). Provider API keys live on
that server; the Android app never contains them. The app stores only the backend URL and an access token, which is
encrypted with an AES‑256‑GCM key held in the Android Keystore.

```
Tablet (FX3 Photo Studio) ──HTTPS + Bearer token──▶ FX3 AI backend ──▶ Anthropic Messages API  (Claude)
                                                                    ├─▶ OpenAI Responses API    (ChatGPT)
                                                                    └─▶ Gemini API generateContent (Gemini)
```

## Required credentials

| # | Credential | Where it goes | Needed for |
|---|---|---|---|
| 1 | **Anthropic API key** (console.anthropic.com → API keys) | server secret `claude_api_key` / env `FX3_CLAUDE_API_KEY` | CLAUDE card, Director modules using Claude |
| 2 | **OpenAI API key** (platform.openai.com → API keys) | server secret `openai_api_key` / env `FX3_OPENAI_API_KEY` | CHATGPT card, AI‑generated backgrounds (gpt-image-1) |
| 3 | **Google Gemini API key** (aistudio.google.com → API key) | server secret `gemini_api_key` / env `FX3_GEMINI_API_KEY` | GEMINI card, AI‑generated backgrounds (Gemini image model) |
| 4 | **App access token** (you create it, ≥ 24 random characters) | the token goes into the app (AI Connection Center); only its SHA‑256 goes on the server (`client_token_sha256`) | authenticating the tablet to your backend |
| 5 | **DNS name + server** for HTTPS (Caddy obtains a Let's Encrypt certificate) | `.env` → `FX3_DOMAIN` | HTTPS transport |
| 6 | Release signing keystore (already generated for 1.1.0, kept outside git) | `keystore.properties` (git‑ignored) | signed `app-release.apk` |

You may configure one, two or all three providers. Unconfigured providers show **"Needs API key on server"** and are
never routed to.

## Deploy the backend (Docker)
```bash
cd backend/deploy
cp .env.example .env                    # set FX3_DOMAIN and (optionally) models
mkdir -p secrets && chmod 700 secrets
printf '%s' 'sk-ant-…'  > secrets/claude_api_key
printf '%s' 'sk-…'      > secrets/openai_api_key
printf '%s' 'AIza…'     > secrets/gemini_api_key
TOKEN=$(openssl rand -base64 36 | tr -d '/+=' | cut -c1-40); echo "App token: $TOKEN"
printf '%s' "$TOKEN" | sha256sum | cut -d' ' -f1 > secrets/client_token_sha256
cp pricing.example.json pricing.json    # optional: fill in current prices (USD per million tokens)
docker compose up -d --build
curl https://$FX3_DOMAIN/v1/health      # {"status":"ok"}
```
Without Docker: `./gradlew :backend:installDist` and run `backend/build/install/fx3-ai-backend/bin/fx3-ai-backend` behind any
TLS reverse proxy, with the same `FX3_*` environment variables (or `FX3_*_FILE` pointing to secret files).

### Environment variables
| Variable | Default | Meaning |
|---|---|---|
| `FX3_CLAUDE_API_KEY[_FILE]`, `FX3_OPENAI_API_KEY[_FILE]`, `FX3_GEMINI_API_KEY[_FILE]` | – | provider keys (file form supports rotation) |
| `FX3_CLAUDE_MODEL` | `claude-opus-5-5` | Claude model for analysis |
| `FX3_OPENAI_MODEL` / `FX3_OPENAI_IMAGE_MODEL` | `gpt-5` / `gpt-image-1` | OpenAI models (set to models available to your account) |
| `FX3_GEMINI_MODEL` / `FX3_GEMINI_IMAGE_MODEL` | `gemini-2.5-flash` / `gemini-2.5-flash-image` | Gemini models |
| `FX3_<PROVIDER>_ENABLED` | `true` | operator kill‑switch per provider |
| `FX3_CLIENT_TOKEN_SHA256[_FILE]` | – | comma/newline separated SHA‑256 hashes of allowed app tokens |
| `FX3_PRICING_FILE` | – | JSON `{ "<model>": {"input_per_mtok_usd": x, "output_per_mtok_usd": y} }` |
| `FX3_USAGE_FILE` | `data/usage.jsonl` | usage log (no images/prompts/keys) |
| `FX3_PROVIDER_TIMEOUT_MS` | `90000` | per provider request timeout |
| `FX3_MAX_IMAGE_BYTES` | 8 MB | upload limit |

> Model defaults are suggestions only. If "Test connection" reports a model error, set the model variable to one
> listed in your provider console.

### Key rotation & disconnecting
* **Rotate a provider key:** overwrite the secret file (`secrets/openai_api_key`). The backend re‑reads it on the next request – no restart.
* **Rotate the app token:** add the new hash on a new line in `client_token_sha256`, update the token in the app, then remove the old hash.
* **Disconnect a provider:** in the app switch its card off (requests are then refused for that provider), or centrally with `FX3_<PROVIDER>_ENABLED=false`, or delete its key.
* **Disconnect the tablet:** AI Connection Center → *Remove token* (also deletes the Keystore key).

## Connect the app
1. **AI Connection Center** (rail) → Backend URL `https://your-domain` → Save.
2. Paste the app token → Save (it is encrypted immediately and never shown again).
3. **Check backend** → cards show configured / missing keys, models and pricing status.
4. **Test connection** on each card (a tiny text request; counted in usage).
5. Optional: monthly budgets (total / per provider) and warning threshold; upload resize size.

## Privacy rules implemented
* No photograph is ever uploaded automatically. Each run asks for **per‑provider consent**; the backend re‑checks consent
  and refuses to forward an image to a non‑consented provider (`consent_missing`).
* Uploaded images are a re‑encoded, resized copy (default 1600 px long edge) without EXIF/GPS. Originals never leave the device.
* Images are sent inline (base64) over HTTPS – no public image URLs are created.
* **Local‑only mode** (AI Connection Center or Settings) blocks every network call from the AI features.
* AI‑generated backgrounds send **only your text prompt**, never the customer photo.
* The usage log contains provider, model, task, token counts, cost (if known), duration and error kind – no content.

## Cost tracking
Costs are calculated only from token counts reported by the provider × prices you configured in `pricing.json`.
If either is missing the cost is shown as **unknown** (never estimated after the fact). Pre‑run estimates for
multi‑provider runs use documented image‑token approximations and are labelled as estimates.

## Verification status
* Request/response formats were tested against local stubs reproducing each API's documented format (see
  `backend/src/test/.../BackendTest.kt`). **No real provider call has been made**: no API keys were available.
* With keys: `FX3_LIVE_TESTS=1 FX3_CLAUDE_API_KEY=… ./gradlew :backend:test --tests '*liveProviders*'` runs real calls.
