"""Test setup. Runs on SQLite by default; set SSBN_TEST_DATABASE_URL to a
PostgreSQL URL to run the same suite against PostgreSQL."""
from __future__ import annotations

import os
import random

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

    engine = db.get_engine()
    if engine.dialect.name == "postgresql":
        # Throwaway test database: start from an empty schema so tables left
        # by an older schema version cannot interfere.
        from sqlalchemy import text
        with engine.begin() as conn:
            conn.execute(text("DROP SCHEMA public CASCADE; CREATE SCHEMA public;"))
    else:
        db.Base.metadata.drop_all(engine)
    db.init_db()
    from ssbn import synthetic

    synthetic.run(patients=12, seed=7, db=next(db.get_db()))
    from ssbn.main import app as fastapi_app

    return fastapi_app


@pytest.fixture(scope="session")
def client(app):
    with TestClient(app) as c:
        yield c


@pytest.fixture(scope="session")
def directory(client):
    return client.get("/auth/dev-directory").json()


def find_staff(directory, who: tuple) -> dict:
    role, facility, *authority = who
    for d in directory:
        if d["role"] == role and d["facility_code"] == facility and (not authority or d["authority"] == authority[0]):
            return d
    raise LookupError(who)


@pytest.fixture(scope="session")
def token(client, directory):
    """token(("doctor", "SYN-BGD-P1")) -> auth header for that synthetic
    person, switched into that professional portal."""
    cache: dict[tuple, str] = {}

    def get(who: tuple) -> dict:
        if who not in cache:
            d = find_staff(directory, who)
            cache[who] = sign_in(client, d["health_id"], d["assignment_id"])
        return {"Authorization": f"Bearer {cache[who]}"}

    return get


def sign_in(client, health_id: str, assignment_id: str | None = None) -> str:
    r = client.post("/auth/dev-token", json={"health_id": health_id})
    assert r.status_code == 200, r.text
    tok = r.json()["access_token"]
    if assignment_id is None:
        return tok
    r = client.post("/auth/switch", json={"assignment_id": assignment_id}, headers={"Authorization": f"Bearer {tok}"})
    assert r.status_code == 200, r.text
    return r.json()["access_token"]


def bearer(tok: str) -> dict:
    return {"Authorization": f"Bearer {tok}"}


def civil_id() -> str:
    return "SYN" + "".join(str(random.randrange(1, 10)) for _ in range(10))


# Synthetic staff created by the generator.
BGD_DOCTOR = ("doctor", "SYN-BGD-P1")
BGD_NURSE = ("nurse", "SYN-BGD-P1")
BGD_REGISTRAR = ("registrar", "SYN-BGD-P1")
BGD_LAB = ("lab_tech", "SYN-BGD-L1")
BSR_DOCTOR = ("doctor", "SYN-BSR-P1")
AUDITOR = ("auditor", None)
ADMIN = ("admin", None)
MOH_FEDERAL = ("moh_registrar", None, "federal_moh")
MOH_KRG = ("moh_registrar", None, "krg_moh")
