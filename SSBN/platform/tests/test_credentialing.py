"""Professional credentialing: Pending -> Documents Verified -> Professionally
Approved -> Active; Suspended; Expired."""
from __future__ import annotations

import uuid
from datetime import date, timedelta

from conftest import (
    BGD_REGISTRAR, MOH_FEDERAL, MOH_KRG, activate_role, bearer, civil_id, documents_for, sign_in,
)


def _person(client, token):
    r = client.post("/registration/persons", headers=token(BGD_REGISTRAR), json={
        "name_ar": f"مهني {uuid.uuid4().hex[:6]}", "sex": "female", "birth_date": "1985-03-01",
        "identity_basis": "civil_id", "civil_id": civil_id()})
    assert r.status_code == 201, r.text
    return r.json()


def _fac(client, token, code):
    return next(f["id"] for f in client.get("/facilities", headers=token(BGD_REGISTRAR)).json() if f["code"] == code)


def _docs(client, h, aid):
    return client.get(f"/roles/{aid}/credentials", headers=h).json()


def _verify(client, h, doc_id, **body):
    return client.post(f"/credential-documents/{doc_id}/verify", json={"method": "registry_check", **body}, headers=h)


def test_full_lifecycle_and_four_eyes(client, token, moh_second):
    p = _person(client, token)
    moh = token(MOH_FEDERAL)
    fac = _fac(client, token, "SYN-BGD-H1")
    r = client.post(f"/persons/{p['id']}/roles", headers=moh, json={
        "role": "doctor", "specialty": "cardiology", "facility_id": fac, "license_number": "SYN-L-77",
        "evidence_ref": "SYN-DEC-77", "documents": documents_for("doctor", "cardiology")})
    a = r.json()
    assert r.status_code == 201 and a["state"] == "pending"

    # A pending role is not a portal.
    tok = sign_in(client, p["health_id"])
    assert client.post("/auth/switch", json={"assignment_id": a["id"]}, headers=bearer(tok)).status_code == 403
    portal = next(x for x in client.get("/me", headers=bearer(tok)).json()["portals"] if x.get("assignment_id") == a["id"])
    assert portal["usable"] is False and portal["status"] == "pending"

    docs = _docs(client, moh, a["id"])["documents"]
    assert len(docs) == 4
    for d in docs[:-1]:
        assert _verify(client, moh, d["id"]).status_code == 200
    detail = _docs(client, moh, a["id"])
    assert detail["assignment"]["state"] == "pending" and len(detail["check"]["missing"]) == 1
    _verify(client, moh, docs[-1]["id"])
    assert _docs(client, moh, a["id"])["assignment"]["state"] == "documents_verified"

    # Activation before professional approval is refused.
    assert client.post(f"/roles/{a['id']}/activate", headers=moh).status_code == 409
    # The officer who opened the file cannot approve it.
    r = client.post(f"/roles/{a['id']}/approve", headers=moh)
    assert r.status_code == 403 and r.json()["error"]["code"] == "four_eyes_required"
    r = client.post(f"/roles/{a['id']}/approve", headers=moh_second)
    assert r.status_code == 200 and r.json()["state"] == "professionally_approved"
    assert client.post("/auth/switch", json={"assignment_id": a["id"]}, headers=bearer(tok)).status_code == 403

    r = client.post(f"/roles/{a['id']}/activate", headers=moh)
    assert r.status_code == 200 and r.json()["state"] == "active"
    # The role lasts as long as its licence.
    assert r.json()["valid_until"] == (date.today() + timedelta(days=365)).isoformat()
    assert client.post("/auth/switch", json={"assignment_id": a["id"]}, headers=bearer(tok)).status_code == 200


def test_document_must_be_confirmed_by_issuer(client, token):
    p = _person(client, token)
    moh = token(MOH_FEDERAL)
    a = client.post(f"/persons/{p['id']}/roles", headers=moh, json={
        "role": "lab_tech", "facility_id": _fac(client, token, "SYN-BGD-L1"), "evidence_ref": "SYN-1",
        "documents": [{"kind": "qualification", "reference": "SYN-FAKE-123", "issuer": "SYN Institute"},
                      {"kind": "moh_letter", "reference": "photo-of-letter", "issuer": "MoH"}]}).json()
    fake, photo = _docs(client, moh, a["id"])["documents"]
    r = _verify(client, moh, fake["id"])
    assert r.status_code == 422 and r.json()["error"]["code"] == "document_not_verified"
    assert _verify(client, moh, photo["id"]).status_code == 422  # not a reference the issuer knows
    # Written confirmation from the issuer needs its reference.
    assert _verify(client, moh, photo["id"], method="issuer_confirmation").status_code == 422
    ok = _verify(client, moh, photo["id"], method="issuer_confirmation", confirmation_ref="SYN-CONF-5")
    assert ok.status_code == 200 and ok.json()["verification_method"] == "issuer_confirmation"
    rej = client.post(f"/credential-documents/{fake['id']}/reject", json={"reason": "Issuer has no record"}, headers=moh)
    assert rej.json()["status"] == "rejected"
    assert _docs(client, moh, a["id"])["assignment"]["state"] == "pending"


def test_employment_letter_is_not_a_licence(client, token):
    p = _person(client, token)
    moh = token(MOH_FEDERAL)
    a = client.post(f"/persons/{p['id']}/roles", headers=moh, json={
        "role": "nurse", "facility_id": _fac(client, token, "SYN-BGD-P1"), "license_number": "SYN-N-3",
        "evidence_ref": "SYN-3", "documents": [
            {"kind": "moh_letter", "reference": "SYN-M-1", "issuer": "SYN MoH"},
            {"kind": "qualification", "reference": "SYN-Q-1", "issuer": "SYN College of Nursing"},
            {"kind": "employment_letter", "reference": "SYN-E-1", "issuer": "SYN Hospital HR"}]}).json()
    for d in _docs(client, moh, a["id"])["documents"]:
        _verify(client, moh, d["id"])
    detail = _docs(client, moh, a["id"])
    assert detail["assignment"]["state"] == "pending" and detail["check"]["missing"] == ["practice_license"]


def test_officer_of_other_ministry_cannot_act(client, token):
    p = _person(client, token)
    a = client.post(f"/persons/{p['id']}/roles", headers=token(MOH_FEDERAL), json={
        "role": "registrar", "facility_id": _fac(client, token, "SYN-BGD-P1"), "evidence_ref": "SYN-9",
        "documents": [{"kind": "moh_letter", "reference": "SYN-M-9", "issuer": "SYN MoH"}]}).json()
    assert client.get(f"/roles/{a['id']}/credentials", headers=token(MOH_KRG)).status_code == 403


def test_expiry_suspension_and_renewal(client, token, moh_second):
    from ssbn import db as dbm
    from ssbn.models import CredentialDocument, RoleAssignment

    p = _person(client, token)
    moh = token(MOH_FEDERAL)
    a = activate_role(client, moh, moh_second, p["id"], {
        "role": "pharmacist", "facility_id": _fac(client, token, "SYN-BGD-H1"), "license_number": "SYN-P-8",
        "evidence_ref": "SYN-8"})
    tok = sign_in(client, p["health_id"], a["id"])
    assert client.get("/me", headers=bearer(tok)).status_code == 200

    # Suspension stops the portal at once; reinstatement brings it back.
    client.post(f"/roles/{a['id']}/revoke", json={"reason": "Syndicate inquiry", "status": "suspended"}, headers=moh)
    assert client.get("/me", headers=bearer(tok)).status_code == 401
    assert client.post(f"/roles/{a['id']}/activate", headers=moh).json()["state"] == "active"
    assert client.get("/me", headers=bearer(tok)).status_code == 200

    # The licence expires: the role shows as expired and stops working.
    s = next(dbm.get_db())
    yesterday = date.today() - timedelta(days=1)
    for d in s.query(CredentialDocument).filter_by(assignment_id=a["id"], kind="practice_license"):
        d.expires_on = yesterday
    s.get(RoleAssignment, a["id"]).valid_until = yesterday
    s.commit()
    s.close()
    assert client.get(f"/roles/{a['id']}/credentials", headers=moh).json()["assignment"]["state"] == "expired"
    r = client.get("/me", headers=bearer(tok))
    assert r.status_code == 401 and r.json()["error"]["code"] == "role_inactive"
    assert any(x["id"] == a["id"] for x in client.get("/credentialing/queue?status=expired", headers=moh).json())

    # A renewed, verified licence restores it.
    new = client.post(f"/roles/{a['id']}/documents", headers=moh, json={
        "kind": "practice_license", "reference": "SYN-LIC-RENEW", "issuer": "SYN Pharmacists Syndicate",
        "expires_on": (date.today() + timedelta(days=700)).isoformat()}).json()
    _verify(client, moh, new["id"])
    detail = client.get(f"/roles/{a['id']}/credentials", headers=moh).json()
    assert detail["assignment"]["state"] == "active"
    assert client.get("/me", headers=bearer(tok)).status_code == 200


def test_pending_doctor_not_in_public_directory(client, token):
    p = _person(client, token)
    client.post(f"/persons/{p['id']}/roles", headers=token(MOH_FEDERAL), json={
        "role": "doctor", "facility_id": _fac(client, token, "SYN-BGD-P1"), "license_number": "SYN-L-2",
        "evidence_ref": "SYN-2", "documents": documents_for("doctor")})
    citizen = bearer(sign_in(client, p["health_id"]))
    docs = client.get("/directory/practitioners", headers=citizen).json()
    assert all(d["person_id"] != p["id"] for d in docs)
