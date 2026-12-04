"""SSBN Healthcare Directory & Smart Matching, National Health Map,
appointments, visit ratings and verification of workplace addresses.
Rules are described in ssbn/directory.py."""
from __future__ import annotations

from collections import defaultdict
from datetime import datetime, timedelta, timezone
from typing import Literal

from fastapi import APIRouter, Depends, Query
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.orm import Session

from .. import audit, directory as D
from ..db import get_db
from ..i18n import SSBNError
from ..models import (
    Appointment, CredentialDocument, Encounter, Facility, Person, PractitionerSchedule, Rating, RoleAssignment,
    utcnow,
)
from ..security import CurrentUser, assignment_is_active, current_user, grant_facility_care, guardian_of, require
from .admin import KRG_GOVERNORATES

router = APIRouter(tags=["healthcare directory"])

PUBLIC_DOCS = ("qualification", "specialty_certificate", "practice_license")


def _aware(t: datetime) -> datetime:
    return t if t.tzinfo else t.replace(tzinfo=timezone.utc)


def _origin(lat: float | None, lon: float | None, governorate: str | None) -> tuple[float | None, float | None]:
    if lat is not None and lon is not None:
        return lat, lon
    return D.GOVERNORATE_CENTRES.get(governorate or "", (None, None))


def _active_doctors(db: Session) -> list[RoleAssignment]:
    return [a for a in db.scalars(select(RoleAssignment).where(RoleAssignment.role == "doctor",
                                                               RoleAssignment.status == "active"))
            if assignment_is_active(a)]


def _ratings_by(db: Session, col) -> dict[str, list[Rating]]:
    out: dict[str, list[Rating]] = defaultdict(list)
    for r in db.scalars(select(Rating).where(Rating.status == "published")):
        out[getattr(r, col)].append(r)
    return out


def _facility_card(f: Facility, lat, lon, doctors: list[RoleAssignment], ratings) -> dict:
    verified = f.location_verified_at is not None
    flat, flon = (f.lat, f.lon) if verified else (None, None)
    return {
        "id": f.id, "code": f.code, "name_ar": f.name_ar, "name_en": f.name_en, "kind": f.kind,
        "governorate": f.governorate, "authority": f.authority,
        "address": f.address if verified else None, "lat": flat, "lon": flon,
        "location_verified": verified, "address_update_pending": f.pending_location is not None,
        "phone": f.phone, "opening_hours": f.opening_hours, "emergency_24h": f.emergency_24h,
        "services": f.services or [], "accessibility": f.accessibility or [],
        "specialties": sorted({a.specialty for a in doctors if a.specialty}),
        "doctors_count": len({a.person_id for a in doctors}),
        "rating": D.rating_summary(ratings),
        **D.travel(lat, lon, flat, flon), "directions": D.directions(flat, flon),
    }


# ------------------------------------------------------------------ reference --

@router.get("/directory/reference")
def reference(_: CurrentUser = Depends(current_user)):
    """Labels for services, accessibility features, specialties, governorates."""
    pack = lambda d: [{"code": k, "ar": v[0], "en": v[1]} for k, v in d.items()]
    return {"services": pack(D.SERVICES), "accessibility": pack(D.ACCESSIBILITY),
            "specialties": pack(D.SPECIALTIES), "governorates": sorted(D.GOVERNORATE_CENTRES),
            "min_ratings_shown": D.MIN_RATINGS_SHOWN,
            "eta_note": f"Estimate: straight-line distance x {D.ROAD_FACTOR} at {D.AVG_SPEED_KMH} km/h."}


# ------------------------------------------------------------------ map --

@router.get("/directory/map")
def health_map(kind: str | None = None, db: Session = Depends(get_db), _: CurrentUser = Depends(current_user)):
    """National Health Map: every facility with a verified location."""
    stmt = select(Facility).where(Facility.location_verified_at.is_not(None))
    if kind:
        stmt = stmt.where(Facility.kind.in_(kind.split(",")))
    return [{"id": f.id, "name_ar": f.name_ar, "kind": f.kind, "lat": f.lat, "lon": f.lon,
             "governorate": f.governorate, "emergency_24h": f.emergency_24h} for f in db.scalars(stmt)]


# ------------------------------------------------------------------ facilities --

@router.get("/directory/facilities")
def search_facilities(
    q: str | None = None, kind: str | None = None, governorate: str | None = None,
    service: str | None = None, specialty: str | None = None,
    accessible: str | None = Query(None, description="Comma-separated features that must all be present."),
    lat: float | None = None, lon: float | None = None, limit: int = Query(50, le=200),
    db: Session = Depends(get_db), _: CurrentUser = Depends(current_user),
):
    olat, olon = _origin(lat, lon, governorate)
    doctors = defaultdict(list)
    for a in _active_doctors(db):
        doctors[a.facility_id].append(a)
    ratings = _ratings_by(db, "facility_id")
    need = set(accessible.split(",")) if accessible else set()
    out = []
    for f in db.scalars(select(Facility)):
        if kind and f.kind not in kind.split(","):
            continue
        if governorate and f.governorate != governorate:
            continue
        if service and service not in (f.services or []):
            continue
        if need and not need <= set(f.accessibility or []):
            continue
        if specialty and specialty not in {a.specialty for a in doctors[f.id]}:
            continue
        if q and q.lower() not in f"{f.name_ar} {f.name_en or ''} {f.address or ''}".lower():
            continue
        out.append(_facility_card(f, olat, olon, doctors[f.id], ratings[f.id]))
    out.sort(key=lambda c: (c["distance_km"] is None, c["distance_km"] or 0, c["name_ar"]))
    return out[:limit]


@router.get("/directory/facilities/{facility_id}")
def facility_page(facility_id: str, lat: float | None = None, lon: float | None = None,
                  db: Session = Depends(get_db), _: CurrentUser = Depends(current_user)):
    f = db.get(Facility, facility_id)
    if f is None:
        raise SSBNError(404, "record_not_found")
    docs = [a for a in _active_doctors(db) if a.facility_id == f.id]
    ratings = list(db.scalars(select(Rating).where(Rating.facility_id == f.id, Rating.status == "published")))
    card = _facility_card(f, lat, lon, docs, ratings)
    people = {p.id: p for p in db.scalars(select(Person).where(Person.id.in_({a.person_id for a in docs})))}
    card["doctors"] = [{"person_id": a.person_id, "assignment_id": a.id, "name_ar": people[a.person_id].name_ar,
                        "specialty": a.specialty} for a in docs]
    card["comments"] = _comments(ratings)
    return card


def _comments(ratings: list[Rating]) -> list[dict]:
    if len(ratings) < D.MIN_RATINGS_SHOWN:
        return []
    with_text = sorted((r for r in ratings if r.comment), key=lambda r: r.created_at, reverse=True)[:10]
    return [{"text": r.comment, "month": r.created_at.strftime("%Y-%m"),
             "overall": round((r.courtesy + r.explanation + r.waiting + r.service) / 4, 1)} for r in with_text]


# ------------------------------------------------------------------ doctors --

def _qualifications(db: Session, assignment_ids: list[str]) -> list[dict]:
    docs = db.scalars(select(CredentialDocument).where(CredentialDocument.assignment_id.in_(assignment_ids),
                                                       CredentialDocument.status == "verified",
                                                       CredentialDocument.kind.in_(PUBLIC_DOCS)))
    seen, out, licence = set(), [], None
    for d in docs:
        if d.kind == "practice_license":
            # One licence per person, whatever the number of workplaces: show
            # its validity, never its number.
            if licence is None or (licence.expires_on and (d.expires_on is None or d.expires_on > licence.expires_on)):
                licence = d
            continue
        key = (d.kind, d.title or d.reference)
        if key in seen:
            continue
        seen.add(key)
        out.append({"kind": d.kind, "title": d.title, "issuer": d.issuer,
                    "year": d.issued_on.year if d.issued_on else None, "valid_until": None})
    if licence is not None:
        out.append({"kind": "practice_license", "title": None, "issuer": licence.issuer, "year": None,
                    "valid_until": licence.expires_on})
    return out


def _next_slot(db: Session, a: RoleAssignment, days: int = 14) -> datetime | None:
    free = _free_slots(db, a, days)
    return free[0] if free else None


def _free_slots(db: Session, a: RoleAssignment, days: int) -> list[datetime]:
    schedules = list(db.scalars(select(PractitionerSchedule).where(PractitionerSchedule.assignment_id == a.id)))
    if not schedules:
        return []
    taken = {_aware(t) for t in db.scalars(select(Appointment.start_at).where(
        Appointment.assignment_id == a.id, Appointment.status.in_(("booked", "completed"))))}
    return [t for t in D.slot_times(schedules, days) if t not in taken]


@router.get("/directory/practitioners")
def search_practitioners(
    specialty: str | None = None, governorate: str | None = None, q: str | None = None,
    accessible: str | None = None, lat: float | None = None, lon: float | None = None,
    sort: Literal["match", "distance", "soonest", "rating"] = "match", limit: int = Query(30, le=100),
    db: Session = Depends(get_db), _: CurrentUser = Depends(current_user),
):
    """Smart matching: doctors by specialty and area, ranked by transparent
    rules (distance, soonest appointment, rating). No paid placement."""
    olat, olon = _origin(lat, lon, governorate)
    facilities = {f.id: f for f in db.scalars(select(Facility))}
    ratings = _ratings_by(db, "practitioner_id")
    need = set(accessible.split(",")) if accessible else set()
    by_person: dict[str, list[RoleAssignment]] = defaultdict(list)
    for a in _active_doctors(db):
        f = facilities.get(a.facility_id)
        if f is None or (specialty and a.specialty != specialty) or (governorate and f.governorate != governorate):
            continue
        if need and not need <= set(f.accessibility or []):
            continue
        by_person[a.person_id].append(a)
    people = {p.id: p for p in db.scalars(select(Person).where(Person.id.in_(set(by_person))))}
    now = datetime.now(timezone.utc)
    out = []
    for pid, assignments in by_person.items():
        p = people[pid]
        if q and q.lower() not in f"{p.name_ar} {p.name_latin or ''}".lower():
            continue
        places = []
        for a in assignments:
            f = facilities[a.facility_id]
            verified = f.location_verified_at is not None
            t = D.travel(olat, olon, f.lat if verified else None, f.lon if verified else None)
            nxt = _next_slot(db, a)
            places.append({"assignment_id": a.id, "facility_id": f.id, "facility_name": f.name_ar,
                           "kind": f.kind, "governorate": f.governorate, "next_slot": nxt, **t})
        near = min((x["distance_km"] for x in places if x["distance_km"] is not None), default=None)
        soon = min((x["next_slot"] for x in places if x["next_slot"]), default=None)
        rs = D.rating_summary(ratings[pid])
        days = (soon - now).total_seconds() / 86400 if soon else None
        out.append({"person_id": pid, "name_ar": p.name_ar, "name_latin": p.name_latin, "sex": p.sex,
                    "specialties": sorted({a.specialty for a in assignments if a.specialty}),
                    "workplaces": places, "nearest_km": near, "next_slot": soon, "rating": rs,
                    "score": D.match_score(near, days, rs["overall"]),
                    "why": {"distance_km": near, "days_to_next_slot": round(days, 1) if days is not None else None,
                            "rating": rs["overall"]}})
    key = {"match": lambda d: -d["score"],
           "distance": lambda d: (d["nearest_km"] is None, d["nearest_km"] or 0),
           "soonest": lambda d: (d["next_slot"] is None, d["next_slot"] or now),
           "rating": lambda d: -(d["rating"]["overall"] or 0)}[sort]
    out.sort(key=key)
    return out[:limit]


@router.get("/directory/practitioners/{person_id}")
def practitioner_page(person_id: str, lat: float | None = None, lon: float | None = None,
                      db: Session = Depends(get_db), _: CurrentUser = Depends(current_user)):
    """Public page of a doctor: name, specialty, verified qualifications,
    licence validity, workplaces. No home address, phone or health data."""
    assignments = [a for a in _active_doctors(db) if a.person_id == person_id]
    if not assignments:
        raise SSBNError(404, "record_not_found")
    p = db.get(Person, person_id)
    ratings = list(db.scalars(select(Rating).where(Rating.practitioner_id == person_id, Rating.status == "published")))
    places = []
    for a in assignments:
        f = db.get(Facility, a.facility_id)
        card = _facility_card(f, lat, lon, [a], [])
        sched = db.scalars(select(PractitionerSchedule).where(PractitionerSchedule.assignment_id == a.id))
        places.append({"assignment_id": a.id, "specialty": a.specialty, "facility": card,
                       "schedule": [{"weekdays": s.weekdays, "from": f"{s.start_minute // 60:02d}:{s.start_minute % 60:02d}",
                                     "to": f"{s.end_minute // 60:02d}:{s.end_minute % 60:02d}"} for s in sched],
                       "next_slot": _next_slot(db, a)})
    return {"person_id": p.id, "name_ar": p.name_ar, "name_latin": p.name_latin, "sex": p.sex,
            "specialties": sorted({a.specialty for a in assignments if a.specialty}),
            "credential_status": "verified", "qualifications": _qualifications(db, [a.id for a in assignments]),
            "workplaces": places, "rating": D.rating_summary(ratings), "comments": _comments(ratings)}


@router.get("/directory/assignments/{assignment_id}/slots")
def slots(assignment_id: str, days: int = Query(7, ge=1, le=30), db: Session = Depends(get_db),
          _: CurrentUser = Depends(current_user)):
    a = db.get(RoleAssignment, assignment_id)
    if a is None or a.role != "doctor" or not assignment_is_active(a):
        raise SSBNError(404, "record_not_found")
    return [t.isoformat() for t in _free_slots(db, a, days)]


# ------------------------------------------------------------------ appointments --

class BookIn(BaseModel):
    assignment_id: str
    start_at: datetime
    reason: str | None = Field(None, max_length=255)
    patient_id: str | None = Field(None, description="A child or ward; omit to book for yourself.")


def _appt_out(db: Session, x: Appointment, with_patient: bool = False) -> dict:
    a = db.get(RoleAssignment, x.assignment_id)
    f = db.get(Facility, x.facility_id)
    doc = db.get(Person, a.person_id)
    out = {"id": x.id, "start_at": _aware(x.start_at), "status": x.status, "reason": x.reason,
           "doctor_name": doc.name_ar, "doctor_id": doc.id, "specialty": a.specialty, "facility_name": f.name_ar,
           "facility_id": f.id, "directions": D.directions(f.lat, f.lon) if f.location_verified_at else None,
           "rated": db.scalar(select(Rating.id).where(Rating.appointment_id == x.id)) is not None,
           "can_rate": _can_rate(db, x)}
    if with_patient:
        p = db.get(Person, x.patient_id)
        out["patient"] = {"id": p.id, "name_ar": p.name_ar, "health_id": p.health_id}
    else:
        out["patient_id"] = x.patient_id
    return out


def _can_rate(db: Session, x: Appointment) -> bool:
    return (x.status == "completed" and x.completed_at is not None
            and _aware(x.completed_at) >= datetime.now(timezone.utc) - timedelta(days=D.RATING_WINDOW_DAYS)
            and db.scalar(select(Rating.id).where(Rating.appointment_id == x.id)) is None)


@router.post("/appointments", status_code=201)
def book(body: BookIn, db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    if not user.is_citizen:
        raise SSBNError(403, "invalid_portal")
    patient_id = body.patient_id or user.id
    if patient_id != user.id and not guardian_of(db, user.id, patient_id):
        raise SSBNError(403, "forbidden")
    a = db.get(RoleAssignment, body.assignment_id)
    if a is None or a.role != "doctor" or not assignment_is_active(a):
        raise SSBNError(404, "record_not_found")
    if a.person_id == patient_id:
        raise SSBNError(422, "invalid_input")
    start = _aware(body.start_at).astimezone(timezone.utc)
    if start not in set(_free_slots(db, a, 30)):
        raise SSBNError(409, "slot_unavailable")
    open_count = len(list(db.scalars(select(Appointment.id).where(
        Appointment.patient_id == patient_id, Appointment.status == "booked",
        Appointment.start_at > datetime.now(timezone.utc)))))
    if open_count >= D.MAX_OPEN_BOOKINGS:
        raise SSBNError(409, "slot_unavailable", reason="too_many_open_bookings")
    patient = db.get(Person, patient_id)
    x = Appointment(patient_id=patient_id, booked_by=user.id, assignment_id=a.id, facility_id=a.facility_id,
                    start_at=start, reason=body.reason, is_synthetic=patient.is_synthetic)
    db.add(x)
    db.flush()
    audit.log(db, user, "create", "Appointment", x.id, patient_id)
    db.commit()
    return _appt_out(db, x)


@router.get("/appointments/mine")
def my_appointments(db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    """Citizen: my appointments and those I booked for my children or wards."""
    if not user.is_citizen:
        raise SSBNError(403, "invalid_portal")
    rows = db.scalars(select(Appointment).where((Appointment.patient_id == user.id) | (Appointment.booked_by == user.id))
                      .order_by(Appointment.start_at.desc()).limit(100))
    return [_appt_out(db, x) for x in rows]


def _citizen_appt(db: Session, appt_id: str, user: CurrentUser) -> Appointment:
    x = db.get(Appointment, appt_id)
    if x is None:
        raise SSBNError(404, "record_not_found")
    if not user.is_citizen or (x.patient_id != user.id and x.booked_by != user.id
                               and not guardian_of(db, user.id, x.patient_id)):
        raise SSBNError(403, "forbidden")
    return x


@router.post("/appointments/{appt_id}/cancel")
def cancel(appt_id: str, db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    x = _citizen_appt(db, appt_id, user)
    if x.status != "booked":
        raise SSBNError(409, "invalid_status")
    x.status = "cancelled"
    audit.log(db, user, "update", "Appointment", x.id, x.patient_id, purpose="cancelled")
    db.commit()
    return _appt_out(db, x)


@router.get("/appointments/practice")
def practice_appointments(days: int = Query(1, ge=1, le=14), db: Session = Depends(get_db),
                          user: CurrentUser = Depends(current_user)):
    """Doctor: appointments at the workplace of the open portal."""
    if user.role != "doctor":
        raise SSBNError(403, "forbidden")
    start = datetime.now(D.BAGHDAD_TZ).replace(hour=0, minute=0, second=0, microsecond=0)
    rows = db.scalars(select(Appointment).where(
        Appointment.assignment_id == user.assignment_id, Appointment.start_at >= start.astimezone(timezone.utc),
        Appointment.start_at < (start + timedelta(days=days)).astimezone(timezone.utc)).order_by(Appointment.start_at))
    return [_appt_out(db, x, with_patient=True) for x in rows]


def _practice_appt(db: Session, appt_id: str, user: CurrentUser) -> Appointment:
    x = db.get(Appointment, appt_id)
    if x is None:
        raise SSBNError(404, "record_not_found")
    if user.role != "doctor" or x.assignment_id != user.assignment_id:
        raise SSBNError(403, "forbidden")
    if x.status != "booked":
        raise SSBNError(409, "invalid_status")
    return x


@router.post("/appointments/{appt_id}/complete")
def complete(appt_id: str, db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    """The visit took place: opens an encounter (and so a care relationship)
    and lets the patient rate the visit."""
    x = _practice_appt(db, appt_id, user)
    now = utcnow()
    x.status, x.completed_at = "completed", now
    enc = Encounter(patient_id=x.patient_id, facility_id=x.facility_id, encounter_class="outpatient",
                    reason=x.reason or "Booked appointment", started_at=x.start_at, ended_at=now,
                    status="completed", created_by=user.id, updated_by=user.id)
    db.add(enc)
    db.flush()
    audit.record_version(db, enc, "Encounter", user)
    grant_facility_care(db, x.patient_id, x.facility_id)
    audit.log(db, user, "update", "Appointment", x.id, x.patient_id, purpose="completed")
    db.commit()
    return _appt_out(db, x, with_patient=True)


@router.post("/appointments/{appt_id}/no-show")
def no_show(appt_id: str, db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    x = _practice_appt(db, appt_id, user)
    x.status = "no_show"
    audit.log(db, user, "update", "Appointment", x.id, x.patient_id, purpose="no_show")
    db.commit()
    return _appt_out(db, x, with_patient=True)


# ------------------------------------------------------------------ ratings --

class RatingIn(BaseModel):
    courtesy: int = Field(ge=1, le=5)
    explanation: int = Field(ge=1, le=5)
    waiting: int = Field(ge=1, le=5)
    service: int = Field(ge=1, le=5)
    comment: str | None = Field(None, max_length=500)


@router.post("/appointments/{appt_id}/rating", status_code=201)
def rate(appt_id: str, body: RatingIn, db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    """Rate a visit that really took place: completed, within 30 days, once."""
    x = _citizen_appt(db, appt_id, user)
    if not _can_rate(db, x):
        raise SSBNError(409, "rating_not_allowed")
    a = db.get(RoleAssignment, x.assignment_id)
    r = Rating(appointment_id=x.id, patient_id=x.patient_id, assignment_id=a.id, practitioner_id=a.person_id,
               facility_id=x.facility_id, is_synthetic=x.is_synthetic, **body.model_dump())
    db.add(r)
    db.flush()
    audit.log(db, user, "create", "Rating", r.id, x.patient_id)
    db.commit()
    return {"id": r.id, "status": r.status}


class HideIn(BaseModel):
    reason: str = Field(min_length=5)


@router.post("/ratings/{rating_id}/hide")
def hide_rating(rating_id: str, body: HideIn, db: Session = Depends(get_db),
                user: CurrentUser = Depends(require("directory.moderate"))):
    """Moderation: hide a comment that breaks the publishing rules (personal
    data, insults). The reason is logged; ratings are not edited."""
    r = db.get(Rating, rating_id)
    if r is None:
        raise SSBNError(404, "record_not_found")
    r.status, r.hidden_reason = "hidden", body.reason
    audit.log(db, user, "update", "Rating", r.id, None, purpose="hidden", detail={"reason": body.reason})
    db.commit()
    return {"id": r.id, "status": r.status}


# ----------------------------------------------- workplace address verification --

class LocationChangeIn(BaseModel):
    address: str = Field(min_length=5)
    lat: float = Field(ge=29, le=37.5)
    lon: float = Field(ge=38.5, le=48.8)
    evidence_ref: str = Field(min_length=3, description="Licence of premises, lease or municipality reference.")


def _expected_authority(f: Facility) -> str:
    region = "krg_moh" if f.governorate in KRG_GOVERNORATES else "federal_moh"
    return f.authority if f.authority != "private" else region


@router.post("/facilities/{facility_id}/location-change", status_code=202)
def request_location_change(facility_id: str, body: LocationChangeIn, db: Session = Depends(get_db),
                            user: CurrentUser = Depends(current_user)):
    """A professional working at the facility asks to set or change its
    official address. Nothing changes publicly until the competent authority
    verifies it."""
    f = db.get(Facility, facility_id)
    if f is None:
        raise SSBNError(404, "record_not_found")
    if user.is_citizen or (user.facility_id != f.id and user.role != "admin"):
        raise SSBNError(403, "forbidden")
    if f.pending_location is not None:
        raise SSBNError(409, "location_change_pending")
    f.pending_location = {**body.model_dump(), "requested_by": user.id, "requested_at": utcnow().isoformat()}
    audit.log(db, user, "create", "LocationChange", f.id, None, detail=body.model_dump())
    db.commit()
    return {"facility_id": f.id, "status": "pending_verification"}


@router.get("/location-changes")
def pending_location_changes(db: Session = Depends(get_db), user: CurrentUser = Depends(require("location.verify"))):
    rows = db.scalars(select(Facility).where(Facility.pending_location.is_not(None)))
    return [{"facility_id": f.id, "code": f.code, "name_ar": f.name_ar, "governorate": f.governorate,
             "current": {"address": f.address, "lat": f.lat, "lon": f.lon,
                         "verified": f.location_verified_at is not None},
             "requested": f.pending_location} for f in rows if _expected_authority(f) == user.authority]


class LocationDecisionIn(BaseModel):
    approve: bool
    note: str | None = None


@router.post("/facilities/{facility_id}/location-change/decision")
def decide_location_change(facility_id: str, body: LocationDecisionIn, db: Session = Depends(get_db),
                           user: CurrentUser = Depends(require("location.verify"))):
    f = db.get(Facility, facility_id)
    if f is None or f.pending_location is None:
        raise SSBNError(404, "record_not_found")
    if _expected_authority(f) != user.authority:
        raise SSBNError(403, "authority_mismatch")
    if f.pending_location.get("requested_by") == user.id:
        raise SSBNError(403, "four_eyes_required")
    req = f.pending_location
    if body.approve:
        f.address, f.lat, f.lon = req["address"], req["lat"], req["lon"]
        f.location_verified_by, f.location_verified_at = user.id, utcnow()
    f.pending_location = None
    audit.log(db, user, "verify" if body.approve else "reject", "LocationChange", f.id, None,
              detail={"note": body.note, **req})
    db.commit()
    return {"facility_id": f.id, "address": f.address, "lat": f.lat, "lon": f.lon,
            "location_verified": f.location_verified_at is not None}


# ------------------------------------------------------------------ clinic hours --

class ScheduleBlock(BaseModel):
    weekdays: list[int] = Field(min_length=1, description="0=Monday ... 6=Sunday")
    start: str = Field(pattern=r"^\d{2}:\d{2}$")
    end: str = Field(pattern=r"^\d{2}:\d{2}$")
    slot_minutes: int = Field(20, ge=10, le=60)


def _minutes(hhmm: str) -> int:
    h, m = map(int, hhmm.split(":"))
    if h > 23 or m > 59:
        raise SSBNError(422, "invalid_input", field="time")
    return h * 60 + m


@router.put("/practice/schedule")
def set_schedule(blocks: list[ScheduleBlock], db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    """Doctor: weekly bookable hours at the workplace of the open portal.
    Existing bookings are kept."""
    if user.role != "doctor":
        raise SSBNError(403, "forbidden")
    rows = []
    for b in blocks:
        s, e = _minutes(b.start), _minutes(b.end)
        if e <= s or any(d < 0 or d > 6 for d in b.weekdays):
            raise SSBNError(422, "invalid_input")
        rows.append(PractitionerSchedule(assignment_id=user.assignment_id, weekdays=sorted(set(b.weekdays)),
                                         start_minute=s, end_minute=e, slot_minutes=b.slot_minutes))
    for old in db.scalars(select(PractitionerSchedule).where(PractitionerSchedule.assignment_id == user.assignment_id)):
        db.delete(old)
    db.add_all(rows)
    audit.log(db, user, "update", "Schedule", user.assignment_id, None,
              detail={"blocks": [b.model_dump() for b in blocks]})
    db.commit()
    return {"assignment_id": user.assignment_id, "blocks": [b.model_dump() for b in blocks]}


@router.get("/practice/schedule")
def get_schedule(db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    if user.role != "doctor":
        raise SSBNError(403, "forbidden")
    rows = db.scalars(select(PractitionerSchedule).where(PractitionerSchedule.assignment_id == user.assignment_id))
    return [{"weekdays": s.weekdays, "start": f"{s.start_minute // 60:02d}:{s.start_minute % 60:02d}",
             "end": f"{s.end_minute // 60:02d}:{s.end_minute % 60:02d}", "slot_minutes": s.slot_minutes} for s in rows]
