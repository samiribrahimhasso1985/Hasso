"""Clinical record: entries, full record view, history, emergency access and
the patient's access log."""
from __future__ import annotations

from datetime import timedelta, timezone

from fastapi import APIRouter, Depends, Query
from pydantic import BaseModel
from sqlalchemy import or_, select
from sqlalchemy.orm import Session

from .. import audit, safety
from ..clinical import KINDS, PROTECTED_FIELDS, Kind
from ..db import get_db
from ..i18n import SSBNError
from ..models import Allergy, AuditEvent, CareRelationship, Encounter, Medication, Observation, Person, utcnow
from ..schemas import BreakGlassIn, EntryPatch, PatientOut, PatientRecord
from ..security import (
    BREAK_GLASS_HOURS, OBSERVATION_CATEGORIES, WRITE_ROLES, CurrentUser, current_user,
    grant_facility_care, has_care_relationship, require,
)
from .patients import load_patient

router = APIRouter(tags=["clinical record"])


def _kind(kind: str) -> Kind:
    if kind not in KINDS:
        raise SSBNError(404, "record_not_found")
    return KINDS[kind]


def ensure_clinical_read(db: Session, user: CurrentUser, patient: Person) -> None:
    if not user.can("record.read"):
        audit.log(db, user, "denied", "Patient", patient.id, patient.id, purpose="clinical read")
        db.commit()
        raise SSBNError(403, "forbidden")
    if not has_care_relationship(db, user, patient):
        audit.log(db, user, "denied", "Patient", patient.id, patient.id, purpose="no care relationship")
        db.commit()
        raise SSBNError(403, "no_care_relationship")


def _check_encounter(db: Session, encounter_id: str | None, patient_id: str) -> None:
    """An entry may only point at an encounter of the same patient."""
    if encounter_id is None:
        return
    enc = db.get(Encounter, encounter_id)
    if enc is None or enc.patient_id != patient_id:
        raise SSBNError(422, "record_not_found", field="encounter_id")


def _entries(db: Session, k: Kind, patient_id: str) -> list:
    return list(db.scalars(
        select(k.model).where(k.model.patient_id == patient_id).order_by(getattr(k.model, k.order_by).desc())
    ))


# --------------------------------------------------------- emergency access --

@router.post("/patients/{patient_id}/break-glass", status_code=201)
def break_glass(patient_id: str, body: BreakGlassIn, db: Session = Depends(get_db),
                user: CurrentUser = Depends(require("break_glass"))):
    """Emergency access to a patient with no care relationship. Granted at
    once for a limited time, always logged with the stated reason, and listed
    in the patient's access log for auditor review."""
    p = load_patient(db, patient_id)
    expires = utcnow() + timedelta(hours=BREAK_GLASS_HOURS)
    db.add(CareRelationship(patient_id=p.id, practitioner_id=user.id, reason="break_glass", expires_at=expires))
    audit.log(db, user, "break_glass", "Patient", p.id, p.id, purpose=body.reason)
    db.commit()
    return {"patient_id": p.id, "expires_at": expires}


@router.get("/patients/{patient_id}/access-log")
def access_log(patient_id: str, limit: int = Query(100, le=500), db: Session = Depends(get_db),
               user: CurrentUser = Depends(require("audit.read"))):
    """Everyone who read or changed this patient's file. In a later phase the
    patient sees the same list in the citizen app."""
    p = load_patient(db, patient_id)
    rows = db.scalars(select(AuditEvent).where(AuditEvent.patient_id == p.id)
                      .order_by(AuditEvent.at.desc()).limit(limit))
    out = [{"at": r.at, "actor_id": r.actor_id, "actor_role": r.actor_role, "facility_id": r.facility_id,
            "action": r.action, "resource_type": r.resource_type, "purpose": r.purpose} for r in rows]
    audit.log(db, user, "read", "AuditEvent", None, p.id, purpose="access log review")
    db.commit()
    return out


# -------------------------------------------------------- medication safety --

def _prescription_alerts(db: Session, patient_id: str, drug: str) -> list[safety.Alert]:
    current = [m.name for m in db.scalars(select(Medication).where(
        Medication.patient_id == patient_id, Medication.status == "active"))]
    allergies = [a.substance for a in db.scalars(select(Allergy).where(
        Allergy.patient_id == patient_id, Allergy.status == "active"))]
    return safety.check_prescription(drug, current, allergies)


class DrugCheckIn(BaseModel):
    name: str


@router.post("/patients/{patient_id}/medication-check")
def medication_check(patient_id: str, body: DrugCheckIn, db: Session = Depends(get_db),
                     user: CurrentUser = Depends(require("record.read"))):
    """Check a drug against the patient's current medicines and allergies
    before prescribing. Nothing is saved."""
    p = load_patient(db, patient_id)
    ensure_clinical_read(db, user, p)
    return {"alerts": [a.to_dict() for a in _prescription_alerts(db, p.id, body.name)]}


# --------------------------------------------------------- critical results --

@router.get("/critical-results")
def critical_results(db: Session = Depends(get_db), user: CurrentUser = Depends(require("record.read"))):
    """Unacknowledged critical results for patients of the user's facility."""
    if not user.facility_id:
        return []
    cared = select(CareRelationship.patient_id).where(CareRelationship.facility_id == user.facility_id)
    rows = db.execute(
        select(Observation, Person).join(Person, Person.id == Observation.patient_id)
        .where(Observation.critical.is_(True), Observation.critical_ack_at.is_(None),
               Observation.status != "entered-in-error",
               or_(Person.primary_facility_id == user.facility_id, Person.id.in_(cared)))
        .order_by(Observation.created_at))
    now = utcnow()
    out = []
    for o, p in rows:
        created = o.created_at if o.created_at.tzinfo else o.created_at.replace(tzinfo=timezone.utc)
        age = int((now - created).total_seconds() // 60)
        out.append({"observation_id": o.id, "patient_id": p.id, "patient_name": p.name_ar,
                    "health_id": p.health_id, "code": o.code, "display": o.display,
                    "value": o.value_number, "unit": o.unit, "reported_at": created,
                    "minutes_waiting": age,
                    "escalated": age >= safety.CRITICAL_ESCALATION_MINUTES,
                    "escalation_after_minutes": safety.CRITICAL_ESCALATION_MINUTES})
    return out


@router.post("/records/observations/{entry_id}/acknowledge")
def acknowledge_critical(entry_id: str, db: Session = Depends(get_db),
                         user: CurrentUser = Depends(require("record.read"))):
    row = db.get(Observation, entry_id)
    if row is None or not row.critical:
        raise SSBNError(404, "record_not_found")
    ensure_clinical_read(db, user, load_patient(db, row.patient_id))
    if row.critical_ack_at is None:
        row.critical_ack_at, row.critical_ack_by = utcnow(), user.id
        audit.log(db, user, "update", "Observation", row.id, row.patient_id, purpose="critical result acknowledged")
        db.commit()
    return KINDS["observations"].schema_out.model_validate(row)


# ------------------------------------------------------------ full record --

@router.get("/patients/{patient_id}/record", response_model=PatientRecord)
def full_record(patient_id: str, db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    p = load_patient(db, patient_id)
    ensure_clinical_read(db, user, p)
    out = {"patient": PatientOut.model_validate(p)}
    for name, k in KINDS.items():
        out[name] = [k.schema_out.model_validate(e) for e in _entries(db, k, p.id)]
    audit.log(db, user, "read", "Patient", p.id, p.id, purpose="full record")
    db.commit()
    return out


# ------------------------------------------------------------ entry lists --

@router.get("/patients/{patient_id}/{kind}")
def list_entries(patient_id: str, kind: str, db: Session = Depends(get_db),
                 user: CurrentUser = Depends(current_user)):
    k = _kind(kind)
    p = load_patient(db, patient_id)
    ensure_clinical_read(db, user, p)
    rows = _entries(db, k, p.id)
    audit.log(db, user, "read", k.resource_type, None, p.id, purpose=f"list {kind}")
    db.commit()
    return [k.schema_out.model_validate(r) for r in rows]


@router.post("/patients/{patient_id}/{kind}", status_code=201)
def create_entry(patient_id: str, kind: str, body: dict, db: Session = Depends(get_db),
                 user: CurrentUser = Depends(current_user)):
    k = _kind(kind)
    data = k.schema_in.model_validate(body)
    if user.role not in WRITE_ROLES[kind]:
        raise SSBNError(403, "forbidden")
    p = load_patient(db, patient_id)

    if kind == "observations" and data.category not in OBSERVATION_CATEGORIES.get(user.role, set()):
        raise SSBNError(403, "invalid_category")
    _check_encounter(db, getattr(data, "encounter_id", None), p.id)
    # Lab technicians report results without reading the record; everyone
    # else needs a care relationship, which opening an encounter creates.
    if kind == "encounters":
        grant_facility_care(db, p.id, user.facility_id)
    elif user.role != "lab_tech" and not has_care_relationship(db, user, p):
        raise SSBNError(403, "no_care_relationship")

    if data.client_ref:
        existing = db.scalar(select(k.model).where(k.model.client_ref == data.client_ref))
        if existing:
            if existing.patient_id != p.id:
                raise SSBNError(409, "version_conflict")
            return k.schema_out.model_validate(existing)

    alerts = []
    if kind == "medications":
        alerts = [a.to_dict() for a in _prescription_alerts(db, p.id, data.name)]
        if alerts and not data.override_reason:
            # The prescriber must change the drug or state why they proceed.
            raise SSBNError(409, "medication_safety_alert", alerts=alerts)

    row = k.model(**data.model_dump(), patient_id=p.id, facility_id=user.facility_id,
                  created_by=user.id, updated_by=user.id)
    if kind == "medications":
        row.safety_alerts = alerts or None
        if not alerts:
            row.override_reason = None
    if kind == "observations":
        row.critical = safety.is_critical(data.code, data.value_number)
    if kind == "encounters" and data.ended_at is not None:
        row.status = "completed"
    # Results entered by a clinician are released at once; results reported
    # by the laboratory wait for the responsible clinician (see release_result).
    if kind == "observations" and user.role != "lab_tech":
        row.released_at, row.released_by = utcnow(), user.id
    db.add(row)
    db.flush()
    audit.record_version(db, row, k.resource_type, user)
    audit.log(db, user, "create", k.resource_type, row.id, p.id)
    if alerts:
        audit.log(db, user, "safety_override", k.resource_type, row.id, p.id,
                  purpose=data.override_reason, detail={"alerts": alerts})
    db.commit()
    return k.schema_out.model_validate(row)


# ----------------------------------------------------- single entry update --

@router.patch("/records/{kind}/{entry_id}")
def update_entry(kind: str, entry_id: str, body: EntryPatch, db: Session = Depends(get_db),
                 user: CurrentUser = Depends(current_user)):
    k = _kind(kind)
    row = db.get(k.model, entry_id)
    if row is None:
        raise SSBNError(404, "record_not_found")
    if user.role not in WRITE_ROLES[kind] or user.role == "lab_tech" and row.created_by != user.id:
        raise SSBNError(403, "forbidden")
    p = load_patient(db, row.patient_id)
    if user.role != "lab_tech" and not has_care_relationship(db, user, p):
        raise SSBNError(403, "no_care_relationship")
    if body.version != row.version:
        raise SSBNError(409, "version_conflict", current_version=row.version)

    changes = {f: v for f, v in (body.model_extra or {}).items() if f not in PROTECTED_FIELDS}
    if "status" in changes and changes["status"] not in k.statuses:
        raise SSBNError(422, "invalid_status", allowed_statuses=list(k.statuses))
    # Validate the merged result against the input schema, so a patch cannot
    # store a value a create would have rejected.
    current = {f: getattr(row, f) for f in k.schema_in.model_fields if f != "client_ref"}
    merged = k.schema_in.model_validate({**current, **{f: v for f, v in changes.items() if f != "status"}})
    if kind == "observations" and merged.category not in OBSERVATION_CATEGORIES.get(user.role, set()):
        raise SSBNError(403, "invalid_category")
    _check_encounter(db, getattr(merged, "encounter_id", None), row.patient_id)
    for f in changes:
        if f == "status":
            row.status = changes[f]
        elif f in k.schema_in.model_fields:
            setattr(row, f, getattr(merged, f))
    row.version += 1
    row.updated_by = user.id
    row.updated_at = utcnow()
    db.flush()
    audit.record_version(db, row, k.resource_type, user)
    audit.log(db, user, "update", k.resource_type, row.id, row.patient_id, detail={"fields": sorted(changes)})
    db.commit()
    return k.schema_out.model_validate(row)


@router.post("/records/observations/{entry_id}/release")
def release_result(entry_id: str, db: Session = Depends(get_db),
                   user: CurrentUser = Depends(require("result.release"))):
    """The responsible clinician approves a laboratory result; only then does
    it appear in the citizen app."""
    row = db.get(Observation, entry_id)
    if row is None:
        raise SSBNError(404, "record_not_found")
    ensure_clinical_read(db, user, load_patient(db, row.patient_id))
    if row.released_at is None:
        row.released_at, row.released_by = utcnow(), user.id
        audit.log(db, user, "update", "Observation", row.id, row.patient_id, purpose="release to patient")
        db.commit()
    return KINDS["observations"].schema_out.model_validate(row)


@router.get("/records/{kind}/{entry_id}/history")
def entry_history(kind: str, entry_id: str, db: Session = Depends(get_db),
                  user: CurrentUser = Depends(current_user)):
    k = _kind(kind)
    row = db.get(k.model, entry_id)
    if row is None:
        raise SSBNError(404, "record_not_found")
    ensure_clinical_read(db, user, load_patient(db, row.patient_id))
    audit.log(db, user, "read", k.resource_type, row.id, row.patient_id, purpose="history")
    db.commit()
    return [{"version": h.version, "changed_by": h.changed_by, "changed_at": h.changed_at, "snapshot": h.snapshot}
            for h in audit.history(db, k.resource_type, entry_id)]
