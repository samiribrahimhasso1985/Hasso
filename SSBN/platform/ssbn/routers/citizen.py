"""Citizen portal: a person's own record and the records of children or
wards in their care. Laboratory results appear only after the responsible
clinician has released them."""
from __future__ import annotations

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.orm import Session

from .. import audit
from ..clinical import KINDS
from ..db import get_db
from ..i18n import SSBNError
from ..models import AuditEvent, Facility, InsuranceEnrollment, Person
from ..schemas import InsuranceOut, PatientOut
from ..security import CurrentUser, current_user, guardian_of
from .patients import load_patient

router = APIRouter(prefix="/me", tags=["citizen portal"])


def _citizen(user: CurrentUser) -> CurrentUser:
    if not user.is_citizen:
        # Professional portals act on patients through the clinical routes;
        # personal records are opened from the citizen portal only.
        raise SSBNError(403, "invalid_portal")
    return user


def _record_for_citizen(db: Session, person: Person) -> dict:
    out = {"patient": PatientOut.model_validate(person)}
    for name, k in KINDS.items():
        stmt = select(k.model).where(k.model.patient_id == person.id, k.model.status != "entered-in-error")
        if name == "observations":
            stmt = stmt.where(k.model.released_at.is_not(None))
        rows = db.scalars(stmt.order_by(getattr(k.model, k.order_by).desc()))
        out[name] = [k.schema_out.model_validate(r) for r in rows]
    return out


@router.get("/record")
def my_record(db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    _citizen(user)
    p = load_patient(db, user.id)
    out = _record_for_citizen(db, p)
    audit.log(db, user, "read", "Patient", p.id, p.id, purpose="own record")
    db.commit()
    return out


@router.get("/wards/{ward_id}/record")
def ward_record(ward_id: str, db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    _citizen(user)
    if not guardian_of(db, user.id, ward_id):
        raise SSBNError(403, "forbidden")
    w = load_patient(db, ward_id)
    out = _record_for_citizen(db, w)
    audit.log(db, user, "read", "Patient", w.id, w.id, purpose="guardian access")
    db.commit()
    return out


@router.get("/access-log")
def my_access_log(db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    """Who opened or changed my file: role, facility and time."""
    _citizen(user)
    facilities = {f.id: f.name_ar for f in db.scalars(select(Facility))}
    rows = db.scalars(select(AuditEvent).where(AuditEvent.patient_id == user.id, AuditEvent.actor_id != user.id)
                      .order_by(AuditEvent.at.desc()).limit(200))
    return [{"at": r.at, "role": r.actor_role, "facility": facilities.get(r.facility_id),
             "action": r.action, "purpose": r.purpose} for r in rows]


@router.get("/insurance", response_model=InsuranceOut | None)
def my_insurance(db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    _citizen(user)
    return db.scalar(select(InsuranceEnrollment).where(InsuranceEnrollment.person_id == user.id))
