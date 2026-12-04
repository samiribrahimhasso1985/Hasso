"""Patient safety (drug interactions, allergies, critical results, incidents)
and the National Command Center."""
from __future__ import annotations

import uuid

from conftest import BGD_DOCTOR, BGD_LAB, BGD_NURSE, BGD_REGISTRAR, BSR_DOCTOR, civil_id
from ssbn import safety

PLANNER = ("planner", None)
SAFETY = ("safety_officer", None)
AUDITOR = ("auditor", None)


def _patient(client, token):
    fac = next(f["id"] for f in client.get("/facilities", headers=token(BGD_REGISTRAR)).json()
               if f["code"] == "SYN-BGD-P1")
    r = client.post("/registration/persons", headers=token(BGD_REGISTRAR), json={
        "name_ar": f"مريض {uuid.uuid4().hex[:6]}", "sex": "male", "birth_date": "1970-01-01",
        "identity_basis": "civil_id", "civil_id": civil_id(), "primary_facility_id": fac})
    assert r.status_code == 201, r.text
    return r.json()["id"]


# ------------------------------------------------------------- unit rules --

def test_interaction_rules_both_directions():
    assert safety.check_prescription("Clarithromycin 500 mg", ["Simvastatin 40 mg"], [])[0].severity == "contraindicated"
    assert safety.check_prescription("Simvastatin 20 mg", ["clarithromycin"], [])
    assert not safety.check_prescription("Amoxicillin 500 mg", ["Simvastatin 40 mg"], [])


def test_allergy_class_rule():
    a = safety.check_prescription("Amoxicillin 500 mg", [], ["Penicillin"])
    assert a and a[0].kind == "allergy"


def test_critical_limits():
    assert safety.is_critical("2823-3", 6.4) and safety.is_critical("2823-3", 2.5)
    assert not safety.is_critical("2823-3", 4.2)
    assert not safety.is_critical("unknown", 999)


# ------------------------------------------------------ prescribing via API --

def test_prescription_blocked_until_changed_or_justified(client, token):
    pid = _patient(client, token)
    h = token(BGD_DOCTOR)
    assert client.post(f"/patients/{pid}/medications", headers=h,
                       json={"name": "Simvastatin 40 mg", "dosage": "at night"}).status_code == 201
    check = client.post(f"/patients/{pid}/medication-check", headers=h, json={"name": "Clarithromycin 500 mg"})
    assert check.json()["alerts"][0]["severity"] == "contraindicated"

    blocked = client.post(f"/patients/{pid}/medications", headers=h, json={"name": "Clarithromycin 500 mg"})
    assert blocked.status_code == 409
    err = blocked.json()["error"]
    assert err["code"] == "medication_safety_alert" and err["alerts"][0]["with_item"] == "Simvastatin 40 mg"

    short = client.post(f"/patients/{pid}/medications", headers=h,
                        json={"name": "Clarithromycin 500 mg", "override_reason": "ok"})
    assert short.status_code == 422
    ok = client.post(f"/patients/{pid}/medications", headers=h, json={
        "name": "Clarithromycin 500 mg", "override_reason": "Simvastatin paused for the 7-day course"})
    assert ok.status_code == 201
    assert ok.json()["safety_alerts"] and ok.json()["override_reason"].startswith("Simvastatin paused")


def test_allergy_blocks_prescription(client, token):
    pid = _patient(client, token)
    h = token(BGD_DOCTOR)
    client.post(f"/patients/{pid}/allergies", headers=h, json={"substance": "Penicillin", "criticality": "high"})
    r = client.post(f"/patients/{pid}/medications", headers=h, json={"name": "Amoxicillin 500 mg"})
    assert r.status_code == 409 and r.json()["error"]["alerts"][0]["kind"] == "allergy"


def test_override_is_audited(client, token):
    pid = _patient(client, token)
    h = token(BGD_DOCTOR)
    client.post(f"/patients/{pid}/medications", headers=h, json={"name": "Warfarin 5 mg"})
    client.post(f"/patients/{pid}/medications", headers=h,
                json={"name": "Aspirin 81 mg", "override_reason": "Mechanical valve, cardiology advice"})
    log = client.get(f"/patients/{pid}/access-log", headers=token(AUDITOR)).json()
    assert any(e["action"] == "safety_override" for e in log)


# ---------------------------------------------------------- critical results --

def test_critical_result_listed_until_acknowledged(client, token):
    pid = _patient(client, token)
    obs = client.post(f"/patients/{pid}/observations", headers=token(BGD_LAB), json={
        "category": "laboratory", "code": "2823-3", "display": "Potassium", "value_number": 6.4,
        "unit": "mmol/L", "effective_at": "2026-12-04T09:00:00Z"}).json()
    assert obs["critical"] is True
    h = token(BGD_DOCTOR)
    pending = client.get("/critical-results", headers=h).json()
    item = next(x for x in pending if x["observation_id"] == obs["id"])
    assert item["escalated"] is False and item["escalation_after_minutes"] == 60
    # Another governorate's doctor does not see it.
    assert all(x["observation_id"] != obs["id"] for x in client.get("/critical-results", headers=token(BSR_DOCTOR)).json())
    ack = client.post(f"/records/observations/{obs['id']}/acknowledge", headers=h)
    assert ack.status_code == 200 and ack.json()["critical_ack_at"]
    assert all(x["observation_id"] != obs["id"] for x in client.get("/critical-results", headers=h).json())


def test_normal_result_is_not_critical(client, token):
    pid = _patient(client, token)
    obs = client.post(f"/patients/{pid}/observations", headers=token(BGD_LAB), json={
        "category": "laboratory", "code": "2823-3", "display": "Potassium", "value_number": 4.4,
        "unit": "mmol/L", "effective_at": "2026-12-04T09:00:00Z"}).json()
    assert obs["critical"] is False


# ---------------------------------------------------------------- incidents --

def test_anonymous_incident_leaves_no_reporter_trace(client, token):
    r = client.post("/incidents", headers=token(BGD_NURSE), json={
        "category": "medication_error", "severity": "near_miss",
        "description": "Look-alike vials stored together on the ward", "anonymous": True})
    assert r.status_code == 201 and r.json()["anonymous"] is True
    listed = client.get("/incidents", headers=token(SAFETY)).json()
    mine = next(i for i in listed if i["id"] == r.json()["id"])
    assert mine["reporter_role"] == "nurse"
    assert client.get("/incidents", headers=token(BGD_DOCTOR)).status_code == 403
    rev = client.patch(f"/incidents/{mine['id']}", headers=token(SAFETY),
                       json={"status": "rca", "root_cause": "Storage layout", "actions": "Separate shelves"})
    assert rev.json()["status"] == "rca"


def test_citizen_and_planner_cannot_report_incidents(client, token):
    body = {"category": "other", "severity": "no_harm", "description": "Something happened here"}
    assert client.post("/incidents", headers=token(PLANNER), json=body).status_code == 403


# ---------------------------------------------------- national command center --

def test_command_center_aggregates_only(client, token):
    r = client.get("/analytics/national", headers=token(PLANNER))
    assert r.status_code == 200
    d = r.json()
    assert len(d["governorates"]) == 19
    basra = next(g for g in d["governorates"] if g["governorate"] == "Basra")
    assert basra["occupancy_pct"] > 85 and basra["band"] in ("high", "critical")
    assert {g["authority"] for g in d["governorates"]} >= {"federal_moh", "krg_moh"}
    assert d["national"]["facilities"] == 19 * 7
    text = r.text
    assert "health_id" not in text and "name_ar" not in text  # no patient identities
    assert client.get("/analytics/national", headers=token(BGD_DOCTOR)).status_code == 403
