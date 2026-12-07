import os
import sys
from pathlib import Path

os.environ["NBSS_NO_AUTOAPP"] = "1"
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import pytest
from fastapi.testclient import TestClient

from app.config import ConfigStore
from app.main import create_app
from tests.fake_obs import FakeOBS


@pytest.fixture
def store(tmp_path):
    return ConfigStore(tmp_path / "config.json")


@pytest.fixture
def fake_obs():
    server = FakeOBS()
    yield server
    server.stop()


@pytest.fixture
def client(store, fake_obs):
    def setup(data):
        data["obs"].update(host="127.0.0.1", port=fake_obs.port, password="obs-pass")
    store.update(setup)
    app = create_app(store)
    with TestClient(app) as c:
        c.headers["Authorization"] = f"Bearer {store.token}"
        yield c


@pytest.fixture
def offline_client(store):
    """OBS control switched off: rehearsal mode."""
    store.update(lambda d: d["obs"].__setitem__("enabled", False))
    with TestClient(create_app(store)) as c:
        c.headers["Authorization"] = f"Bearer {store.token}"
        yield c
