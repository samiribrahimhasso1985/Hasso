"""Authentication, roles and record-level access.

Production: tokens come from the national OpenID Connect provider (blueprint
§4) with multi-factor authentication. Development: /auth/dev-token issues a
locally signed token for a synthetic practitioner. Both carry the same claims:
sub (practitioner id), role, facility.

Access to a patient's clinical record needs two things:
  1. a role that may read clinical data (doctor, nurse), and
  2. a care relationship: the patient's primary facility is the user's
     facility, the user's facility has an encounter with the patient, or the
     user has an unexpired, logged break-glass grant.
System administrators and auditors have no clinical read access: the
operating organisation does not get unrestricted access to records (§2).
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timedelta, timezone

import jwt
from fastapi import Depends, Header
from sqlalchemy import or_, select
from sqlalchemy.orm import Session

from .config import get_settings
from .db import get_db
from .i18n import SSBNError
from .models import CareRelationship, Patient, Practitioner

ROLES = ("registrar", "doctor", "nurse", "lab_tech", "pharmacist", "auditor", "admin")

PERMISSIONS: dict[str, set[str]] = {
    "patient.create": {"registrar", "doctor", "nurse"},
    "patient.update": {"registrar", "doctor", "nurse"},
    "patient.demographics": {"registrar", "doctor", "nurse", "lab_tech", "pharmacist"},
    "record.read": {"doctor", "nurse"},
    "break_glass": {"doctor"},
    "audit.read": {"auditor"},
    "facility.manage": {"admin"},
}

# Who may write which kind of clinical entry.
WRITE_ROLES: dict[str, set[str]] = {
    "encounters": {"doctor", "nurse"},
    "conditions": {"doctor"},
    "allergies": {"doctor", "nurse", "pharmacist"},
    "medications": {"doctor"},
    "immunizations": {"doctor", "nurse"},
    "observations": {"doctor", "nurse", "lab_tech"},
}

# Observation categories each role may record.
OBSERVATION_CATEGORIES: dict[str, set[str]] = {
    "doctor": {"laboratory", "vital-signs", "imaging"},
    "nurse": {"vital-signs"},
    "lab_tech": {"laboratory"},
}

BREAK_GLASS_HOURS = 4


@dataclass(frozen=True)
class CurrentUser:
    id: str
    role: str
    facility_id: str | None

    def can(self, permission: str) -> bool:
        return self.role in PERMISSIONS.get(permission, set())


def issue_token(p: Practitioner) -> str:
    s = get_settings()
    now = datetime.now(timezone.utc)
    claims = {
        "sub": p.id,
        "role": p.role,
        "facility": p.facility_id,
        "iss": s.jwt_issuer,
        "iat": now,
        "exp": now + timedelta(minutes=s.token_ttl_minutes),
    }
    return jwt.encode(claims, s.jwt_secret, algorithm="HS256")


def current_user(
    authorization: str | None = Header(default=None),
    db: Session = Depends(get_db),
) -> CurrentUser:
    if not authorization or not authorization.lower().startswith("bearer "):
        raise SSBNError(401, "not_authenticated")
    s = get_settings()
    try:
        claims = jwt.decode(authorization[7:], s.jwt_secret, algorithms=["HS256"], issuer=s.jwt_issuer)
    except jwt.PyJWTError:
        raise SSBNError(401, "not_authenticated")
    p = db.get(Practitioner, claims.get("sub"))
    if p is None or not p.active or p.role != claims.get("role"):
        raise SSBNError(401, "not_authenticated")
    return CurrentUser(id=p.id, role=p.role, facility_id=p.facility_id)


def require(permission: str):
    def dep(user: CurrentUser = Depends(current_user)) -> CurrentUser:
        if not user.can(permission):
            raise SSBNError(403, "forbidden")
        return user
    return dep


def has_care_relationship(db: Session, user: CurrentUser, patient: Patient) -> bool:
    if user.facility_id and patient.primary_facility_id == user.facility_id:
        return True
    now = datetime.now(timezone.utc)
    who = [CareRelationship.practitioner_id == user.id]
    if user.facility_id:
        who.append(CareRelationship.facility_id == user.facility_id)
    stmt = select(CareRelationship.id).where(
        CareRelationship.patient_id == patient.id,
        or_(*who),
        or_(CareRelationship.expires_at.is_(None), CareRelationship.expires_at > now),
    ).limit(1)
    return db.execute(stmt).first() is not None


def grant_facility_care(db: Session, patient_id: str, facility_id: str | None) -> None:
    if not facility_id:
        return
    exists = db.execute(select(CareRelationship.id).where(
        CareRelationship.patient_id == patient_id,
        CareRelationship.facility_id == facility_id,
        CareRelationship.reason == "encounter",
    )).first()
    if not exists:
        db.add(CareRelationship(patient_id=patient_id, facility_id=facility_id, reason="encounter"))
