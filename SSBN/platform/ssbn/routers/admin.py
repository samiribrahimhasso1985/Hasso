"""Accounts and portals: sign-in, portal switching, professional roles granted
by the Ministry of Health, insurance cards, and facility administration."""
from __future__ import annotations

from fastapi import APIRouter, Depends
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.orm import Session

from .. import audit
from ..config import get_settings
from ..db import get_db
from ..i18n import SSBNError
from ..integrations import insurance_issuer
from ..models import CredentialDocument, Facility, Guardianship, InsuranceEnrollment, Person, RoleAssignment, utcnow
from ..schemas import FacilityIn, FacilityOut, InsuranceOut, RevokeIn, RoleGrantIn, RoleOut, SwitchIn
from ..security import (
    FACILITY_ROLES, CurrentUser, assignment_is_active, current_user, guardian_of, issue_token, require,
)
from .patients import by_health_id, load_patient

router = APIRouter(tags=["accounts & portals"])


# ------------------------------------------------------------------ facilities --

@router.get("/facilities", response_model=list[FacilityOut], tags=["administration"])
def list_facilities(db: Session = Depends(get_db), _: CurrentUser = Depends(current_user)):
    return list(db.scalars(select(Facility).order_by(Facility.governorate, Facility.code)))


@router.post("/facilities", response_model=FacilityOut, status_code=201, tags=["administration"])
def create_facility(body: FacilityIn, db: Session = Depends(get_db),
                    user: CurrentUser = Depends(require("facility.manage"))):
    f = Facility(**body.model_dump(), is_synthetic=not get_settings().is_production)
    db.add(f)
    db.flush()
    audit.log(db, user, "create", "Organization", f.id)
    db.commit()
    return f


# ---------------------------------------------------------------------- sign-in --

def _portals(db: Session, person: Person) -> list[dict]:
    rows = db.scalars(select(RoleAssignment).where(RoleAssignment.person_id == person.id))
    facilities = {f.id: f for f in db.scalars(select(Facility))}
    out = []
    for a in rows:
        f = facilities.get(a.facility_id)
        out.append({"assignment_id": a.id, "role": a.role, "specialty": a.specialty,
                    "facility_id": a.facility_id, "facility_name": f.name_ar if f else None,
                    "department": a.department, "status": a.state, "usable": assignment_is_active(a)})
    return out


class DevTokenIn(BaseModel):
    health_id: str


@router.post("/auth/dev-token", tags=["auth"])
def dev_token(body: DevTokenIn, db: Session = Depends(get_db)):
    """Development only: sign in as a synthetic person, into the citizen
    portal. Use /auth/switch to open a professional portal. In production
    identity comes from the national OpenID Connect provider and this route
    refuses every request."""
    if get_settings().is_production:
        raise SSBNError(403, "not_allowed_in_production")
    p = by_health_id(db, body.health_id)
    if p is None or not p.is_synthetic or p.status != "active":
        raise SSBNError(401, "not_authenticated")
    return {"access_token": issue_token(p), "token_type": "bearer", "portal": "citizen",
            "portals": _portals(db, p)}


@router.get("/auth/dev-directory", tags=["auth"])
def dev_directory(db: Session = Depends(get_db)):
    """Development only: synthetic staff to sign in as."""
    if get_settings().is_production:
        raise SSBNError(403, "not_allowed_in_production")
    rows = db.execute(select(Person, RoleAssignment, Facility)
                      .join(RoleAssignment, RoleAssignment.person_id == Person.id)
                      .outerjoin(Facility, Facility.id == RoleAssignment.facility_id)
                      .where(Person.is_synthetic.is_(True), RoleAssignment.status == "active")
                      .order_by(Facility.code, RoleAssignment.role))
    return [{"health_id": p.health_id, "name": p.name_ar, "role": a.role, "specialty": a.specialty,
             "facility_code": f.code if f else None, "authority": a.authority, "assignment_id": a.id}
            for p, a, f in rows if assignment_is_active(a)]


@router.post("/auth/switch", tags=["auth"])
def switch_portal(body: SwitchIn, db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    """Open another portal of the same account. The new token carries only
    the chosen role's permissions."""
    person = db.get(Person, user.id)
    a = None
    if body.assignment_id is not None:
        a = db.get(RoleAssignment, body.assignment_id)
        if a is None or a.person_id != person.id or not assignment_is_active(a):
            raise SSBNError(403, "invalid_portal")
    return {"access_token": issue_token(person, a), "token_type": "bearer",
            "portal": a.role if a else "citizen", "assignment_id": a.id if a else None}


@router.get("/me", tags=["auth"])
def me(db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    p = db.get(Person, user.id)
    wards = db.execute(select(Person, Guardianship).join(Guardianship, Guardianship.ward_id == Person.id)
                       .where(Guardianship.guardian_id == p.id, Guardianship.status == "active"))
    return {
        "person_id": p.id, "health_id": p.health_id, "name_ar": p.name_ar,
        "verification_level": p.verification_level,
        "active_portal": {"role": user.role, "assignment_id": user.assignment_id, "facility_id": user.facility_id},
        "portals": [{"role": "citizen", "assignment_id": None, "usable": True}] + _portals(db, p),
        "wards": [{"person_id": w.id, "health_id": w.health_id, "name_ar": w.name_ar,
                   "relationship": g.relationship, "valid_until": g.valid_until}
                  for w, g in wards if guardian_of(db, p.id, w.id)],
    }


# ------------------------------------------------------- professional roles --

@router.get("/persons/{person_id}/roles", response_model=list[RoleOut])
def list_roles(person_id: str, db: Session = Depends(get_db),
               user: CurrentUser = Depends(require("role.grant"))):
    load_patient(db, person_id)
    return list(db.scalars(select(RoleAssignment).where(RoleAssignment.person_id == person_id)))


@router.post("/persons/{person_id}/roles", response_model=RoleOut, status_code=201)
def grant_role(person_id: str, body: RoleGrantIn, db: Session = Depends(get_db),
               user: CurrentUser = Depends(require("role.grant"))):
    """A Ministry of Health officer opens a professional role application.
    The role starts as "pending" and works only after its documents are
    verified, a second officer approves it and it is activated (see
    credentialing.py). Registrar, auditor and admin roles of the national
    level are not granted here; they follow the national governance procedure."""
    if person_id == user.id:
        raise SSBNError(403, "cannot_grant_self")
    p = load_patient(db, person_id)
    if p.verification_level != "verified":
        raise SSBNError(422, "verification_required")
    if body.role in FACILITY_ROLES and not body.facility_id:
        raise SSBNError(422, "registration_incomplete", field="facility_id")
    if body.role in ("doctor", "nurse", "pharmacist") and not body.license_number:
        raise SSBNError(422, "registration_incomplete", field="license_number")
    if body.facility_id:
        f = db.get(Facility, body.facility_id)
        if f is None:
            raise SSBNError(404, "record_not_found", field="facility_id")
        # Federal MoH grants for federal facilities, the Kurdistan Region MoH
        # for its own; private facilities follow the ministry of their region.
        region = "krg_moh" if f.governorate in KRG_GOVERNORATES else "federal_moh"
        expected = f.authority if f.authority != "private" else region
        if expected != user.authority:
            raise SSBNError(403, "authority_mismatch")
    dup = db.scalar(select(RoleAssignment.id).where(
        RoleAssignment.person_id == p.id, RoleAssignment.role == body.role,
        RoleAssignment.facility_id == body.facility_id, RoleAssignment.status != "revoked"))
    if dup:
        raise SSBNError(409, "role_exists")
    a = RoleAssignment(**body.model_dump(exclude={"documents"}), person_id=p.id, authority=user.authority,
                       status="pending", requested_by=user.id, is_synthetic=p.is_synthetic)
    db.add(a)
    db.flush()
    for d in body.documents:
        db.add(CredentialDocument(**d.model_dump(), assignment_id=a.id, submitted_by=user.id,
                                  is_synthetic=p.is_synthetic))
    audit.log(db, user, "create", "PractitionerRole", a.id, p.id,
              detail={"role": a.role, "specialty": a.specialty, "facility_id": a.facility_id,
                      "evidence_ref": a.evidence_ref})
    db.commit()
    return a


@router.post("/roles/{assignment_id}/revoke", response_model=RoleOut)
def revoke_role(assignment_id: str, body: RevokeIn, db: Session = Depends(get_db),
                user: CurrentUser = Depends(require("role.grant"))):
    a = db.get(RoleAssignment, assignment_id)
    if a is None:
        raise SSBNError(404, "record_not_found")
    if a.authority != user.authority:
        raise SSBNError(403, "authority_mismatch")
    if a.status == "revoked":
        raise SSBNError(409, "invalid_transition")
    if body.status == "suspended" and a.status != "active":
        raise SSBNError(409, "invalid_transition")
    a.status, a.revoked_reason = body.status, body.reason
    audit.log(db, user, "update", "PractitionerRole", a.id, a.person_id,
              purpose=body.status, detail={"reason": body.reason})
    db.commit()
    return a


KRG_GOVERNORATES = {"Erbil", "Sulaymaniyah", "Duhok", "Halabja"}


# ------------------------------------------------------------------ insurance --

@router.post("/persons/{person_id}/insurance", response_model=InsuranceOut, status_code=201)
def issue_insurance_card(person_id: str, db: Session = Depends(get_db),
                         user: CurrentUser = Depends(require("insurance.issue"))):
    """Issue the SSBN national health-insurance card after identity
    verification. Coverage is not decided here."""
    p = load_patient(db, person_id)
    if p.verification_level != "verified":
        raise SSBNError(422, "verification_required")
    if db.scalar(select(InsuranceEnrollment.id).where(InsuranceEnrollment.person_id == p.id)):
        raise SSBNError(409, "already_enrolled")
    issuer = insurance_issuer()
    card = issuer.new_card_number()
    while db.scalar(select(InsuranceEnrollment.id).where(InsuranceEnrollment.card_number == card)):
        card = issuer.new_card_number()
    e = InsuranceEnrollment(person_id=p.id, card_number=card, issuer=issuer.name, issued_by=user.id,
                            issued_at=utcnow(), is_synthetic=p.is_synthetic)
    db.add(e)
    audit.log(db, user, "create", "Coverage", None, p.id)
    db.commit()
    return e
