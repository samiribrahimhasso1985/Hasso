"""Check which PTZ path works with YOUR cameras before using the tablet.

Run on the Windows studio PC from the backend folder:
    .venv\\Scripts\\python ptz_probe.py            -> list USB cameras and serial ports
    .venv\\Scripts\\python ptz_probe.py uvc "Tenveo" -> nudge a USB camera right then back
    .venv\\Scripts\\python ptz_probe.py visca COM3   -> nudge a camera on serial port COM3
Each test moves the camera a few degrees only.
"""
from __future__ import annotations

import sys
import time


def list_everything():
    print("== USB cameras (UVC / DirectShow) ==")
    try:
        import duvc_ctl as duvc
        for i, dev in enumerate(duvc.list_devices()):
            print(f"  [{i}] {getattr(dev, 'name', dev)}")
    except ImportError:
        print("  duvc-ctl not installed: pip install duvc-ctl  (Windows only)")
    except Exception as exc:
        print(f"  could not list: {exc}")
    print("== Serial ports (for VISCA over RS-232/RS-485 adapters) ==")
    try:
        from serial.tools import list_ports
        ports = list(list_ports.comports())
        for p in ports:
            print(f"  {p.device}  {p.description}")
        if not ports:
            print("  none found")
    except ImportError:
        print("  pyserial not installed: pip install pyserial")


def probe(driver_name: str, target: str):
    sys.path.insert(0, ".")
    from app.ptz import build_driver
    cfg = {"driver": "uvc" if driver_name == "uvc" else "visca_serial", "device": target}
    d = build_driver(cfg)
    print(f"Opened {target} with {d.name}. Moving right...")
    d.move("right", 30)
    time.sleep(0.6)
    d.move("stop", 30)
    time.sleep(0.5)
    print("Moving left...")
    d.move("left", 30)
    time.sleep(0.6)
    d.move("stop", 30)
    d.close()
    print("Did the camera move right then left? If yes, use this driver in NBSS settings.")


if __name__ == "__main__":
    if len(sys.argv) == 1:
        list_everything()
    elif len(sys.argv) == 3 and sys.argv[1] in ("uvc", "visca"):
        probe(sys.argv[1], sys.argv[2])
    else:
        print(__doc__)
