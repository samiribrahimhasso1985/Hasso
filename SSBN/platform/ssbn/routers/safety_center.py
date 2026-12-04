"""Patient-safety incident reporting and the National Command Center (the
digital health twin). The command center returns aggregated figures only."""
from __future__ import annotations

from collections import defaultdict
from datetime import datetime, timedelta
from typing import Literal

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from .. import audit
from ..db import get_db
from ..i18n import SSBNError
from ..models import (
    Facility, FacilityCapacity, Incident, Observation, Person, RoleAssignment, StockItem, utcnow,
)
from ..security import INCIDENT_REPORTERS, CurrentUser, current_user, require
from .patients import load_patient

router = APIRouter(tags=["patient safety & command center"])

CATEGORIES = Literal["medication_error", "delayed_result", "wrong_patient", "fall", "infection",
                     "equipment", "communication", "other"]
SEVERITIES = Literal["near_miss", "no_harm", "harm", "severe_harm", "death"]


class IncidentIn(BaseModel):
    category: CATEGORIES
    severity: SEVERITIES
    description: str = Field(min_length=10)
    occurred_at: datetime | None = None
    patient_id: str | None = None
    anonymous: bool = False


class IncidentReview(BaseModel):
    status: Literal["under_review", "rca", "closed"]
    root_cause: str | None = None
    actions: str | None = None


def _incident_out(i: Incident) -> dict:
    return {"id": i.id, "reported_at": i.reported_at, "reporter_role": i.reporter_role,
            "anonymous": i.reporter_id is None, "facility_id": i.facility_id, "patient_id": i.patient_id,
            "category": i.category, "severity": i.severity, "occurred_at": i.occurred_at,
            "description": i.description, "status": i.status, "root_cause": i.root_cause, "actions": i.actions}


@router.post("/incidents", status_code=201)
def report_incident(body: IncidentIn, db: Session = Depends(get_db), user: CurrentUser = Depends(current_user)):
    """Non-punitive reporting. With anonymous=true the reporter's identity is
    not stored, in the incident or in the audit log."""
    if user.role not in INCIDENT_REPORTERS:
        raise SSBNError(403, "forbidden")
    if body.patient_id:
        load_patient(db, body.patient_id)
    i = Incident(reporter_id=None if body.anonymous else user.id, reporter_role=user.role,
                 facility_id=user.facility_id, patient_id=body.patient_id, category=body.category,
                 severity=body.severity, description=body.description, occurred_at=body.occurred_at,
                 is_synthetic=True)
    db.add(i)
    db.flush()
    if not body.anonymous:
        audit.log(db, user, "create", "Incident", i.id, body.patient_id)
    db.commit()
    return _incident_out(i)


@router.get("/incidents")
def list_incidents(db: Session = Depends(get_db), user: CurrentUser = Depends(require("incident.review"))):
    rows = db.scalars(select(Incident).order_by(Incident.reported_at.desc()).limit(200))
    return [_incident_out(i) for i in rows]


@router.patch("/incidents/{incident_id}")
def review_incident(incident_id: str, body: IncidentReview, db: Session = Depends(get_db),
                    user: CurrentUser = Depends(require("incident.review"))):
    i = db.get(Incident, incident_id)
    if i is None:
        raise SSBNError(404, "record_not_found")
    i.status = body.status
    if body.root_cause is not None:
        i.root_cause = body.root_cause
    if body.actions is not None:
        i.actions = body.actions
    audit.log(db, user, "update", "Incident", i.id, i.patient_id, purpose=body.status)
    db.commit()
    return _incident_out(i)


# ------------------------------------------------------- national command center --

def _band(occupancy: float) -> str:
    return "critical" if occupancy > 92 else "high" if occupancy > 85 else "medium" if occupancy >= 70 else "low"


@router.get("/analytics/national")
def national_picture(db: Session = Depends(get_db), user: CurrentUser = Depends(require("analytics.national"))):
    """Digital health twin: capacity, medicines, workforce and safety per
    governorate. Aggregates only; no patient is identifiable."""
    facilities = list(db.scalars(select(Facility)))
    gov_of = {f.id: f.governorate for f in facilities}
    authority_of = {}
    g: dict[str, dict] = defaultdict(lambda: {"facilities": 0, "beds_total": 0, "beds_occupied": 0,
                                              "icu_total": 0, "icu_occupied": 0, "registered": 0,
                                              "doctors": 0, "stock_below_min": 0, "critical_pending": 0,
                                              "incidents_7d": 0})
    for f in facilities:
        g[f.governorate]["facilities"] += 1
        if f.authority != "private":
            authority_of.setdefault(f.governorate, f.authority)
    for c in db.scalars(select(FacilityCapacity)):
        row = g[gov_of[c.facility_id]]
        row["beds_total"] += c.beds_total
        row["beds_occupied"] += c.beds_occupied
        row["icu_total"] += c.icu_total
        row["icu_occupied"] += c.icu_occupied
    for gov, n in db.execute(select(Person.governorate, func.count()).where(Person.status == "active")
                             .group_by(Person.governorate)):
        if gov in g:
            g[gov]["registered"] = n
    for fid, n in db.execute(select(RoleAssignment.facility_id, func.count())
                             .where(RoleAssignment.role == "doctor", RoleAssignment.status == "active")
                             .group_by(RoleAssignment.facility_id)):
        if fid in gov_of:
            g[gov_of[fid]]["doctors"] += n

    stock_alerts = []
    for s in db.scalars(select(StockItem)):
        if s.quantity < s.min_level:
            g[gov_of[s.facility_id]]["stock_below_min"] += 1
            days = round(s.quantity / s.monthly_use * 30) if s.monthly_use else None
            stock_alerts.append({"governorate": gov_of[s.facility_id], "facility_id": s.facility_id,
                                 "item": s.item, "quantity": s.quantity, "min_level": s.min_level,
                                 "days_of_cover": days})
    pending = db.execute(select(Person.governorate, func.count()).join(Observation, Observation.patient_id == Person.id)
                         .where(Observation.critical.is_(True), Observation.critical_ack_at.is_(None))
                         .group_by(Person.governorate))
    for gov, n in pending:
        if gov in g:
            g[gov]["critical_pending"] = n
    week = utcnow() - timedelta(days=7)
    for fid, n in db.execute(select(Incident.facility_id, func.count()).where(Incident.reported_at >= week)
                             .group_by(Incident.facility_id)):
        if fid in gov_of:
            g[gov_of[fid]]["incidents_7d"] += n

    governorates = []
    for name, row in sorted(g.items()):
        occ = round(100 * row["beds_occupied"] / row["beds_total"], 1) if row["beds_total"] else None
        per10k = round(10000 * row["doctors"] / row["registered"], 1) if row["registered"] else None
        governorates.append({"governorate": name, "authority": authority_of.get(name), **row,
                             "occupancy_pct": occ, "band": _band(occ) if occ is not None else None,
                             "icu_free": row["icu_total"] - row["icu_occupied"],
                             "doctors_per_10k_registered": per10k})

    tot = lambda k: sum(x[k] for x in governorates)
    national_occ = round(100 * tot("beds_occupied") / tot("beds_total"), 1) if tot("beds_total") else None
    week_incidents = tot("incidents_7d")

    # Planning signals: transparent rules, advisory only. Decisions stay with
    # the competent health authority.
    signals = []
    for x in governorates:
        if x["occupancy_pct"] and x["occupancy_pct"] > 90:
            signals.append({"governorate": x["governorate"], "type": "capacity",
                            "text_ar": f"إشغال الأسرّة {x['occupancy_pct']}%، أعلى من 90%.",
                            "rule": "occupancy > 90%"})
    for s in sorted(stock_alerts, key=lambda s: s["days_of_cover"] if s["days_of_cover"] is not None else 999)[:5]:
        if s["days_of_cover"] is not None and s["days_of_cover"] < 14:
            signals.append({"governorate": s["governorate"], "type": "medicine",
                            "text_ar": f"مخزون {s['item']} يكفي {s['days_of_cover']} يوماً تقريباً.",
                            "rule": "days of cover < 14"})
    staffed = [x for x in governorates if x["doctors_per_10k_registered"] is not None]
    if staffed:
        low = min(staffed, key=lambda x: x["doctors_per_10k_registered"])
        signals.append({"governorate": low["governorate"], "type": "workforce",
                        "text_ar": f"أدنى نسبة أطباء إلى المسجلين: {low['doctors_per_10k_registered']} لكل 10 آلاف.",
                        "rule": "lowest doctors per 10k registered"})

    audit.log(db, user, "read", "NationalAnalytics", purpose="command center")
    db.commit()
    return {
        "generated_at": utcnow(),
        "national": {"occupancy_pct": national_occ, "icu_free": tot("icu_free"), "icu_total": tot("icu_total"),
                     "stock_below_min": tot("stock_below_min"), "critical_pending": tot("critical_pending"),
                     "incidents_7d": week_incidents, "facilities": tot("facilities"),
                     "registered": tot("registered")},
        "governorates": governorates,
        "stock_alerts": sorted(stock_alerts, key=lambda s: s["days_of_cover"] or 0)[:20],
        "signals": signals,
        "note": "Synthetic data. Doctors per 10k uses registered persons, not census population.",
    }
