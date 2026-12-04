"""Professional credentialing: how a doctor or health worker gets a working
account in SSBN.

    pending                  application opened by a Ministry of Health officer
      -> documents_verified  every required document verified with its issuer
      -> professionally_approved   by a second, different MoH officer
      -> active              activated; the portal and its permissions open
    active -> suspended      (and back to active once the cause is resolved)
    any    -> revoked
    "expired" is derived:    active, but a required document has expired.

Rules:
  * No one acts on their own application, at any step.
  * The officer who opened the application cannot give the professional
    approval (four eyes).
  * A document counts only once verified against its issuer (registry check
    or written confirmation from the issuer). A picture of a certificate or an
    unverified letter is not enough.
  * An employment letter never stands in for a practice licence: where the
    law requires a licence, the licence itself is required.
  * The role works only until the earliest expiry date of its required
    documents (RoleAssignment.valid_until); renewing a document extends it.
"""
from __future__ import annotations

from datetime import date

from sqlalchemy import select
from sqlalchemy.orm import Session

from .models import CredentialDocument, RoleAssignment

DOC_KINDS = ("moh_letter", "qualification", "specialty_certificate", "practice_license",
             "syndicate_membership", "employment_letter")

# Specialties for which no separate specialty certificate is required.
GENERAL_PRACTICE = {None, "", "general_practice"}

STATUSES = ("pending", "documents_verified", "professionally_approved", "active",
            "suspended", "expired", "revoked")

VERIFICATION_METHODS = ("registry_check", "issuer_confirmation")


def required_documents(role: str, specialty: str | None) -> set[str]:
    req = {"moh_letter"}
    if role in ("doctor", "nurse", "pharmacist", "lab_tech", "trainer"):
        req.add("qualification")
    if role in ("doctor", "nurse", "pharmacist"):
        req.add("practice_license")
    if role == "doctor" and specialty not in GENERAL_PRACTICE:
        req.add("specialty_certificate")
    return req


def effective_status(a: RoleAssignment, today: date | None = None) -> str:
    today = today or date.today()
    if a.status == "active" and a.valid_until is not None and a.valid_until < today:
        return "expired"
    return a.status


def documents(db: Session, assignment_id: str) -> list[CredentialDocument]:
    return list(db.scalars(select(CredentialDocument).where(CredentialDocument.assignment_id == assignment_id)
                           .order_by(CredentialDocument.submitted_at)))


def check(db: Session, a: RoleAssignment, today: date | None = None) -> dict:
    """Which required documents are verified and still valid."""
    today = today or date.today()
    req = required_documents(a.role, a.specialty)
    valid: dict[str, CredentialDocument] = {}
    for d in documents(db, a.id):
        if d.kind in req and d.status == "verified" and (d.expires_on is None or d.expires_on >= today):
            # Keep the one that lasts longest (a renewal supersedes the old one).
            cur = valid.get(d.kind)
            if cur is None or (cur.expires_on is not None and (d.expires_on is None or d.expires_on > cur.expires_on)):
                valid[d.kind] = d
    missing = sorted(req - set(valid))
    expiries = [d.expires_on for d in valid.values() if d.expires_on is not None]
    return {"required": sorted(req), "missing": missing, "complete": not missing,
            "valid_until": min(expiries) if expiries else None}


def refresh(db: Session, a: RoleAssignment) -> None:
    """After a document changes: move a pending application forward once its
    documents are complete, and keep valid_until in step with the documents."""
    c = check(db, a)
    if a.status == "pending" and c["complete"]:
        a.status = "documents_verified"
    if c["complete"] and a.status in ("documents_verified", "professionally_approved", "active", "suspended"):
        a.valid_until = c["valid_until"]
