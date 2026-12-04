"""Healthcare Directory & Smart Matching, National Health Map, booking,
visit ratings and workplace address verification."""
from __future__ import annotations

import uuid

from conftest import (
    ADMIN, BGD_DOCTOR, BGD_REGISTRAR, MOH_FEDERAL, MOH_KRG, activate_role, bearer, civil_id, sign_in,
)

BGD = (33.315, 44.366)


def _citizen(client, token):
    r = client.post("/registration/persons", headers=token(BGD_REGISTRAR), json={
        "name_ar": f"مواطن {uuid.uuid4().hex[:6]}", "sex": "male", "birth_date": "1975-05-05",
        "identity_basis": "civil_id", "civil_id": civil_id(), "governorate": "Baghdad"})
    assert r.status_code == 201, r.text
    p = r.json()
    return p, bearer(sign_in(client, p["health_id"]))


def _fac(client, h, code):
    return next(f for f in client.get("/directory/facilities?limit=200", headers=h).json() if f["code"] == code)


# ------------------------------------------------------------- map and search --

def test_map_shows_verified_locations_only(client, token):
    _, h = _citizen(client, token)
    pins = client.get("/directory/map", headers=h).json()
    assert len(pins) == 19 * 7 and all(p["lat"] and p["lon"] for p in pins)
    emergency = client.get("/directory/map?kind=emergency", headers=h).json()
    assert len(emergency) == 19 and all(p["emergency_24h"] for p in emergency)
    # Basra clinic has an address change waiting: the verified one stays public.
    bsr = _fac(client, h, "SYN-BSR-C1")
    assert bsr["address_update_pending"] is True and bsr["location_verified"] is True
    assert "حي تجريبي 9" not in bsr["address"]


def test_facility_search_distance_service_and_accessibility(client, token):
    _, h = _citizen(client, token)
    rows = client.get("/directory/facilities", params={"lat": BGD[0], "lon": BGD[1], "service": "laboratory"},
                      headers=h).json()
    assert rows and all("laboratory" in r["services"] for r in rows)
    dists = [r["distance_km"] for r in rows]
    assert dists == sorted(dists) and rows[0]["governorate"] == "Baghdad"
    assert rows[0]["eta_minutes"] >= 1 and rows[0]["directions"]["web"].startswith("https://www.google.com/maps/dir/")
    acc = client.get("/directory/facilities", params={"accessible": "wheelchair,priority_elderly"}, headers=h).json()
    assert acc and all({"wheelchair", "priority_elderly"} <= set(r["accessibility"]) for r in acc)


def test_doctor_page_is_professional_only(client, token):
    _, h = _citizen(client, token)
    match = client.get("/directory/practitioners", params={"governorate": "Baghdad"}, headers=h).json()
    two = next(d for d in match if len(d["workplaces"]) >= 2)  # hospital specialist with an evening clinic
    page = client.get(f"/directory/practitioners/{two['person_id']}", headers=h)
    assert page.status_code == 200
    text = page.text
    for secret in ("health_id", "civil_id", "0770000", "birth_date", "SYN-LIC", "license_number"):
        assert secret not in text
    d = page.json()
    kinds = {q["kind"] for q in d["qualifications"]}
    assert {"qualification", "practice_license"} <= kinds
    lic = next(q for q in d["qualifications"] if q["kind"] == "practice_license")
    assert lic["valid_until"] and lic["title"] is None
    assert {w["facility"]["kind"] for w in d["workplaces"]} == {"hospital", "clinic"}
    # The workplace address is shown, never a home address.
    assert all(w["facility"]["address"] for w in d["workplaces"])


def test_smart_matching_is_explained(client, token):
    _, h = _citizen(client, token)
    rows = client.get("/directory/practitioners", params={"specialty": "family_medicine", "lat": BGD[0],
                                                          "lon": BGD[1]}, headers=h).json()
    assert rows and all("family_medicine" in r["specialties"] for r in rows)
    assert [r["score"] for r in rows] == sorted((r["score"] for r in rows), reverse=True)
    assert set(rows[0]["why"]) == {"distance_km", "days_to_next_slot", "rating"}
    near = client.get("/directory/practitioners", params={"specialty": "family_medicine", "lat": BGD[0],
                                                          "lon": BGD[1], "sort": "distance"}, headers=h).json()
    assert near[0]["workplaces"][0]["governorate"] == "Baghdad"


# --------------------------------------------------------- booking and ratings --

def _new_doctor(client, token, moh_second):
    p, _ = _citizen(client, token)
    fac = next(f["id"] for f in client.get("/facilities", headers=token(BGD_REGISTRAR)).json()
               if f["code"] == "SYN-BGD-C1")
    a = activate_role(client, token(MOH_FEDERAL), moh_second, p["id"], {
        "role": "doctor", "specialty": "dermatology", "facility_id": fac, "license_number": "SYN-D-1",
        "evidence_ref": "SYN-D-1"})
    doc = bearer(sign_in(client, p["health_id"], a["id"]))
    r = client.put("/practice/schedule", headers=doc,
                   json=[{"weekdays": [0, 1, 2, 3, 4, 5, 6], "start": "00:00", "end": "23:40", "slot_minutes": 20}])
    assert r.status_code == 200, r.text
    return p, a, doc


def test_booking_visit_and_rating(client, token, moh_second):
    dp, a, doc = _new_doctor(client, token, moh_second)
    slots = client.get(f"/directory/assignments/{a['id']}/slots", headers=doc).json()
    assert len(slots) > 20

    # Professional portals do not book; citizens do.
    assert client.post("/appointments", json={"assignment_id": a["id"], "start_at": slots[0]},
                       headers=token(BGD_DOCTOR)).status_code == 403
    p1, h1 = _citizen(client, token)
    r = client.post("/appointments", json={"assignment_id": a["id"], "start_at": slots[0], "reason": "Rash"}, headers=h1)
    assert r.status_code == 201, r.text
    appt = r.json()
    _, h2 = _citizen(client, token)
    taken = client.post("/appointments", json={"assignment_id": a["id"], "start_at": slots[0]}, headers=h2)
    assert taken.status_code == 409 and taken.json()["error"]["code"] == "slot_unavailable"
    assert slots[0] not in client.get(f"/directory/assignments/{a['id']}/slots", headers=h2).json()
    # Booking for someone who is not your child or ward is refused.
    assert client.post("/appointments", json={"assignment_id": a["id"], "start_at": slots[1], "patient_id": p1["id"]},
                       headers=h2).status_code == 403

    # No rating before the visit took place.
    stars = {"courtesy": 5, "explanation": 4, "waiting": 3, "service": 5, "comment": "شرح واضح"}
    assert client.post(f"/appointments/{appt['id']}/rating", json=stars, headers=h1).status_code == 409

    today = client.get("/appointments/practice?days=2", headers=doc).json()
    mine = next(x for x in today if x["id"] == appt["id"])
    assert mine["patient"]["health_id"] == p1["health_id"]
    assert client.post(f"/appointments/{appt['id']}/complete", headers=doc).status_code == 200
    # The visit opened an encounter, so the doctor can now read the record.
    assert client.get(f"/patients/{p1['id']}/record", headers=doc).status_code == 200

    assert client.post(f"/appointments/{appt['id']}/rating", json=stars, headers=h1).status_code == 201
    assert client.post(f"/appointments/{appt['id']}/rating", json=stars, headers=h1).status_code == 409
    # Another citizen cannot rate someone else's visit.
    assert client.post(f"/appointments/{appt['id']}/rating", json=stars, headers=h2).status_code == 403

    page = client.get(f"/directory/practitioners/{dp['id']}", headers=h2).json()
    assert page["rating"]["count"] == 1 and page["rating"]["shown"] is False and page["comments"] == []

    # Four more real visits: the average appears, without who rated.
    for i in range(4):
        _, hc = _citizen(client, token)
        s = client.get(f"/directory/assignments/{a['id']}/slots", headers=hc).json()[i + 1]
        x = client.post("/appointments", json={"assignment_id": a["id"], "start_at": s}, headers=hc).json()
        client.post(f"/appointments/{x['id']}/complete", headers=doc)
        assert client.post(f"/appointments/{x['id']}/rating", headers=hc,
                           json={"courtesy": 4, "explanation": 4, "waiting": 4, "service": 4}).status_code == 201
    page = client.get(f"/directory/practitioners/{dp['id']}", headers=h2)
    rating = page.json()["rating"]
    assert rating["shown"] is True and rating["count"] == 5 and rating["overall"] == 4.0
    assert page.json()["comments"][0]["text"] == "شرح واضح"
    assert p1["health_id"] not in page.text and p1["name_ar"] not in page.text

    # Cancelling frees the slot.
    _, h3 = _citizen(client, token)
    s = client.get(f"/directory/assignments/{a['id']}/slots", headers=h3).json()[0]
    x = client.post("/appointments", json={"assignment_id": a["id"], "start_at": s}, headers=h3).json()
    assert client.post(f"/appointments/{x['id']}/cancel", headers=h3).json()["status"] == "cancelled"
    assert s in client.get(f"/directory/assignments/{a['id']}/slots", headers=h3).json()


def test_comment_moderation(client, token):
    from ssbn import db as dbm
    from ssbn.models import Rating
    s = next(dbm.get_db())
    rid = s.query(Rating.id).first()[0]
    s.close()
    assert client.post(f"/ratings/{rid}/hide", json={"reason": "Contains a phone number"},
                       headers=token(BGD_DOCTOR)).status_code == 403
    r = client.post(f"/ratings/{rid}/hide", json={"reason": "Contains a phone number"}, headers=token(ADMIN))
    assert r.json()["status"] == "hidden"


# ------------------------------------------------------ address verification --

def test_workplace_address_needs_verification(client, token):
    _, h = _citizen(client, token)
    before = _fac(client, h, "SYN-BGD-P1")
    body = {"address": "حي تجريبي 2، شارع 15، بغداد", "lat": 33.33, "lon": 44.40, "evidence_ref": "SYN-MUN-7"}
    assert client.post(f"/facilities/{before['id']}/location-change", json=body, headers=h).status_code == 403
    r = client.post(f"/facilities/{before['id']}/location-change", json=body, headers=token(BGD_DOCTOR))
    assert r.status_code == 202
    assert client.post(f"/facilities/{before['id']}/location-change", json=body,
                       headers=token(BGD_DOCTOR)).status_code == 409
    # Nothing changes publicly until verified.
    still = _fac(client, h, "SYN-BGD-P1")
    assert still["address"] == before["address"] and still["address_update_pending"] is True

    assert any(x["facility_id"] == before["id"] for x in client.get("/location-changes", headers=token(MOH_FEDERAL)).json())
    assert client.post(f"/facilities/{before['id']}/location-change/decision", json={"approve": True},
                       headers=token(MOH_KRG)).status_code == 403
    assert client.post(f"/facilities/{before['id']}/location-change/decision", json={"approve": True},
                       headers=token(BGD_DOCTOR)).status_code == 403
    r = client.post(f"/facilities/{before['id']}/location-change/decision", json={"approve": True},
                    headers=token(MOH_FEDERAL))
    assert r.status_code == 200
    after = _fac(client, h, "SYN-BGD-P1")
    assert after["address"] == body["address"] and after["lat"] == 33.33 and after["address_update_pending"] is False
