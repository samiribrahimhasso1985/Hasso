"""Persistent studio configuration (JSON on disk) with secret masking."""
from __future__ import annotations

import copy
import json
import os
import secrets
import threading
from pathlib import Path
from typing import Any

BASE_DIR = Path(__file__).resolve().parents[1]
DATA_DIR = Path(os.getenv("NBSS_DATA_DIR", str(BASE_DIR / "data")))
CONFIG_PATH = DATA_DIR / "config.json"

SECRET_KEYS = {"password", "api_token", "token", "stream_key"}
MASK = "********"

CAMERA_IDS = ["cam1", "cam2", "cam3", "cam4"]


def default_config() -> dict[str, Any]:
    return {
        "api_token": secrets.token_urlsafe(24),
        "obs": {
            "enabled": True,
            "host": "127.0.0.1",
            "port": 4455,
            "password": "",
            "transition_cut": "Cut",
            "transition_fade": "Fade",
            "fade_duration_ms": 500,
        },
        "cameras": {
            cid: {
                "id": cid,
                "name": f"Camera {i}",
                "scene": f"CAM {i}",
                "ptz": {"driver": "none", "device": "", "address": 1, "baudrate": 9600},
                "presets": {},
            }
            for i, cid in enumerate(CAMERA_IDS, start=1)
        },
        "director_mode": "manual",
    }


def _merge(base: dict, override: dict) -> dict:
    out = copy.deepcopy(base)
    for k, v in override.items():
        if isinstance(v, dict) and isinstance(out.get(k), dict):
            out[k] = _merge(out[k], v)
        else:
            out[k] = v
    return out


def mask_secrets(value: Any) -> Any:
    """Return a deep copy with every secret field replaced by a mask."""
    if isinstance(value, dict):
        return {
            k: (MASK if k in SECRET_KEYS and v else mask_secrets(v))
            for k, v in value.items()
        }
    if isinstance(value, list):
        return [mask_secrets(v) for v in value]
    return value


class ConfigStore:
    """Thread-safe JSON config. Written atomically so a crash never leaves half a file."""

    def __init__(self, path: Path = CONFIG_PATH):
        self.path = path
        self._lock = threading.RLock()
        self.data = self._load()

    def _load(self) -> dict[str, Any]:
        defaults = default_config()
        if self.path.exists():
            try:
                stored = json.loads(self.path.read_text(encoding="utf-8"))
                data = _merge(defaults, stored)
                if not data.get("api_token"):
                    data["api_token"] = defaults["api_token"]
            except (OSError, json.JSONDecodeError):
                backup = self.path.with_suffix(".broken.json")
                self.path.replace(backup)
                data = defaults
        else:
            data = defaults
        self.data = data
        self.save()
        return data

    def save(self) -> None:
        with self._lock:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self.path.with_suffix(".tmp")
            tmp.write_text(json.dumps(self.data, ensure_ascii=False, indent=2), encoding="utf-8")
            os.replace(tmp, self.path)

    def update(self, fn) -> Any:
        with self._lock:
            result = fn(self.data)
            self.save()
            return result

    @property
    def token(self) -> str:
        return self.data["api_token"]
