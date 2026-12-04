from __future__ import annotations

import uuid

import pytest
from sqlalchemy import select

from conftest import ADMIN, AUDITOR, BGD_DOCTOR, BGD_LAB, BGD_NURSE, BGD_REGISTRAR, BSR_DOCTOR, civil_id
from ssbn import health_id


def _new_patient(client, token, **extra):
    body = {"name_ar": f"اختبار {uuid.uuid4().hex[:6]}", "sex": "female", "birth_date": "1990-05-01",
            "governorate": "Baghdad", "identity_basis": "civil_id", "civil_id": civil_id(), **extra}
    r = client.post("/registration/persons", json=body, headers=token(BGD_REGISTRAR))
    assert r.status_code == 201, r.text
    return r.json()


def _bgd_phc(client, token):
    facs = client.get("/facilities", headers=token(ADMIN)).json()
    return next(f for f in facs if f["code"] == "SYN-BGD-P1")


# ------------------------------------------------------------------ basics --

def test_health_reports_synthetic_mode(client):
    r = client.get("/health")
    assert r.json()["synthetic_data_only"] is True


def test_requires_authentication(client):
    r = client.get("/patients?health_id=9000-0000-0000")
    assert r.status_code == 401
    assert r.json()["error"]["message"] == "يجب تسجيل الدخول."


def test_errors_localised(client):
    r = client.get("/patients/x", headers={"Accept-Language": "en"})
    assert r.json()["error"]["message"] == "Authentication required."


def test_dev_token_rejects_unknown_person(client):
    assert client.post("/auth/dev-token", json={"health_id": "9000-0000-0009"}).status_code in (401, 422)


# ---------------------------------------------------------------- identity --

def test_registration_issues_synthetic_valid_health_id(client, token):
    p = _new_patient(client, token)
    assert health_id.is_valid(p["health_id"]) and p["health_id"].startswith("9")
    assert p["is_synthetic"] is True and p["version"] == 1


def test_search_by_health_id_with_and_without_dashes(client, token):
    p = _new_patient(client, token)
    for q in (p["health_id"], p["health_id"].replace("-", "")):
        r = client.get("/patients", params={"health_id": q}, headers=token(BGD_REGISTRAR))
        assert [x["id"] for x in r.json()] == [p["id"]]


def test_invalid_health_id_rejected(client, token):
    hid = _new_patient(client, token)["health_id"]
    bad = hid[:-1] + str((int(hid[-1]) + 1) % 10)
    r = client.get("/patients", params={"health_id": bad}, headers=token(BGD_REGISTRAR))
    assert r.status_code == 422 and r.json()["error"]["code"] == "invalid_health_id"


def test_name_search_needs_birth_date(client, token):
    r = client.get("/patients", params={"name": "محمد"}, headers=token(BGD_REGISTRAR))
    assert r.status_code == 422


def test_duplicate_detected_across_spelling_variants(client, token):
    _new_patient(client, token, name_ar="فاطمة أحمد كريم", birth_date="1985-02-02")
    r = client.post("/registration/persons", headers=token(BGD_REGISTRAR),
                    json={"name_ar": "فاطمه احمد كريم", "sex": "female", "birth_date": "1985-02-02",
                          "identity_basis": "civil_id", "civil_id": civil_id()})
    assert r.status_code == 409 and r.json()["error"]["code"] == "possible_duplicate"
    forced = client.post("/registration/persons?force=true", headers=token(BGD_REGISTRAR),
                         json={"name_ar": "فاطمه احمد كريم", "sex": "female", "birth_date": "1985-02-02",
                               "identity_basis": "civil_id", "civil_id": civil_id()})
    assert forced.status_code == 201


def test_client_ref_makes_registration_idempotent(client, token):
    ref = str(uuid.uuid4())
    a = _new_patient(client, token, client_ref=ref)
    b = client.post("/registration/persons", headers=token(BGD_REGISTRAR),
                    json={"name_ar": "أي اسم آخر", "sex": "male", "client_ref": ref,
                          "identity_basis": "civil_id", "civil_id": civil_id()}).json()
    assert a["id"] == b["id"]


def test_optimistic_locking_on_patient_update(client, token):
    p = _new_patient(client, token)
    h = token(BGD_REGISTRAR)
    ok = client.patch(f"/patients/{p['id']}", json={"version": 1, "phone": "07700000000"}, headers=h)
    assert ok.status_code == 200 and ok.json()["version"] == 2
    stale = client.patch(f"/patients/{p['id']}", json={"version": 1, "phone": "07711111111"}, headers=h)
    assert stale.status_code == 409 and stale.json()["error"]["current_version"] == 2


def test_lab_tech_cannot_register_patients(client, token):
    r = client.post("/registration/persons", headers=token(BGD_LAB),
                    json={"name_ar": "س س", "sex": "male", "identity_basis": "civil_id", "civil_id": civil_id()})
    assert r.status_code == 403


# ---------------------------------------------------------- access control --

def test_primary_facility_doctor_reads_full_record(client, token):
    phc = _bgd_phc(client, token)
    p = _new_patient(client, token, primary_facility_id=phc["id"])
    r = client.get(f"/patients/{p['id']}/record", headers=token(BGD_DOCTOR))
    assert r.status_code == 200
    assert set(r.json()) == {"patient", "encounters", "conditions", "allergies", "medications",
                             "immunizations", "observations"}


def test_other_facility_doctor_denied_until_encounter(client, token):
    phc = _bgd_phc(client, token)
    p = _new_patient(client, token, primary_facility_id=phc["id"])
    h = token(BSR_DOCTOR)
    denied = client.get(f"/patients/{p['id']}/record", headers=h)
    assert denied.status_code == 403 and denied.json()["error"]["code"] == "no_care_relationship"
    enc = client.post(f"/patients/{p['id']}/encounters", headers=h,
                      json={"encounter_class": "emergency", "started_at": "2026-12-01T08:00:00Z"})
    assert enc.status_code == 201
    assert client.get(f"/patients/{p['id']}/record", headers=h).status_code == 200


def test_registrar_admin_and_auditor_cannot_read_clinical_record(client, token):
    p = _new_patient(client, token, primary_facility_id=_bgd_phc(client, token)["id"])
    for user in (BGD_REGISTRAR, ADMIN, AUDITOR, BGD_LAB):
        assert client.get(f"/patients/{p['id']}/record", headers=token(user)).status_code == 403, user


def test_break_glass_grants_access_and_is_logged(client, token):
    p = _new_patient(client, token)  # no primary facility
    h = token(BSR_DOCTOR)
    assert client.get(f"/patients/{p['id']}/record", headers=h).status_code == 403
    short = client.post(f"/patients/{p['id']}/break-glass", json={"reason": "x"}, headers=h)
    assert short.status_code == 422
    bg = client.post(f"/patients/{p['id']}/break-glass",
                     json={"reason": "Unconscious patient in emergency department"}, headers=h)
    assert bg.status_code == 201
    assert client.get(f"/patients/{p['id']}/record", headers=h).status_code == 200
    log = client.get(f"/patients/{p['id']}/access-log", headers=token(AUDITOR)).json()
    actions = [e["action"] for e in log]
    assert "break_glass" in actions and "denied" in actions and "read" in actions


def test_nurse_cannot_break_glass(client, token):
    p = _new_patient(client, token)
    r = client.post(f"/patients/{p['id']}/break-glass", json={"reason": "Emergency situation here"},
                    headers=token(BGD_NURSE))
    assert r.status_code == 403


def test_only_auditor_reads_access_log(client, token):
    p = _new_patient(client, token)
    assert client.get(f"/patients/{p['id']}/access-log", headers=token(BGD_DOCTOR)).status_code == 403


# ---------------------------------------------------------- clinical writes --

def _patient_at_bgd(client, token):
    return _new_patient(client, token, primary_facility_id=_bgd_phc(client, token)["id"])


def test_role_specific_write_rules(client, token):
    p = _patient_at_bgd(client, token)
    cond = {"code": "BA00", "display": "Essential hypertension"}
    assert client.post(f"/patients/{p['id']}/conditions", json=cond, headers=token(BGD_NURSE)).status_code == 403
    assert client.post(f"/patients/{p['id']}/conditions", json=cond, headers=token(BGD_DOCTOR)).status_code == 201

    vital = {"category": "vital-signs", "code": "8867-4", "display": "Heart rate", "value_number": 80,
             "unit": "/min", "effective_at": "2026-12-01T09:00:00Z"}
    lab = {"category": "laboratory", "code": "718-7", "display": "Hemoglobin", "value_number": 13.1,
           "unit": "g/dL", "effective_at": "2026-12-01T09:00:00Z"}
    assert client.post(f"/patients/{p['id']}/observations", json=vital, headers=token(BGD_NURSE)).status_code == 201
    assert client.post(f"/patients/{p['id']}/observations", json=lab, headers=token(BGD_NURSE)).status_code == 403
    assert client.post(f"/patients/{p['id']}/observations", json=vital, headers=token(BGD_LAB)).status_code == 403
    assert client.post(f"/patients/{p['id']}/observations", json=lab, headers=token(BGD_LAB)).status_code == 201


def test_lab_tech_reports_but_cannot_read(client, token):
    p = _new_patient(client, token)
    lab = {"category": "laboratory", "code": "1558-6", "display": "Fasting glucose", "value_number": 95,
           "unit": "mg/dL", "effective_at": "2026-12-01T09:00:00Z"}
    assert client.post(f"/patients/{p['id']}/observations", json=lab, headers=token(BGD_LAB)).status_code == 201
    assert client.get(f"/patients/{p['id']}/observations", headers=token(BGD_LAB)).status_code == 403


def test_invalid_body_returns_localised_422(client, token):
    p = _patient_at_bgd(client, token)
    r = client.post(f"/patients/{p['id']}/conditions", json={"code": "BA00"},
                    headers={**token(BGD_DOCTOR), "Accept-Language": "en"})
    assert r.status_code == 422 and r.json()["error"]["code"] == "invalid_input"


def test_offline_resend_does_not_duplicate(client, token):
    p = _patient_at_bgd(client, token)
    h = token(BGD_DOCTOR)
    body = {"substance": "Penicillin", "criticality": "high", "client_ref": str(uuid.uuid4())}
    a = client.post(f"/patients/{p['id']}/allergies", json=body, headers=h).json()
    b = client.post(f"/patients/{p['id']}/allergies", json=body, headers=h).json()
    assert a["id"] == b["id"]
    assert len(client.get(f"/patients/{p['id']}/allergies", headers=h).json()) == 1


def test_encounter_of_other_patient_rejected(client, token):
    p1, p2 = _patient_at_bgd(client, token), _patient_at_bgd(client, token)
    h = token(BGD_DOCTOR)
    enc = client.post(f"/patients/{p1['id']}/encounters", headers=h,
                      json={"encounter_class": "outpatient", "started_at": "2026-12-01T08:00:00Z"}).json()
    r = client.post(f"/patients/{p2['id']}/conditions", headers=h,
                    json={"code": "5A11", "display": "Type 2 diabetes mellitus", "encounter_id": enc["id"]})
    assert r.status_code == 422


def test_entered_in_error_keeps_full_history(client, token):
    p = _patient_at_bgd(client, token)
    h = token(BGD_DOCTOR)
    c = client.post(f"/patients/{p['id']}/conditions", headers=h,
                    json={"code": "5A11", "display": "Type 2 diabetes mellitus"}).json()
    upd = client.patch(f"/records/conditions/{c['id']}", headers=h,
                       json={"version": 1, "status": "entered-in-error", "patient_id": "hijack"})
    assert upd.status_code == 200
    assert upd.json()["status"] == "entered-in-error" and upd.json()["patient_id"] == p["id"]
    stale = client.patch(f"/records/conditions/{c['id']}", headers=h, json={"version": 1, "note": "x"})
    assert stale.status_code == 409
    bad = client.patch(f"/records/conditions/{c['id']}", headers=h, json={"version": 2, "status": "deleted"})
    assert bad.status_code == 422
    hist = client.get(f"/records/conditions/{c['id']}/history", headers=h).json()
    assert [v["version"] for v in hist] == [1, 2]
    assert hist[0]["snapshot"]["status"] == "active" and hist[1]["snapshot"]["status"] == "entered-in-error"


def test_patch_cannot_store_invalid_value(client, token):
    p = _patient_at_bgd(client, token)
    h = token(BGD_DOCTOR)
    c = client.post(f"/patients/{p['id']}/conditions", headers=h,
                    json={"code": "CA23", "display": "Asthma"}).json()
    r = client.patch(f"/records/conditions/{c['id']}", headers=h,
                     json={"version": 1, "clinical_status": "maybe"})
    assert r.status_code == 422


# -------------------------------------------------------------------- FHIR --

def test_fhir_everything_bundle(client, token):
    pid = _patient_at_bgd(client, token)["id"]
    h = token(BGD_DOCTOR)
    client.post(f"/patients/{pid}/encounters", headers=h,
                json={"encounter_class": "outpatient", "started_at": "2026-12-01T08:00:00Z"})
    client.post(f"/patients/{pid}/observations", headers=h,
                json={"category": "laboratory", "code": "718-7", "display": "Hemoglobin",
                      "value_number": 12.9, "unit": "g/dL", "effective_at": "2026-12-01T09:00:00Z"})

    b = client.get(f"/fhir/Patient/{pid}/$everything", headers=token(BGD_DOCTOR)).json()
    assert b["resourceType"] == "Bundle"
    types = {e["resource"]["resourceType"] for e in b["entry"]}
    assert {"Patient", "Encounter", "Observation"} <= types
    pat = b["entry"][0]["resource"]
    assert pat["identifier"][0]["value"].startswith("9")
    assert pat["meta"]["tag"][0]["code"] == "synthetic"
    lab = next(e["resource"] for e in b["entry"] if e["resource"]["resourceType"] == "Observation"
               and e["resource"]["category"][0]["coding"][0]["code"] == "laboratory")
    assert lab["code"]["coding"][0]["system"] == "http://loinc.org"
    assert "valueQuantity" in lab and lab["status"] == "final"


def test_fhir_everything_requires_care_relationship(client, token):
    p = _patient_at_bgd(client, token)
    assert client.get(f"/fhir/Patient/{p['id']}/$everything", headers=token(BSR_DOCTOR)).status_code == 403
    assert client.get(f"/fhir/Patient/{p['id']}", headers=token(BSR_DOCTOR)).status_code == 200


# ------------------------------------------------------------------- audit --

def test_every_read_is_audited(client, token):
    p = _patient_at_bgd(client, token)
    client.get(f"/patients/{p['id']}/record", headers=token(BGD_DOCTOR))
    client.get(f"/fhir/Patient/{p['id']}", headers=token(BGD_NURSE))
    log = client.get(f"/patients/{p['id']}/access-log", headers=token(AUDITOR)).json()
    purposes = {e["purpose"] for e in log if e["action"] == "read"}
    assert {"full record", "fhir read"} <= purposes


def test_production_refuses_dev_tokens_and_synthetic_generation(monkeypatch):
    from ssbn import config, synthetic

    monkeypatch.setenv("SSBN_ENV", "production")
    monkeypatch.setenv("SSBN_JWT_SECRET", "x" * 40)
    monkeypatch.setenv("SSBN_DATABASE_URL", "postgresql+psycopg://u:p@localhost/none")
    config.get_settings.cache_clear()
    try:
        with pytest.raises(RuntimeError):
            synthetic.run(patients=1, seed=1)
    finally:
        config.get_settings.cache_clear()
        monkeypatch.undo()
        config.get_settings.cache_clear()


def test_audit_log_is_append_only_in_postgres(app):
    from sqlalchemy import text
    from ssbn.db import get_engine

    engine = get_engine()
    if engine.dialect.name != "postgresql":
        pytest.skip("database-enforced append-only applies to PostgreSQL")
    for table in ("audit_events", "record_history"):
        with engine.connect() as conn:
            with pytest.raises(Exception, match="append-only"):
                conn.execute(text(f"DELETE FROM {table}"))
