from __future__ import annotations

from .base import PTZDriver, PTZError


class MockDriver(PTZDriver):
    """Records commands; never touches hardware. For tests and tablet rehearsal."""

    name = "mock"
    hardware = False

    def __init__(self):
        self.log: list[tuple] = []
        self.position = {"pan": 0, "tilt": 0, "zoom": 0}

    def move(self, action, speed):
        self.log.append(("move", action, speed))

    def preset_save(self, number):
        self.log.append(("save", number))
        return dict(self.position)

    def preset_recall(self, number, stored):
        self.log.append(("recall", number))


def build_driver(ptz_cfg: dict) -> PTZDriver | None:
    kind = ptz_cfg.get("driver", "none")
    if kind == "none":
        return None
    if kind == "mock":
        return MockDriver()
    if kind == "visca_serial":
        from .visca import ViscaSerialDriver

        return ViscaSerialDriver(
            ptz_cfg.get("device", ""),
            address=int(ptz_cfg.get("address", 1)),
            baudrate=int(ptz_cfg.get("baudrate", 9600)),
        )
    if kind == "uvc":
        from .uvc import UVCDriver

        return UVCDriver(ptz_cfg.get("device", ""))
    raise PTZError(f"Unknown PTZ driver '{kind}'")


__all__ = ["PTZDriver", "PTZError", "MockDriver", "build_driver"]
