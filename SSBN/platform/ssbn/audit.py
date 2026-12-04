from __future__ import annotations

from datetime import date, datetime

from sqlalchemy import select
from sqlalchemy.orm import Session

from .models import AuditEvent, RecordHistory
from .security import CurrentUser


def log(
    db: Session,
    user: CurrentUser,
    action: str,
    resource_type: str,
    resource_id: str | None = None,
    patient_id: str | None = None,
    purpose: str | None = None,
    detail: dict | None = None,
) -> None:
    db.add(AuditEvent(
        actor_id=user.id,
        actor_role=user.role,
        actor_assignment_id=user.assignment_id,
        facility_id=user.facility_id,
        action=action,
        resource_type=resource_type,
        resource_id=resource_id,
        patient_id=patient_id,
        purpose=purpose,
        detail=detail,
    ))


def snapshot(obj) -> dict:
    out = {}
    for col in obj.__table__.columns:
        v = getattr(obj, col.name)
        out[col.name] = v.isoformat() if isinstance(v, (date, datetime)) else v
    return out


def record_version(db: Session, obj, resource_type: str, user: CurrentUser) -> None:
    db.add(RecordHistory(
        resource_type=resource_type,
        resource_id=obj.id,
        version=obj.version,
        snapshot=snapshot(obj),
        changed_by=user.id,
    ))


def history(db: Session, resource_type: str, resource_id: str) -> list[RecordHistory]:
    return list(db.scalars(
        select(RecordHistory)
        .where(RecordHistory.resource_type == resource_type, RecordHistory.resource_id == resource_id)
        .order_by(RecordHistory.version)
    ))


