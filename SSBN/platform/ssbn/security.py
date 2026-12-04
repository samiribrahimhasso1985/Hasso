"""Authentication, roles and record-level access.

One person, one account. A signed-in person acts through exactly one portal
at a time:
  * the citizen portal (no role assignment): their own record and the
    records of children or wards in their care;
  * one professional portal (a RoleAssignment): the permissions of that role,
    specialty and facility only.
Switching portals issues a new token. Permissions of different roles are
never combined, so a doctor who is also a first-aid trainer does not gain
anything by opening the trainer portal, and vice versa.

Production: identity comes from the national OpenID Connect provider with
multi-factor authentication for staff. Development: /auth/dev-token signs a
token for a synthetic person.

Clinical read access also needs a care relationship (see has_care_relationship).
System administrators, auditors and registrars have no clinical read access:
the operating organisation does not get unrestricted access to records (§2).
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone

import jwt
from fastapi import Depends, Header
from sqlalchemy import or_, select
from sqlalchemy.orm import Session

from .config import get_settings
from .db import get_db
from .i18n import SSBNError
from .models import CareRelationship, Facility, Guardianship, Person, RoleAssignment

CITIZEN = "citizen"

# Professional roles. moh_registrar is the Ministry of Health officer who
# verifies qualifications and grants every other professional role.
ROLES = ("registrar", "doctor", "nurse", "lab_tech", "pharmacist", "trainer",
         "auditor", "admin", "moh_registrar", "planner", "safety_officer")

# Professional roles that may report a patient-safety incident.
INCIDENT_REPORTERS = {"registrar", "doctor", "nurse", "lab_tech", "pharmacist"}

PERMISSIONS: dict[str, set[str]] = {
    "person.register": {"registrar", "doctor", "nurse", "moh_registrar"},
    "patient.update": {"registrar", "doctor", "nurse"},
    "patient.demographics": {"registrar", "doctor", "nurse", "lab_tech", "pharmacist", "moh_registrar"},
    "record.read": {"doctor", "nurse"},
    "result.release": {"doctor"},
    "break_glass": {"doctor"},
    "audit.read": {"auditor"},
    "facility.manage": {"admin"},
    "role.grant": {"moh_registrar"},
    "insurance.issue": {"moh_registrar"},
    # National Command Center: aggregated figures only, never patient identities.
    "analytics.national": {"planner"},
    "incident.review": {"safety_officer"},
    # Healthcare directory: hiding a rating comment that breaks the rules,
    # verifying an official workplace address.
    "directory.moderate": {"admin"},
    "location.verify": {"moh_registrar"},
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

# Roles that are tied to a health facility.
FACILITY_ROLES = {"registrar", "doctor", "nurse", "lab_tech", "pharmacist"}

BREAK_GLASS_HOURS = 4


@dataclass(frozen=True)
class CurrentUser:
    id: str                       # person id
    role: str                     # "citizen" or the active assignment's role
    facility_id: str | None
    assignment_id: str | None = None
    authority: str | None = None  # federal_moh | krg_moh for professional roles

    def can(self, permission: str) -> bool:
        return self.role in PERMISSIONS.get(permission, set())

    @property
    def is_citizen(self) -> bool:
        return self.role == CITIZEN


def issue_token(person: Person, assignment: RoleAssignment | None = None) -> str:
    s = get_settings()
    now = datetime.now(timezone.utc)
    claims = {
        "sub": person.id,
        "ra": assignment.id if assignment else None,
        "iss": s.jwt_issuer,
        "iat": now,
        "exp": now + timedelta(minutes=s.token_ttl_minutes),
    }
    return jwt.encode(claims, s.jwt_secret, algorithm="HS256")


def assignment_is_active(a: RoleAssignment) -> bool:
    return a.status == "active" and (a.valid_until is None or a.valid_until >= date.today())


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
    person = db.get(Person, claims.get("sub"))
    if person is None or person.status != "active":
        raise SSBNError(401, "not_authenticated")
    ra_id = claims.get("ra")
    if ra_id is None:
        return CurrentUser(id=person.id, role=CITIZEN, facility_id=None)
    a = db.get(RoleAssignment, ra_id)
    # A suspended or revoked role stops working at once, even with a token
    # issued before the change.
    if a is None or a.person_id != person.id or not assignment_is_active(a):
        raise SSBNError(401, "role_inactive")
    return CurrentUser(id=person.id, role=a.role, facility_id=a.facility_id,
                       assignment_id=a.id, authority=a.authority)


def require(permission: str):
    def dep(user: CurrentUser = Depends(current_user)) -> CurrentUser:
        if not user.can(permission):
            raise SSBNError(403, "forbidden")
        return user
    return dep


def facility_authority(db: Session, facility_id: str | None) -> str | None:
    if facility_id is None:
        return None
    f = db.get(Facility, facility_id)
    return f.authority if f else None


def has_care_relationship(db: Session, user: CurrentUser, patient: Person) -> bool:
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


def guardian_of(db: Session, guardian_id: str, ward_id: str) -> bool:
    today = date.today()
    g = db.scalar(select(Guardianship).where(
        Guardianship.guardian_id == guardian_id, Guardianship.ward_id == ward_id,
        Guardianship.status == "active",
        or_(Guardianship.valid_until.is_(None), Guardianship.valid_until >= today),
    ))
    return g is not None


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
