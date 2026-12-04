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


# ------------------------------------------------------- credentialing helpers --

@pytest.fixture(scope="session")
def moh_second(client, directory):
    """The second federal MoH officer: gives professional approval to files
    opened by the first (four eyes)."""
    first = find_staff(directory, MOH_FEDERAL)
    other = next(d for d in directory if d["role"] == "moh_registrar" and d["authority"] == "federal_moh"
                 and d["assignment_id"] != first["assignment_id"])
    return bearer(sign_in(client, other["health_id"], other["assignment_id"]))


def documents_for(role: str, specialty: str | None = None) -> list[dict]:
    from datetime import date, timedelta
    docs = [{"kind": "moh_letter", "reference": f"SYN-MOH-{random.randrange(10**6)}", "issuer": "SYN MoH"},
            {"kind": "qualification", "title": "MBChB", "reference": f"SYN-DEG-{random.randrange(10**6)}",
             "issuer": "SYN University of Baghdad", "issued_on": "2010-07-01"}]
    if role in ("doctor", "nurse", "pharmacist"):
        docs.append({"kind": "practice_license", "reference": f"SYN-LIC-{random.randrange(10**6)}",
                     "issuer": "SYN Iraqi Medical Syndicate",
                     "expires_on": (date.today() + timedelta(days=365)).isoformat()})
    if role == "doctor" and specialty not in (None, "general_practice"):
        docs.append({"kind": "specialty_certificate", "title": f"Board — {specialty}",
                     "reference": f"SYN-SPC-{random.randrange(10**6)}", "issuer": "SYN Iraqi Board"})
    return docs


def activate_role(client, opener: dict, approver: dict, person_id: str, body: dict) -> dict:
    """Run the whole credentialing workflow and return the active role."""
    body = {**body, "documents": body.get("documents") or documents_for(body["role"], body.get("specialty"))}
    r = client.post(f"/persons/{person_id}/roles", json=body, headers=opener)
    assert r.status_code == 201, r.text
    a = r.json()
    for d in client.get(f"/roles/{a['id']}/credentials", headers=opener).json()["documents"]:
        v = client.post(f"/credential-documents/{d['id']}/verify", json={"method": "registry_check"}, headers=opener)
        assert v.status_code == 200, v.text
    assert client.post(f"/roles/{a['id']}/approve", headers=approver).status_code == 200
    r = client.post(f"/roles/{a['id']}/activate", headers=opener)
    assert r.status_code == 200, r.text
    return r.json()
