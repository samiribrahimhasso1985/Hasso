import json

import pytest
from fastapi.testclient import TestClient

from app.config import ConfigStore
from app.main import create_app
from app.ptz import MockDriver
from app.ptz.visca import cmd_home, cmd_pan_tilt, cmd_preset, cmd_zoom, ViscaSerialDriver
from app.ptz.uvc import UVCDriver
from app.ptz.base import PTZError


# --- security -----------------------------------------------------------------
def test_health_is_public_and_leaks_nothing(store):
    c = TestClient(create_app(store))
    r = c.get("/api/health")
    assert r.status_code == 200
    assert store.token not in r.text


@pytest.mark.parametrize("path", ["/api/studio", "/api/cameras", "/api/settings"])
def test_api_requires_token(store, path):
    c = TestClient(create_app(store))
    assert c.get(path).status_code == 401
    assert c.get(path, headers={"Authorization": "Bearer wrong"}).status_code == 401


def test_secrets_are_masked(client, store):
    store.update(lambda d: d["obs"].__setitem__("password", "super-secret"))
    r = client.get("/api/settings")
    assert "super-secret" not in r.text and store.token not in r.text
    assert r.json()["obs"]["password"] == "********"


def test_updating_obs_without_password_keeps_it(client, store):
    store.update(lambda d: d["obs"].__setitem__("password", "keep-me"))
    r = client.put("/api/settings/obs", json={"host": "127.0.0.1", "port": 4455})
    assert r.status_code == 200
    assert store.data["obs"]["password"] == "keep-me"


def test_no_raw_ffmpeg_or_url_endpoints(client):
    # Old v0.3 accepted arbitrary input/output URLs and passed them to FFmpeg.
    routes = {r.path for r in client.app.routes}
    assert all("ffmpeg" not in p for p in routes)
    r = client.post("/api/stream/start", json={"input_url": "file:C:/secret", "output_url": "C:/x"})
    assert r.status_code == 200 and "input_url" not in r.text


# --- persistence ----------------------------------------------------------------
def test_config_persists_and_token_is_stable(tmp_path):
    s1 = ConfigStore(tmp_path / "c.json")
    s1.update(lambda d: d["cameras"]["cam1"].__setitem__("name", "Wide"))
    s2 = ConfigStore(tmp_path / "c.json")
    assert s2.data["cameras"]["cam1"]["name"] == "Wide"
    assert s2.token == s1.token


def test_broken_config_is_backed_up(tmp_path):
    p = tmp_path / "c.json"
    p.write_text("{not json")
    s = ConfigStore(p)
    assert s.data["cameras"]["cam1"]["scene"] == "CAM 1"
    assert (tmp_path / "c.broken.json").exists()


# --- mixer through OBS ---------------------------------------------------------
def test_preview_and_take_drive_obs(client, fake_obs):
    assert client.post("/api/mixer/preview/cam3").status_code == 200
    assert fake_obs.preview == "CAM 3" and fake_obs.studio_mode
    r = client.post("/api/mixer/take?transition=cut")
    assert r.status_code == 200
    assert r.json()["program"] == "cam3"
    assert fake_obs.program == "CAM 3"
    assert ("SetCurrentSceneTransition", {"transitionName": "Cut"}) in fake_obs.requests


def test_fade_sets_duration(client, fake_obs):
    client.post("/api/mixer/preview/cam2")
    client.post("/api/mixer/take?transition=fade")
    names = [r[0] for r in fake_obs.requests]
    assert "SetCurrentSceneTransitionDuration" in names
    assert fake_obs.transition == "Fade"


def test_studio_status_syncs_from_obs(client, fake_obs):
    fake_obs.program = "CAM 4"
    fake_obs.streaming = True
    s = client.get("/api/studio").json()
    assert s["program"] == "cam4" and s["streaming"] is True and s["obs_connected"] is True


def test_missing_obs_scene_reports_clear_error(client, store):
    client.put("/api/cameras/cam2", json={"name": "Cam 2", "scene": "Does Not Exist"})
    r = client.post("/api/mixer/preview/cam2")
    assert r.status_code == 503 and "Does Not Exist" in r.json()["detail"]


def test_wrong_obs_password_is_reported(store, fake_obs):
    store.update(lambda d: d["obs"].update(port=fake_obs.port, password="wrong"))
    with TestClient(create_app(store)) as c:
        c.headers["Authorization"] = f"Bearer {store.token}"
        r = c.post("/api/mixer/preview/cam1")
    assert r.status_code == 503


def test_obs_unreachable_is_503_not_crash(store):
    store.update(lambda d: d["obs"].update(port=1, host="127.0.0.1"))
    with TestClient(create_app(store)) as c:
        c.headers["Authorization"] = f"Bearer {store.token}"
        assert c.post("/api/mixer/take").status_code == 503


def test_record_stop_returns_file(client, fake_obs):
    assert client.post("/api/recording/start").json()["recording"] is True
    r = client.post("/api/recording/stop").json()
    assert r["recording"] is False and r["file"].endswith(".mkv")


def test_snapshot(client):
    r = client.get("/api/cameras/cam1/snapshot")
    assert r.json()["image"].startswith("data:image/jpg;base64,")


def test_rehearsal_mode_without_obs(offline_client):
    r = offline_client.post("/api/mixer/preview/cam4")
    assert r.json()["simulated"] is True
    assert offline_client.post("/api/mixer/take").json()["program"] == "cam4"


# --- PTZ ------------------------------------------------------------------------
def test_ptz_without_driver_never_claims_hardware(client):
    r = client.post("/api/cameras/cam1/ptz", json={"action": "left", "speed": 25})
    assert r.status_code == 200
    assert r.json()["sent_to_hardware"] is False and r.json()["accepted"] is False


def test_ptz_mock_driver_and_software_presets(client, store):
    client.put("/api/cameras/cam1", json={"name": "Cam 1", "scene": "CAM 1", "ptz": {"driver": "mock"}})
    r = client.post("/api/cameras/cam1/ptz", json={"action": "zoom_in", "speed": 50})
    assert r.json() == {"accepted": True, "sent_to_hardware": False, "driver": "mock"}
    assert client.post("/api/cameras/cam1/presets/3/save").status_code == 200
    assert "3" in store.data["cameras"]["cam1"]["presets"]
    assert client.post("/api/cameras/cam1/presets/3/recall").status_code == 200


def test_bad_serial_port_is_503(client):
    client.put("/api/cameras/cam2", json={"name": "Cam 2", "scene": "CAM 2",
                                          "ptz": {"driver": "visca_serial", "device": "COM_DOES_NOT_EXIST"}})
    r = client.post("/api/cameras/cam2/ptz", json={"action": "up"})
    assert r.status_code == 503 and "COM_DOES_NOT_EXIST" in r.json()["detail"]


def test_invalid_ptz_input_rejected(client):
    assert client.post("/api/cameras/cam1/ptz", json={"action": "spin"}).status_code == 422
    assert client.post("/api/cameras/cam1/ptz", json={"action": "up", "speed": 500}).status_code == 422
    assert client.post("/api/cameras/cam9/ptz", json={"action": "up"}).status_code == 404


# --- VISCA bytes (public VISCA command set) ---------------------------------------
def test_visca_bytes():
    assert cmd_pan_tilt(1, "up", 1) == bytes.fromhex("8101060101010301FF")
    assert cmd_pan_tilt(1, "left", 100) == bytes.fromhex("8101060118140103FF")
    assert cmd_pan_tilt(2, "stop", 50) == bytes.fromhex("82010601") + cmd_pan_tilt(2, "stop", 50)[4:6] + bytes.fromhex("0303FF")
    assert cmd_zoom(1, "zoom_in", 100) == bytes.fromhex("8101040727FF")
    assert cmd_zoom(1, "zoom_out", 1) == bytes.fromhex("8101040730FF")
    assert cmd_zoom(1, "zoom_stop", 1) == bytes.fromhex("8101040700FF")
    assert cmd_home(1) == bytes.fromhex("81010604FF")
    assert cmd_preset(1, 5, save=True) == bytes.fromhex("8101043F0105FF")
    assert cmd_preset(1, 5, save=False) == bytes.fromhex("8101043F0205FF")
    with pytest.raises(PTZError):
        cmd_home(9)


class FakeSerial:
    def __init__(self):
        self.out = b""

    def write(self, b):
        self.out += b

    def close(self):
        pass


def test_visca_driver_stop_also_stops_zoom():
    port = FakeSerial()
    d = ViscaSerialDriver("COM3", serial_factory=lambda: port)
    d.move("stop", 30)
    assert port.out.endswith(bytes.fromhex("8101040700FF"))


class FakeUVCCam:
    def __init__(self):
        self.pan, self.tilt, self.zoom = 0, 0, 100

    def pan_relative(self, v): self.pan += v
    def tilt_relative(self, v): self.tilt += v
    def zoom_relative(self, v): self.zoom += v


class FakeDuvc:
    cam = FakeUVCCam()

    @classmethod
    def find_camera(cls, name):
        if name != "Tenveo":
            raise RuntimeError("not found")
        return cls.cam


def test_uvc_driver_moves_and_presets():
    d = UVCDriver("Tenveo", backend=FakeDuvc)
    d.move("right", 100)
    d.move("up", 1)
    assert FakeDuvc.cam.pan == 15 and FakeDuvc.cam.tilt == 1
    saved = d.preset_save(1)
    d.move("home", 10)
    assert FakeDuvc.cam.pan == 0
    d.preset_recall(1, saved)
    assert FakeDuvc.cam.pan == 15
    with pytest.raises(PTZError):
        UVCDriver("Other", backend=FakeDuvc)


def test_web_app_served_without_secrets(store):
    c = TestClient(create_app(store))
    r = c.get("/")
    assert r.status_code == 200 and "NBSS" in r.text and store.token not in r.text
    assert c.get("/manifest.webmanifest").json()["short_name"] == "NBSS"
    assert c.get("/icon.svg").status_code == 200
