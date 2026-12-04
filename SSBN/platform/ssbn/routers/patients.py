"""National Identity & Registration: one registration per person, a lifelong
health number, and the searchable registry behind the clinical record."""
from __future__ import annotations

from datetime import date

from fastapi import APIRouter, Depends, Query
from sqlalchemy import select
from sqlalchemy.orm import Session

from .. import audit, health_id
from ..config import get_settings
from ..db import get_db
from ..i18n import SSBNError
from ..integrations import civil_registry
from ..models import Guardianship, Person, utcnow
from ..schemas import PatientOut, PatientPatch, RegistrationIn, VerifyIn
from ..security import CurrentUser, require
from ..text import normalize_name

router = APIRouter(tags=["identity & registration"])

ADULT_AGE = 18


def load_patient(db: Session, person_id: str) -> Person:
    p = db.get(Person, person_id)
    if p is None:
        raise SSBNError(404, "patient_not_found")
    return p


def age_on(birth: date, today: date | None = None) -> int:
    t = today or date.today()
    return t.year - birth.year - ((t.month, t.day) < (birth.month, birth.day))


def eighteenth_birthday(birth: date) -> date:
    try:
        return birth.replace(year=birth.year + ADULT_AGE)
    except ValueError:  # 29 February
        return birth.replace(year=birth.year + ADULT_AGE, day=28)


def by_health_id(db: Session, value: str) -> Person | None:
    if not health_id.is_valid(value):
        raise SSBNError(422, "invalid_health_id")
    return db.scalar(select(Person).where(Person.health_id == health_id.format_nhn(health_id.normalize(value))))


def _verify_civil_id(civil_id: str, name_ar: str, birth: date | None) -> str:
    result = civil_registry().verify(civil_id, name_ar, birth)
    if not result.verified:
        raise SSBNError(422, "civil_id_not_verified", reason=result.reason)
    return result.reference


def _check_unique_civil_id(db: Session, civil_id: str) -> None:
    existing = db.scalar(select(Person).where(Person.civil_id == civil_id))
    if existing:
        raise SSBNError(409, "already_registered", health_id=existing.health_id)


def _find_duplicates(db: Session, name_key: str, birth_date: date | None, sex: str) -> list[Person]:
    if birth_date is None:
        return []
    return list(db.scalars(select(Person).where(
        Person.name_key == name_key, Person.birth_date == birth_date,
        Person.sex == sex, Person.status == "active",
    ).limit(5)))


@router.post("/registration/persons", response_model=PatientOut, status_code=201)
def register_person(
    body: RegistrationIn,
    force: bool = Query(False, description="Register even if a possible duplicate exists (logged)."),
    db: Session = Depends(get_db),
    user: CurrentUser = Depends(require("person.register")),
):
    if body.client_ref:
        existing = db.scalar(select(Person).where(Person.client_ref == body.client_ref))
        if existing:
            return existing

    if body.channel == "consulate" and body.country_of_residence.upper() == "IQ":
        raise SSBNError(422, "registration_incomplete", field="country_of_residence")

    guardian: Person | None = None
    level, ref, authority = "verified", None, None
    if body.identity_basis == "civil_id":
        if not body.civil_id:
            raise SSBNError(422, "registration_incomplete", field="civil_id")
        _check_unique_civil_id(db, body.civil_id)
        ref = _verify_civil_id(body.civil_id, body.name_ar, body.birth_date)
        authority = "civil_registry"
    elif body.identity_basis == "guardian":
        if not (body.guardian_health_id and body.relationship and body.birth_date):
            raise SSBNError(422, "registration_incomplete", field="guardian_health_id, relationship, birth_date")
        guardian = by_health_id(db, body.guardian_health_id)
        if (guardian is None or guardian.verification_level != "verified" or guardian.birth_date is None
                or age_on(guardian.birth_date) < ADULT_AGE):
            raise SSBNError(422, "guardian_invalid")
        minor = age_on(body.birth_date) < ADULT_AGE
        if not minor and (body.relationship != "legal_guardian" or not body.legal_basis):
            # An adult can only be registered by a court-appointed guardian.
            raise SSBNError(422, "registration_incomplete", field="legal_basis")
        if body.civil_id:  # children may already hold a civil ID
            _check_unique_civil_id(db, body.civil_id)
            ref = _verify_civil_id(body.civil_id, body.name_ar, body.birth_date)
        authority = f"guardian:{guardian.health_id}"
    else:  # alternative
        if not (body.case_reference and body.verifying_authority):
            raise SSBNError(422, "registration_incomplete", field="case_reference, verifying_authority")
        level, ref, authority = "provisional", body.case_reference, body.verifying_authority

    name_key = normalize_name(body.name_ar)
    dups = _find_duplicates(db, name_key, body.birth_date, body.sex)
    if dups and not force:
        raise SSBNError(409, "possible_duplicate",
                        candidates=[{"id": d.id, "health_id": d.health_id} for d in dups])

    synthetic = not get_settings().is_production
    hid = health_id.generate(synthetic=synthetic)
    while db.scalar(select(Person.id).where(Person.health_id == hid)):
        hid = health_id.generate(synthetic=synthetic)

    demo = body.model_dump(include=(set(PatientPatch.model_fields) - {"version"}) | {"country_of_residence"})
    p = Person(**demo, health_id=hid, civil_id=body.civil_id, name_key=name_key,
               identity_basis=body.identity_basis, registration_channel=body.channel,
               verification_level=level, verification_ref=ref, verifying_authority=authority,
               assisted_reason=body.assisted_reason, client_ref=body.client_ref,
               is_synthetic=synthetic, created_by=user.id, updated_by=user.id)
    db.add(p)
    db.flush()
    if guardian is not None:
        minor = age_on(body.birth_date) < ADULT_AGE
        db.add(Guardianship(ward_id=p.id, guardian_id=guardian.id, relationship=body.relationship,
                            legal_basis=body.legal_basis,
                            valid_until=eighteenth_birthday(body.birth_date) if minor else None,
                            created_by=user.id))
    audit.record_version(db, p, "Patient", user)
    audit.log(db, user, "create", "Patient", p.id, p.id, purpose=f"registration:{body.identity_basis}",
              detail={"channel": body.channel, "forced_despite_duplicates": [d.id for d in dups]} if dups
              else {"channel": body.channel})
    db.commit()
    return p


@router.post("/persons/{person_id}/verify", response_model=PatientOut)
def verify_identity(person_id: str, body: VerifyIn, db: Session = Depends(get_db),
                    user: CurrentUser = Depends(require("person.register"))):
    """Upgrade a provisional registration (no documents) once the person
    obtains a civil ID. The health number and record stay the same."""
    p = load_patient(db, person_id)
    _check_unique_civil_id(db, body.civil_id)
    p.verification_ref = _verify_civil_id(body.civil_id, p.name_ar, p.birth_date)
    p.civil_id, p.verification_level, p.verifying_authority = body.civil_id, "verified", "civil_registry"
    p.version += 1
    p.updated_by, p.updated_at = user.id, utcnow()
    db.flush()
    audit.record_version(db, p, "Patient", user)
    audit.log(db, user, "update", "Patient", p.id, p.id, purpose="identity verification")
    db.commit()
    return p


@router.get("/patients", response_model=list[PatientOut], tags=["patients"])
def search_patients(
    health_id_q: str | None = Query(None, alias="health_id"),
    name: str | None = None,
    birth_date: date | None = None,
    db: Session = Depends(get_db),
    user: CurrentUser = Depends(require("patient.demographics")),
):
    stmt = select(Person).where(Person.status != "merged")
    if health_id_q:
        if not health_id.is_valid(health_id_q):
            raise SSBNError(422, "invalid_health_id")
        stmt = stmt.where(Person.health_id == health_id.format_nhn(health_id.normalize(health_id_q)))
    elif name:
        # Name search needs a second identifier, so the registry cannot be
        # browsed by name alone.
        if birth_date is None:
            raise SSBNError(422, "invalid_search")
        stmt = stmt.where(Person.name_key.contains(normalize_name(name), autoescape=True),
                          Person.birth_date == birth_date)
    else:
        raise SSBNError(422, "invalid_search")
    rows = list(db.scalars(stmt.limit(20)))
    audit.log(db, user, "search", "Patient", detail={
        "by": "health_id" if health_id_q else "name+birth_date", "results": len(rows)})
    db.commit()
    return rows


@router.get("/patients/{patient_id}", response_model=PatientOut, tags=["patients"])
def get_patient(patient_id: str, db: Session = Depends(get_db),
                user: CurrentUser = Depends(require("patient.demographics"))):
    p = load_patient(db, patient_id)
    audit.log(db, user, "read", "Patient", p.id, p.id, purpose="demographics")
    db.commit()
    return p


@router.patch("/patients/{patient_id}", response_model=PatientOut, tags=["patients"])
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
