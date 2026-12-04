"""National Identity & Registration: one person, one account, several
verified roles; registration pathways; insurance card; citizen portal."""
from __future__ import annotations

import uuid
from datetime import date

from conftest import (
    BGD_DOCTOR, BGD_LAB, BGD_REGISTRAR, MOH_FEDERAL, MOH_KRG, activate_role, bearer, civil_id, find_staff, sign_in,
)


def _register(client, token, **body):
    data = {"name_ar": f"شخص {uuid.uuid4().hex[:6]}", "sex": "male", "birth_date": "1980-01-01",
            "identity_basis": "civil_id", "civil_id": civil_id(), **body}
    return client.post("/registration/persons", json=data, headers=token(BGD_REGISTRAR))


def _facility_id(client, token, code):
    return next(f["id"] for f in client.get("/facilities", headers=token(BGD_REGISTRAR)).json() if f["code"] == code)


def _years_ago(n: int) -> str:
    t = date.today()
    return t.replace(year=t.year - n).isoformat()


# ------------------------------------------------------------ registration --

def test_civil_id_registration_is_verified_and_once_only(client, token):
    cid = civil_id()
    r = _register(client, token, civil_id=cid)
    assert r.status_code == 201
    assert r.json()["verification_level"] == "verified" and r.json()["identity_basis"] == "civil_id"
    again = _register(client, token, civil_id=cid, name_ar="اسم مختلف تماماً")
    assert again.status_code == 409 and again.json()["error"]["code"] == "already_registered"
    assert again.json()["error"]["health_id"] == r.json()["health_id"]


def test_real_looking_civil_ids_cannot_enter_test_system(client, token):
    r = _register(client, token, civil_id="199012345678")
    assert r.status_code == 422 and r.json()["error"]["code"] == "civil_id_not_verified"
    r = _register(client, token, civil_id="SYN0000000000")  # simulated "not in registry"
    assert r.status_code == 422


def test_child_registered_by_guardian_and_visible_to_guardian_only(client, token):
    parent = _register(client, token, sex="female", birth_date="1990-03-03").json()
    child = _register(client, token, identity_basis="guardian", civil_id=None, birth_date=_years_ago(4),
                      guardian_health_id=parent["health_id"], relationship="mother")
    assert child.status_code == 201, child.text
    child = child.json()
    assert child["identity_basis"] == "guardian" and child["verification_level"] == "verified"

    parent_tok = sign_in(client, parent["health_id"])
    me = client.get("/me", headers=bearer(parent_tok)).json()
    assert [w["health_id"] for w in me["wards"]] == [child["health_id"]]
    assert me["wards"][0]["valid_until"] is not None  # ends at the 18th birthday
    assert client.get(f"/me/wards/{child['id']}/record", headers=bearer(parent_tok)).status_code == 200

    stranger = _register(client, token).json()
    assert client.get(f"/me/wards/{child['id']}/record",
                      headers=bearer(sign_in(client, stranger["health_id"]))).status_code == 403


def test_guardian_must_be_verified_adult(client, token):
    teen = _register(client, token, birth_date=_years_ago(15)).json()
    r = _register(client, token, identity_basis="guardian", civil_id=None, birth_date=_years_ago(1),
                  guardian_health_id=teen["health_id"], relationship="father")
    assert r.status_code == 422 and r.json()["error"]["code"] == "guardian_invalid"


def test_adult_ward_needs_court_appointed_guardian(client, token):
    g = _register(client, token).json()
    base = dict(identity_basis="guardian", civil_id=None, birth_date="1950-01-01",
                guardian_health_id=g["health_id"])
    assert _register(client, token, **base, relationship="father").status_code == 422
    ok = _register(client, token, **base, relationship="legal_guardian", legal_basis="SYN court order 12/2026")
    assert ok.status_code == 201


def test_undocumented_person_is_provisional_then_verified(client, token):
    r = _register(client, token, identity_basis="alternative", civil_id=None,
                  case_reference="SYN-CASE-77", verifying_authority="Synthetic civil status directorate")
    p = r.json()
    assert r.status_code == 201 and p["verification_level"] == "provisional"
    # Provisional identities get care, but no insurance card and no professional role.
    assert client.post(f"/persons/{p['id']}/insurance", headers=token(MOH_FEDERAL)).status_code == 422
    v = client.post(f"/persons/{p['id']}/verify", json={"civil_id": civil_id()}, headers=token(BGD_REGISTRAR))
    assert v.status_code == 200
    assert v.json()["verification_level"] == "verified" and v.json()["health_id"] == p["health_id"]


def test_alternative_pathway_requires_case_reference(client, token):
    r = _register(client, token, identity_basis="alternative", civil_id=None)
    assert r.status_code == 422 and r.json()["error"]["code"] == "registration_incomplete"


def test_consulate_and_field_team_channels(client, token):
    assert _register(client, token, channel="consulate").status_code == 422  # residence still IQ
    abroad = _register(client, token, channel="consulate", country_of_residence="DE")
    assert abroad.status_code == 201 and abroad.json()["registration_channel"] == "consulate"
    elderly = _register(client, token, channel="field_team", assisted_reason="elderly", birth_date="1940-01-01")
    assert elderly.status_code == 201 and elderly.json()["registration_channel"] == "field_team"


# -------------------------------------------------- one account, many roles --

def test_one_account_with_separate_portals(client, directory):
    doc = find_staff(directory, BGD_DOCTOR)
    tok = sign_in(client, doc["health_id"])
    me = client.get("/me", headers=bearer(tok)).json()
    roles = {p["role"]: p for p in me["portals"]}
    assert {"citizen", "doctor", "trainer"} <= set(roles)
    assert me["active_portal"]["role"] == "citizen"

    trainer = client.post("/auth/switch", json={"assignment_id": roles["trainer"]["assignment_id"]},
                          headers=bearer(tok)).json()["access_token"]
    doctor = client.post("/auth/switch", json={"assignment_id": roles["doctor"]["assignment_id"]},
                         headers=bearer(tok)).json()["access_token"]
    pid = client.get("/patients", params={"health_id": me["health_id"]}, headers=bearer(doctor)).json()[0]["id"]
    # Being a doctor elsewhere grants nothing in the trainer portal.
    assert client.get(f"/patients/{pid}", headers=bearer(trainer)).status_code == 403
    assert client.get(f"/patients/{pid}", headers=bearer(doctor)).status_code == 200
    # And the professional portal does not open personal records.
    assert client.get("/me/record", headers=bearer(doctor)).json()["error"]["code"] == "invalid_portal"
    assert client.get("/me/record", headers=bearer(tok)).status_code == 200


def test_cannot_switch_into_someone_elses_role(client, directory):
    doc = find_staff(directory, BGD_DOCTOR)
    other = find_staff(directory, BGD_LAB)
    tok = sign_in(client, other["health_id"])
    r = client.post("/auth/switch", json={"assignment_id": doc["assignment_id"]}, headers=bearer(tok))
    assert r.status_code == 403


# --------------------------------------------------- MoH grants professional roles --

def test_only_moh_registrar_grants_roles(client, token):
    p = _register(client, token).json()
    fac = _facility_id(client, token, "SYN-BGD-H1")
    body = {"role": "nurse", "facility_id": fac, "license_number": "SYN-N-1", "evidence_ref": "SYN-SYND-1"}
    assert client.post(f"/persons/{p['id']}/roles", json=body, headers=token(BGD_REGISTRAR)).status_code == 403
    assert client.post(f"/persons/{p['id']}/roles", json=body, headers=token(BGD_DOCTOR)).status_code == 403
    r = client.post(f"/persons/{p['id']}/roles", json=body, headers=token(MOH_FEDERAL))
    assert r.status_code == 201 and r.json()["authority"] == "federal_moh"
    assert r.json()["state"] == "pending"  # opening a file does not open a portal
    dup = client.post(f"/persons/{p['id']}/roles", json=body, headers=token(MOH_FEDERAL))
    assert dup.status_code == 409


def test_role_grant_rules(client, token, directory):
    p = _register(client, token).json()
    bgd = _facility_id(client, token, "SYN-BGD-H1")
    erb = _facility_id(client, token, "SYN-ERB-H1")
    no_license = {"role": "doctor", "facility_id": bgd, "evidence_ref": "SYN-SYND-2"}
    assert client.post(f"/persons/{p['id']}/roles", json=no_license, headers=token(MOH_FEDERAL)).status_code == 422
    # The Kurdistan Region ministry grants roles in its facilities, the federal ministry in its own.
    at_erbil = {"role": "pharmacist", "facility_id": erb, "license_number": "SYN-P-1", "evidence_ref": "SYN-3"}
    assert client.post(f"/persons/{p['id']}/roles", json=at_erbil, headers=token(MOH_FEDERAL)).status_code == 403
    assert client.post(f"/persons/{p['id']}/roles", json=at_erbil, headers=token(MOH_KRG)).status_code == 201
    # National governance roles are not granted through the API.
    gov = {"role": "moh_registrar", "evidence_ref": "SYN-4"}
    assert client.post(f"/persons/{p['id']}/roles", json=gov, headers=token(MOH_FEDERAL)).status_code == 422
    # No one grants themselves a role.
    me = find_staff(directory, MOH_FEDERAL)
    pid = client.get("/patients", params={"health_id": me["health_id"]}, headers=token(MOH_FEDERAL)).json()[0]["id"]
    self_grant = {"role": "trainer", "evidence_ref": "SYN-5"}
    r = client.post(f"/persons/{pid}/roles", json=self_grant, headers=token(MOH_FEDERAL))
    assert r.status_code == 403 and r.json()["error"]["code"] == "cannot_grant_self"


def test_revoked_role_stops_working_immediately(client, token, moh_second):
    p = _register(client, token).json()
    fac = _facility_id(client, token, "SYN-BGD-H1")
    a = activate_role(client, token(MOH_FEDERAL), moh_second, p["id"], {
        "role": "nurse", "facility_id": fac, "license_number": "SYN-N-9", "evidence_ref": "SYN-SYND-9"})
    tok = sign_in(client, p["health_id"], a["id"])
    assert client.get("/me", headers=bearer(tok)).status_code == 200
    rv = client.post(f"/roles/{a['id']}/revoke", json={"reason": "License suspended by syndicate"},
                     headers=token(MOH_FEDERAL))
    assert rv.status_code == 200 and rv.json()["status"] == "revoked"
    r = client.get("/me", headers=bearer(tok))
    assert r.status_code == 401 and r.json()["error"]["code"] == "role_inactive"


# ---------------------------------------------------------- insurance card --

def test_insurance_card_is_separate_from_identity_and_coverage(client, token):
    p = _register(client, token).json()
    r = client.post(f"/persons/{p['id']}/insurance", headers=token(MOH_FEDERAL))
    assert r.status_code == 201
    card = r.json()
    assert card["card_number"].startswith("SYN-HI-") and card["card_number"] != p["health_id"]
    assert card["coverage_policy_ref"] is None and "national policy" in card["coverage_note"]
    assert client.post(f"/persons/{p['id']}/insurance", headers=token(MOH_FEDERAL)).status_code == 409
    assert client.post(f"/persons/{p['id']}/insurance", headers=token(BGD_REGISTRAR)).status_code == 403
    mine = client.get("/me/insurance", headers=bearer(sign_in(client, p["health_id"]))).json()
    assert mine["card_number"] == card["card_number"]


# ---------------------------------------------------------- citizen portal --

def test_lab_result_reaches_patient_only_after_release(client, token):
    phc = _facility_id(client, token, "SYN-BGD-P1")
    p = _register(client, token, primary_facility_id=phc).json()
    lab = client.post(f"/patients/{p['id']}/observations", headers=token(BGD_LAB), json={
        "category": "laboratory", "code": "4548-4", "display": "HbA1c", "value_number": 8.1, "unit": "%",
        "effective_at": "2026-12-01T09:00:00Z"}).json()
    assert lab["released_at"] is None
    me = bearer(sign_in(client, p["health_id"]))
    assert client.get("/me/record", headers=me).json()["observations"] == []
    rel = client.post(f"/records/observations/{lab['id']}/release", headers=token(BGD_DOCTOR))
    assert rel.status_code == 200 and rel.json()["released_at"]
    assert [o["id"] for o in client.get("/me/record", headers=me).json()["observations"]] == [lab["id"]]


def test_citizen_sees_who_opened_their_file(client, token):
    phc = _facility_id(client, token, "SYN-BGD-P1")
    p = _register(client, token, primary_facility_id=phc).json()
    client.get(f"/patients/{p['id']}/record", headers=token(BGD_DOCTOR))
    log = client.get("/me/access-log", headers=bearer(sign_in(client, p["health_id"]))).json()
    assert any(e["role"] == "doctor" and e["purpose"] == "full record" for e in log)
    assert any(e["role"] == "registrar" and e["action"] == "create" for e in log)
