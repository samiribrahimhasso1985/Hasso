"""NBSS Studio Engine 0.4.0 — tablet-controlled studio on Windows 11.

Video path: USB cameras -> OBS Studio (one scene per camera, Studio Mode).
This API drives OBS over obs-websocket v5 and drives PTZ over VISCA serial or UVC.
Every /api route except /api/health requires `Authorization: Bearer <token>`.
"""
from __future__ import annotations

import logging
import os
import secrets
from contextlib import asynccontextmanager
import threading
from pathlib import Path
from typing import Callable, Literal

from fastapi import Depends, FastAPI, HTTPException
from fastapi.responses import FileResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, Field

from .config import CAMERA_IDS, ConfigStore, mask_secrets
from .obs_client import OBSClient, OBSError
from .ptz import PTZDriver, PTZError, build_driver

APP_VERSION = "0.4.0"
log = logging.getLogger("nbss")


# --- request models -----------------------------------------------------------
class PTZCommand(BaseModel):
    action: Literal["up", "down", "left", "right", "zoom_in", "zoom_out", "stop", "home"]
    speed: int = Field(default=30, ge=1, le=100)


class PTZSettings(BaseModel):
    driver: Literal["none", "mock", "uvc", "visca_serial"] = "none"
    device: str = Field(default="", max_length=120)
    address: int = Field(default=1, ge=1, le=7)
    baudrate: Literal[2400, 4800, 9600, 19200, 38400, 115200] = 9600


class CameraSettings(BaseModel):
    name: str = Field(min_length=1, max_length=40)
    scene: str = Field(min_length=1, max_length=80, description="OBS scene that shows this camera")
    ptz: PTZSettings = PTZSettings()


class OBSSettings(BaseModel):
    enabled: bool = True
    host: str = Field(default="127.0.0.1", max_length=100)
    port: int = Field(default=4455, ge=1, le=65535)
    password: str | None = Field(default=None, description="Omit to keep the current password")
    transition_cut: str = "Cut"
    transition_fade: str = "Fade"
    fade_duration_ms: int = Field(default=500, ge=0, le=10000)


# --- app factory --------------------------------------------------------------
def create_app(store: ConfigStore | None = None,
               obs_factory: Callable[[dict], OBSClient] | None = None) -> FastAPI:
    store = store or ConfigStore()
    obs_factory = obs_factory or (lambda c: OBSClient(c["host"], c["port"], c.get("password", "")))
    state = {"program": "cam1", "preview": "cam2", "transition": "cut", "streaming": False, "recording": False}
    drivers: dict[str, PTZDriver] = {}
    obs_holder: dict[str, OBSClient | None] = {"client": None}
    lock = threading.Lock()

    @asynccontextmanager
    async def lifespan(_app):
        yield
        for cid in list(drivers):
            reset_driver(cid)
        if obs_holder["client"]:
            obs_holder["client"].close()

    app = FastAPI(title="NBSS Studio Engine", version=APP_VERSION, lifespan=lifespan)

    log.warning("NBSS API token (enter it in the tablet app): %s", store.token)

    # -- helpers --
    bearer = HTTPBearer(auto_error=False, description="NBSS API token (data/config.json)")

    def require_token(creds: HTTPAuthorizationCredentials | None = Depends(bearer)) -> None:
        if creds is None or not secrets.compare_digest(creds.credentials, store.token):
            raise HTTPException(401, "Missing or wrong API token")

    def obs_cfg() -> dict:
        return store.data["obs"]

    def obs() -> OBSClient | None:
        """Return a live OBS client, or None when OBS control is switched off (rehearsal mode)."""
        if not obs_cfg()["enabled"]:
            return None
        if obs_holder["client"] is None:
            obs_holder["client"] = obs_factory(obs_cfg())
        return obs_holder["client"]

    def obs_call(request_type: str, data: dict | None = None) -> dict:
        client = obs()
        if client is None:
            return {}
        try:
            return client.request(request_type, data)
        except OBSError as exc:
            raise HTTPException(503, str(exc))

    def camera(cid: str) -> dict:
        cam = store.data["cameras"].get(cid)
        if cam is None:
            raise HTTPException(404, "Unknown camera")
        return cam

    def scene_to_cam(scene: str | None) -> str | None:
        for cid, cam in store.data["cameras"].items():
            if cam["scene"] == scene:
                return cid
        return None

    def driver_for(cid: str) -> PTZDriver | None:
        if cid not in drivers:
            try:
                d = build_driver(camera(cid)["ptz"])
            except PTZError as exc:
                raise HTTPException(503, str(exc))
            if d is None:
                return None
            drivers[cid] = d
        return drivers[cid]

    def reset_driver(cid: str) -> None:
        d = drivers.pop(cid, None)
        if d:
            d.close()

    def sync_from_obs() -> None:
        client = obs()
        if client is None:
            return
        try:
            prog = client.request("GetCurrentProgramScene").get("currentProgramSceneName")
            state["program"] = scene_to_cam(prog) or state["program"]
            try:
                prev = client.request("GetCurrentPreviewScene").get("currentPreviewSceneName")
                state["preview"] = scene_to_cam(prev) or state["preview"]
            except OBSError:
                pass  # Studio Mode off: no preview scene
            state["streaming"] = bool(client.request("GetStreamStatus").get("outputActive"))
            state["recording"] = bool(client.request("GetRecordStatus").get("outputActive"))
        except OBSError:
            pass

    def cameras_public() -> list[dict]:
        return [mask_secrets(store.data["cameras"][cid]) for cid in CAMERA_IDS]

    auth = [Depends(require_token)]

    # -- web control surface (public files; every action still needs the token) --
    static = Path(__file__).parent / "static"

    @app.get("/", include_in_schema=False)
    def web_app():
        return FileResponse(static / "index.html", headers={"Cache-Control": "no-cache"})

    @app.get("/manifest.webmanifest", include_in_schema=False)
    def manifest():
        return FileResponse(static / "manifest.webmanifest", media_type="application/manifest+json")

    @app.get("/icon.svg", include_in_schema=False)
    def icon():
        return FileResponse(static / "icon.svg", media_type="image/svg+xml")

    # -- public --
    @app.get("/api/health")
    def health():
        return {"status": "ok", "product": "NBSS", "version": APP_VERSION}

    # -- studio --
    @app.get("/api/studio", dependencies=auth)
    def studio_status():
        with lock:
            sync_from_obs()
            client = obs()
            return {
                **state,
                "director_mode": store.data["director_mode"],
                "obs_enabled": obs_cfg()["enabled"],
                "obs_connected": bool(client and client.connected),
                "cameras": cameras_public(),
            }

    @app.get("/api/cameras", dependencies=auth)
    def list_cameras():
        return cameras_public()

    @app.put("/api/cameras/{cid}", dependencies=auth)
    def configure_camera(cid: str, body: CameraSettings):
        camera(cid)

        def apply(data):
            cam = data["cameras"][cid]
            cam.update(name=body.name, scene=body.scene, ptz=body.ptz.model_dump())
            return mask_secrets(cam)

        result = store.update(apply)
        reset_driver(cid)
        return result

    @app.get("/api/cameras/{cid}/snapshot", dependencies=auth)
    def snapshot(cid: str, width: int = 320):
        scene = camera(cid)["scene"]
        if obs() is None:
            return {"image": None, "note": "OBS control is off"}
        data = obs_call("GetSourceScreenshot", {
            "sourceName": scene, "imageFormat": "jpg",
            "imageWidth": max(64, min(width, 1280)), "imageCompressionQuality": 70,
        })
        return {"image": data.get("imageData")}

    # -- PTZ --
    @app.post("/api/cameras/{cid}/ptz", dependencies=auth)
    def ptz(cid: str, command: PTZCommand):
        d = driver_for(cid)
        if d is None:
            return {"accepted": False, "sent_to_hardware": False,
                    "message": "No PTZ driver configured for this camera."}
        try:
            d.move(command.action, command.speed)
        except PTZError as exc:
            reset_driver(cid)
            raise HTTPException(503, str(exc))
        return {"accepted": True, "sent_to_hardware": d.hardware, "driver": d.name}

    @app.post("/api/cameras/{cid}/presets/{number}/save", dependencies=auth)
    def preset_save(cid: str, number: int):
        if not 0 <= number <= 127:
            raise HTTPException(422, "Preset must be 0..127")
        d = driver_for(cid)
        if d is None:
            raise HTTPException(409, "No PTZ driver configured for this camera")
        try:
            stored = d.preset_save(number)
        except PTZError as exc:
            raise HTTPException(503, str(exc))
        if stored is not None:
            store.update(lambda data: data["cameras"][cid]["presets"].__setitem__(str(number), stored))
        return {"saved": number, "sent_to_hardware": d.hardware}

    @app.post("/api/cameras/{cid}/presets/{number}/recall", dependencies=auth)
    def preset_recall(cid: str, number: int):
        if not 0 <= number <= 127:
            raise HTTPException(422, "Preset must be 0..127")
        d = driver_for(cid)
        if d is None:
            raise HTTPException(409, "No PTZ driver configured for this camera")
        try:
            d.preset_recall(number, camera(cid)["presets"].get(str(number)))
        except PTZError as exc:
            raise HTTPException(503, str(exc))
        return {"recalled": number, "sent_to_hardware": d.hardware}

    # -- mixer (OBS Studio Mode) --
    @app.post("/api/mixer/preview/{cid}", dependencies=auth)
    def set_preview(cid: str):
        scene = camera(cid)["scene"]
        with lock:
            obs_call("SetStudioModeEnabled", {"studioModeEnabled": True})
            obs_call("SetCurrentPreviewScene", {"sceneName": scene})
            state["preview"] = cid
            return {"preview": cid, "simulated": obs() is None}

    @app.post("/api/mixer/take", dependencies=auth)
    def take(transition: Literal["cut", "fade"] = "cut"):
        cfg = obs_cfg()
        with lock:
            name = cfg["transition_cut"] if transition == "cut" else cfg["transition_fade"]
            obs_call("SetStudioModeEnabled", {"studioModeEnabled": True})
            obs_call("SetCurrentSceneTransition", {"transitionName": name})
            if transition == "fade":
                obs_call("SetCurrentSceneTransitionDuration", {"transitionDuration": max(50, cfg["fade_duration_ms"])})
            obs_call("TriggerStudioModeTransition")
            state["program"], state["preview"] = state["preview"], state["program"]
            state["transition"] = transition
            return {"program": state["program"], "preview": state["preview"],
                    "transition": transition, "simulated": obs() is None}

    @app.post("/api/director/mode/{mode}", dependencies=auth)
    def set_director_mode(mode: Literal["manual", "assist", "automatic"]):
        store.update(lambda data: data.__setitem__("director_mode", mode))
        return {"director_mode": mode, "note": "Mode is stored; automatic switching is not implemented yet."}

    # -- stream & record (destination and key are configured inside OBS, never sent over this API) --
    def output(kind: str, start: bool):
        req = {("stream", True): "StartStream", ("stream", False): "StopStream",
               ("record", True): "StartRecord", ("record", False): "StopRecord"}[(kind, start)]
        with lock:
            data = obs_call(req)
            key = "streaming" if kind == "stream" else "recording"
            state[key] = start
            result = {key: start, "simulated": obs() is None}
            if kind == "record" and not start and data.get("outputPath"):
                result["file"] = data["outputPath"]
            return result

    @app.post("/api/stream/start", dependencies=auth)
    def stream_start():
        return output("stream", True)

    @app.post("/api/stream/stop", dependencies=auth)
    def stream_stop():
        return output("stream", False)

    @app.post("/api/recording/start", dependencies=auth)
    def record_start():
        return output("record", True)

    @app.post("/api/recording/stop", dependencies=auth)
    def record_stop():
        return output("record", False)

    # -- settings --
    @app.get("/api/settings", dependencies=auth)
    def get_settings():
        return mask_secrets({k: v for k, v in store.data.items() if k != "cameras"})

    @app.put("/api/settings/obs", dependencies=auth)
    def put_obs(body: OBSSettings):
        def apply(data):
            new = body.model_dump()
            if new["password"] is None:
                new["password"] = data["obs"].get("password", "")
            data["obs"] = new
            return mask_secrets(new)

        result = store.update(apply)
        old = obs_holder["client"]
        obs_holder["client"] = None
        if old:
            old.close()
        return result

    return app


# Tests build their own app with create_app(); uvicorn imports this one.
app = None if os.getenv("NBSS_NO_AUTOAPP") else create_app()
