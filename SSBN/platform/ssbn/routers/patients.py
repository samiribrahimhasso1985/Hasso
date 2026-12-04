from __future__ import annotations

from datetime import date

from fastapi import APIRouter, Depends, Query
from sqlalchemy import select
from sqlalchemy.orm import Session

from .. import audit, health_id
from ..config import get_settings
from ..db import get_db
from ..i18n import SSBNError
from ..models import Patient, utcnow
from ..schemas import PatientIn, PatientOut, PatientPatch
from ..security import CurrentUser, require
from ..text import normalize_name

router = APIRouter(prefix="/patients", tags=["patients"])


def load_patient(db: Session, patient_id: str) -> Patient:
    p = db.get(Patient, patient_id)
    if p is None:
        raise SSBNError(404, "patient_not_found")
    return p


def _find_duplicates(db: Session, name_key: str, birth_date: date | None, sex: str) -> list[Patient]:
    if birth_date is None:
        return []
    return list(db.scalars(select(Patient).where(
        Patient.name_key == name_key, Patient.birth_date == birth_date,
        Patient.sex == sex, Patient.status == "active",
    ).limit(5)))


@router.post("", response_model=PatientOut, status_code=201)
def create_patient(
    body: PatientIn,
    force: bool = Query(False, description="Create even if a possible duplicate exists (logged)."),
    db: Session = Depends(get_db),
    user: CurrentUser = Depends(require("patient.create")),
):
    if body.client_ref:
        existing = db.scalar(select(Patient).where(Patient.client_ref == body.client_ref))
        if existing:
            return existing

    name_key = normalize_name(body.name_ar)
    dups = _find_duplicates(db, name_key, body.birth_date, body.sex)
    if dups and not force:
        raise SSBNError(409, "possible_duplicate",
                        candidates=[{"id": d.id, "health_id": d.health_id} for d in dups])

    synthetic = not get_settings().is_production
    hid = health_id.generate(synthetic=synthetic)
    while db.scalar(select(Patient.id).where(Patient.health_id == hid)):
        hid = health_id.generate(synthetic=synthetic)

    p = Patient(**body.model_dump(), health_id=hid, name_key=name_key, is_synthetic=synthetic,
                created_by=user.id, updated_by=user.id)
    db.add(p)
    db.flush()
    audit.record_version(db, p, "Patient", user)
    audit.log(db, user, "create", "Patient", p.id, p.id,
              detail={"forced_despite_duplicates": [d.id for d in dups]} if dups else None)
    db.commit()
    return p


@router.get("", response_model=list[PatientOut])
def search_patients(
    health_id_q: str | None = Query(None, alias="health_id"),
    name: str | None = None,
    birth_date: date | None = None,
    db: Session = Depends(get_db),
    user: CurrentUser = Depends(require("patient.demographics")),
):
    stmt = select(Patient).where(Patient.status != "merged")
    if health_id_q:
        if not health_id.is_valid(health_id_q):
            raise SSBNError(422, "invalid_health_id")
        stmt = stmt.where(Patient.health_id == health_id.format_nhn(health_id.normalize(health_id_q)))
    elif name:
        # Name search needs a second identifier, so the registry cannot be
        # browsed by name alone.
        if birth_date is None:
            raise SSBNError(422, "invalid_search")
        stmt = stmt.where(Patient.name_key.contains(normalize_name(name), autoescape=True),
                          Patient.birth_date == birth_date)
    else:
        raise SSBNError(422, "invalid_search")
    rows = list(db.scalars(stmt.limit(20)))
    audit.log(db, user, "search", "Patient", detail={
        "by": "health_id" if health_id_q else "name+birth_date", "results": len(rows)})
    db.commit()
    return rows


@router.get("/{patient_id}", response_model=PatientOut)
def get_patient(patient_id: str, db: Session = Depends(get_db),
                user: CurrentUser = Depends(require("patient.demographics"))):
    p = load_patient(db, patient_id)
    audit.log(db, user, "read", "Patient", p.id, p.id, purpose="demographics")
    db.commit()
    return p


@router.patch("/{patient_id}", response_model=PatientOut)
def update_patient(patient_id: str, body: PatientPatch, db: Session = Depends(get_db),
                   user: CurrentUser = Depends(require("patient.update"))):
    p = load_patient(db, patient_id)
    if body.version != p.version:
        raise SSBNError(409, "version_conflict", current_version=p.version)
    changes = body.model_dump(exclude_unset=True, exclude={"version"})
    for k, v in changes.items():
        setattr(p, k, v)
    if "name_ar" in changes:
        p.name_key = normalize_name(p.name_ar)
    p.version += 1
    p.updated_by = user.id
    p.updated_at = utcnow()
    db.flush()
    audit.record_version(db, p, "Patient", user)
    audit.log(db, user, "update", "Patient", p.id, p.id, detail={"fields": sorted(changes)})
    db.commit()
    return p
