"""Professional credentialing workflow (Ministry of Health officers only).
The rules are in ssbn/credentialing.py."""
from __future__ import annotations

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.orm import Session

from .. import audit, credentialing
from ..db import get_db
from ..i18n import SSBNError
from ..integrations import credential_registry
from ..models import CredentialDocument, Facility, Person, RoleAssignment, utcnow
from ..schemas import DocumentIn, DocumentOut, RejectDocumentIn, RoleOut, VerifyDocumentIn
from ..security import CurrentUser, require

router = APIRouter(tags=["professional credentialing"])
officer = require("role.grant")


def _application(db: Session, assignment_id: str, user: CurrentUser) -> RoleAssignment:
    a = db.get(RoleAssignment, assignment_id)
    if a is None:
        raise SSBNError(404, "record_not_found")
    if a.authority != user.authority:
        raise SSBNError(403, "authority_mismatch")
    if a.person_id == user.id:
        # No one moves their own application forward, at any step.
        raise SSBNError(403, "cannot_grant_self")
    return a


def _detail(db: Session, a: RoleAssignment) -> dict:
    p = db.get(Person, a.person_id)
    f = db.get(Facility, a.facility_id) if a.facility_id else None
    return {"assignment": RoleOut.model_validate(a),
            "person": {"id": p.id, "health_id": p.health_id, "name_ar": p.name_ar,
                       "verification_level": p.verification_level},
            "facility": {"id": f.id, "code": f.code, "name_ar": f.name_ar} if f else None,
            "documents": [DocumentOut.model_validate(d) for d in credentialing.documents(db, a.id)],
            "check": credentialing.check(db, a)}


@router.get("/credentialing/queue")
def queue(status: str | None = None, db: Session = Depends(get_db), user: CurrentUser = Depends(officer)):
    """Applications and roles of this officer's ministry, newest first."""
    stmt = select(RoleAssignment).where(RoleAssignment.authority == user.authority,
                                        RoleAssignment.requested_by.is_not(None))
    if status and status != "expired":
        stmt = stmt.where(RoleAssignment.status == status)
    rows = list(db.scalars(stmt.order_by(RoleAssignment.granted_at.desc()).limit(300)))
    if status == "expired":
        rows = [a for a in rows if a.state == "expired"]
    people = {p.id: p for p in db.scalars(select(Person).where(Person.id.in_({a.person_id for a in rows})))}
    return [{"id": a.id, "role": a.role, "specialty": a.specialty, "state": a.state,
             "name_ar": people[a.person_id].name_ar, "health_id": people[a.person_id].health_id,
             "facility_id": a.facility_id, "opened_at": a.granted_at} for a in rows]


@router.get("/roles/{assignment_id}/credentials")
def credentials(assignment_id: str, db: Session = Depends(get_db), user: CurrentUser = Depends(officer)):
    a = db.get(RoleAssignment, assignment_id)
    if a is None:
        raise SSBNError(404, "record_not_found")
    if a.authority != user.authority:
        raise SSBNError(403, "authority_mismatch")
    return _detail(db, a)


@router.post("/roles/{assignment_id}/documents", response_model=DocumentOut, status_code=201)
def add_document(assignment_id: str, body: DocumentIn, db: Session = Depends(get_db),
                 user: CurrentUser = Depends(officer)):
    a = _application(db, assignment_id, user)
    if a.status == "revoked":
        raise SSBNError(409, "invalid_transition")
    d = CredentialDocument(**body.model_dump(), assignment_id=a.id, submitted_by=user.id,
                           is_synthetic=a.is_synthetic)
    db.add(d)
    db.flush()
    audit.log(db, user, "create", "CredentialDocument", d.id, a.person_id, detail={"kind": d.kind})
    db.commit()
    return d


def _doc(db: Session, doc_id: str, user: CurrentUser) -> tuple[CredentialDocument, RoleAssignment]:
    d = db.get(CredentialDocument, doc_id)
    if d is None:
        raise SSBNError(404, "record_not_found")
    return d, _application(db, d.assignment_id, user)


@router.post("/credential-documents/{doc_id}/verify", response_model=DocumentOut)
def verify_document(doc_id: str, body: VerifyDocumentIn, db: Session = Depends(get_db),
                    user: CurrentUser = Depends(officer)):
    """Verify a document with its issuer: a registry check, or a written
    confirmation from the issuer (its reference is required). Looking at a
    copy is not a verification method."""
    d, a = _doc(db, doc_id, user)
    if d.status != "submitted":
        raise SSBNError(409, "invalid_transition")
    if body.method == "registry_check":
        r = credential_registry().verify(d.kind, d.reference, d.issuer)
        if not r.verified:
            raise SSBNError(422, "document_not_verified", reason=r.reason)
        ref = r.reference
    else:
        if not body.confirmation_ref or len(body.confirmation_ref) < 3:
            raise SSBNError(422, "registration_incomplete", field="confirmation_ref")
        ref = body.confirmation_ref
    d.status, d.verified_by, d.verified_at = "verified", user.id, utcnow()
    d.verification_method, d.verification_ref = body.method, ref
    credentialing.refresh(db, a)
    audit.log(db, user, "verify", "CredentialDocument", d.id, a.person_id,
              detail={"kind": d.kind, "method": body.method, "ref": ref})
    db.commit()
    return d


@router.post("/credential-documents/{doc_id}/reject", response_model=DocumentOut)
def reject_document(doc_id: str, body: RejectDocumentIn, db: Session = Depends(get_db),
                    user: CurrentUser = Depends(officer)):
    d, a = _doc(db, doc_id, user)
    if d.status != "submitted":
        raise SSBNError(409, "invalid_transition")
    d.status, d.rejection_reason, d.verified_by, d.verified_at = "rejected", body.reason, user.id, utcnow()
    audit.log(db, user, "reject", "CredentialDocument", d.id, a.person_id, detail={"reason": body.reason})
    db.commit()
    return d


@router.post("/roles/{assignment_id}/approve", response_model=RoleOut)
def approve(assignment_id: str, db: Session = Depends(get_db), user: CurrentUser = Depends(officer)):
    """Professional approval, by an officer other than the one who opened
    the application."""
    a = _application(db, assignment_id, user)
    if a.status != "documents_verified":
        raise SSBNError(409, "invalid_transition")
    if a.requested_by == user.id:
        raise SSBNError(403, "four_eyes_required")
    if not credentialing.check(db, a)["complete"]:
        raise SSBNError(422, "credentials_incomplete")
    a.status, a.approved_by, a.approved_at = "professionally_approved", user.id, utcnow()
    audit.log(db, user, "approve", "PractitionerRole", a.id, a.person_id)
    db.commit()
    return a


@router.post("/roles/{assignment_id}/activate", response_model=RoleOut)
def activate(assignment_id: str, db: Session = Depends(get_db), user: CurrentUser = Depends(officer)):
    """Final step: the portal opens. Also used to reinstate a suspended role
    or one whose documents expired and were renewed."""
    a = _application(db, assignment_id, user)
    if a.status not in ("professionally_approved", "suspended") and a.state != "expired":
        raise SSBNError(409, "invalid_transition")
    c = credentialing.check(db, a)
    if not c["complete"]:
        raise SSBNError(422, "credentials_incomplete", missing=c["missing"])
    first = a.status == "professionally_approved"
    a.status, a.valid_until, a.revoked_reason = "active", c["valid_until"], None
    if first:
        a.granted_by, a.granted_at = user.id, utcnow()
    audit.log(db, user, "activate", "PractitionerRole", a.id, a.person_id,
              detail={"role": a.role, "specialty": a.specialty, "facility_id": a.facility_id,
                      "valid_until": str(a.valid_until)})
    db.commit()
    return a
