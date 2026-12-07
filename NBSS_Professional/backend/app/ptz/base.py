from __future__ import annotations

from typing import Literal

Action = Literal["up", "down", "left", "right", "zoom_in", "zoom_out", "stop", "home"]


class PTZError(Exception):
    """The PTZ device could not be reached or refused the command."""


class PTZDriver:
    """Interface every camera-control driver implements.

    `hardware` tells the API whether commands really leave the PC. The mock
    driver returns False, so the tablet never claims a camera moved when it did not.
    """

    name = "base"
    hardware = False

    def move(self, action: Action, speed: int) -> None:  # speed: 1..100
        raise NotImplementedError

    def preset_save(self, number: int) -> dict | None:
        """Store the current position. May return data to persist (software presets)."""
        raise NotImplementedError

    def preset_recall(self, number: int, stored: dict | None) -> None:
        raise NotImplementedError

    def close(self) -> None:
        pass


def scale(speed: int, low: int, high: int) -> int:
    """Map 1..100 onto a device range, clamped."""
    speed = max(1, min(100, int(speed)))
    return low + round((speed - 1) * (high - low) / 99)
