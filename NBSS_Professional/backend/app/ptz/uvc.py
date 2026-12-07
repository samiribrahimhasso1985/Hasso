"""PTZ over the camera's own USB cable (UVC camera controls via Windows DirectShow).

Uses the open-source `duvc-ctl` library (Windows only). Many USB PTZ cameras expose
pan/tilt/zoom this way, but support and units vary by model and firmware, so this
driver is best-effort: run `ptz_probe.py` on the studio PC first to confirm.
UVC has no camera-side presets, so presets are stored in NBSS (pan/tilt/zoom values).
"""
from __future__ import annotations

import threading

from .base import PTZDriver, PTZError, scale


class UVCDriver(PTZDriver):
    name = "uvc"
    hardware = True

    def __init__(self, device_name: str, backend=None):
        if not device_name:
            raise PTZError("Set the camera's Windows device name (see ptz_probe.py)")
        self._lock = threading.Lock()
        if backend is None:
            try:
                import duvc_ctl as backend  # type: ignore
            except ImportError as exc:
                raise PTZError("duvc-ctl is not installed (Windows only: pip install duvc-ctl)") from exc
        try:
            self.cam = backend.find_camera(device_name)
        except Exception as exc:
            raise PTZError(f"USB camera '{device_name}' not found: {exc}") from exc

    def _do(self, fn):
        with self._lock:
            try:
                return fn()
            except Exception as exc:
                raise PTZError(f"Camera refused the command (UVC PTZ may be unsupported): {exc}") from exc

    def move(self, action, speed):
        step = scale(speed, 1, 15)
        cam = self.cam
        ops = {
            "left": lambda: cam.pan_relative(-step),
            "right": lambda: cam.pan_relative(step),
            "up": lambda: cam.tilt_relative(step),
            "down": lambda: cam.tilt_relative(-step),
            "zoom_in": lambda: cam.zoom_relative(max(1, step // 3)),
            "zoom_out": lambda: cam.zoom_relative(-max(1, step // 3)),
            "stop": lambda: None,  # relative moves stop on their own
            "home": lambda: (setattr(cam, "pan", 0), setattr(cam, "tilt", 0)),
        }
        if action not in ops:
            raise PTZError(f"Unknown action {action}")
        self._do(ops[action])

    def preset_save(self, number):
        return self._do(lambda: {"pan": self.cam.pan, "tilt": self.cam.tilt, "zoom": self.cam.zoom})

    def preset_recall(self, number, stored):
        if not stored:
            raise PTZError(f"Preset {number} has not been saved yet")

        def apply():
            self.cam.pan = stored["pan"]
            self.cam.tilt = stored["tilt"]
            self.cam.zoom = stored["zoom"]

        self._do(apply)

    def close(self):
        close = getattr(self.cam, "close", None)
        if close:
            try:
                close()
            except Exception:
                pass
