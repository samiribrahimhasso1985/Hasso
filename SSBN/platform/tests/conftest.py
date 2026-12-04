"""Test setup. Runs on SQLite by default; set SSBN_TEST_DATABASE_URL to a
PostgreSQL URL to run the same suite against PostgreSQL."""
from __future__ import annotations

import os

import pytest
from fastapi.testclient import TestClient

TEST_DB = os.getenv("SSBN_TEST_DATABASE_URL")


@pytest.fixture(scope="session")
def app(tmp_path_factory):
    os.environ["SSBN_ENV"] = "test"
    os.environ["SSBN_DATABASE_URL"] = TEST_DB or f"sqlite:///{tmp_path_factory.mktemp('db') / 'ssbn.db'}"
    from ssbn import config, db

    config.get_settings.cache_clear()
    db.reset_engine()
    from ssbn import models  # noqa: F401

    db.Base.metadata.drop_all(db.get_engine())
    db.init_db()
    from ssbn import synthetic

    synthetic.run(patients=12, seed=7, governorates=2, db=next(db.get_db()))
    from ssbn.main import app as fastapi_app

    return fastapi_app


@pytest.fixture(scope="session")
def client(app):
    with TestClient(app) as c:
        yield c


@pytest.fixture(scope="session")
def token(client):
    cache: dict[str, str] = {}

    def get(username: str) -> dict:
        if username not in cache:
            r = client.post("/auth/dev-token", json={"username": username})
            assert r.status_code == 200, r.text
            cache[username] = r.json()["access_token"]
        return {"Authorization": f"Bearer {cache[username]}"}

    return get


# Synthetic staff created by the generator for the first two governorates.
BGD_DOCTOR = "doctor.syn-bgd-p1"
BGD_NURSE = "nurse.syn-bgd-p1"
BGD_REGISTRAR = "registrar.syn-bgd-p1"
BGD_LAB = "lab_tech.syn-bgd-l1"
BSR_DOCTOR = "doctor.syn-bsr-p1"
AUDITOR = "auditor.national"
ADMIN = "admin.national"
