"""Sony VISCA over RS-232/RS-485 (USB-to-serial adapter, e.g. COM3).

Tenveo USB PTZ cameras list VISCA/Pelco on their RS-232/RS-485 port. Byte layout
follows the public VISCA command set: 8x = camera address x (1..7), FF terminates.
"""
from __future__ import annotations

import threading

from .base import PTZDriver, PTZError, scale

PAN_MAX = 0x18   # 24
TILT_MAX = 0x14  # 20
ZOOM_MAX = 0x07

_DIRECTIONS = {
    "up": (0x03, 0x01),
    "down": (0x03, 0x02),
    "left": (0x01, 0x03),
    "right": (0x02, 0x03),
    "stop": (0x03, 0x03),
}


def header(address: int) -> int:
    if not 1 <= address <= 7:
        raise PTZError("VISCA address must be 1..7")
    return 0x80 + address


def cmd_pan_tilt(address: int, action: str, speed: int) -> bytes:
    pan_dir, tilt_dir = _DIRECTIONS[action]
    vv = scale(speed, 0x01, PAN_MAX)
    ww = scale(speed, 0x01, TILT_MAX)
    return bytes([header(address), 0x01, 0x06, 0x01, vv, ww, pan_dir, tilt_dir, 0xFF])


def cmd_zoom(address: int, action: str, speed: int) -> bytes:
    p = scale(speed, 0x00, ZOOM_MAX)
    code = {"zoom_in": 0x20 | p, "zoom_out": 0x30 | p, "zoom_stop": 0x00}[action]
    return bytes([header(address), 0x01, 0x04, 0x07, code, 0xFF])


def cmd_home(address: int) -> bytes:
    return bytes([header(address), 0x01, 0x06, 0x04, 0xFF])


def cmd_preset(address: int, number: int, save: bool) -> bytes:
    if not 0 <= number <= 127:
        raise PTZError("Preset number must be 0..127")
    return bytes([header(address), 0x01, 0x04, 0x3F, 0x01 if save else 0x02, number, 0xFF])


class ViscaSerialDriver(PTZDriver):
    name = "visca_serial"
    hardware = True

    def __init__(self, port: str, address: int = 1, baudrate: int = 9600, serial_factory=None):
        if not port:
            raise PTZError("Set the serial port (e.g. COM3) for this camera")
        self.address = address
        self._lock = threading.Lock()
        if serial_factory is None:
            try:
                import serial  # pyserial
            except ImportError as exc:
                raise PTZError("pyserial is not installed (pip install pyserial)") from exc
            serial_factory = lambda: serial.Serial(port, baudrate=baudrate, timeout=0.5)  # noqa: E731
        try:
            self._port = serial_factory()
        except Exception as exc:
            raise PTZError(f"Cannot open {port}: {exc}") from exc

    def _write(self, data: bytes) -> None:
        with self._lock:
            try:
                self._port.write(data)
            except Exception as exc:
                raise PTZError(f"Serial write failed: {exc}") from exc

    def move(self, action, speed):
        if action in _DIRECTIONS:
            self._write(cmd_pan_tilt(self.address, action, speed))
            if action == "stop":
                self._write(cmd_zoom(self.address, "zoom_stop", 1))
        elif action in ("zoom_in", "zoom_out"):
            self._write(cmd_zoom(self.address, action, speed))
        elif action == "home":
            self._write(cmd_home(self.address))
        else:
            raise PTZError(f"Unknown action {action}")

    def preset_save(self, number):
        self._write(cmd_preset(self.address, number, save=True))
        return None  # stored inside the camera

    def preset_recall(self, number, stored):
        self._write(cmd_preset(self.address, number, save=False))

    def close(self):
        try:
            self._port.close()
        except Exception:
            pass
