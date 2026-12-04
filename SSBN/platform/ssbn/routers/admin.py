from __future__ import annotations

from fastapi import APIRouter, Depends
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.orm import Session

from .. import audit
from ..config import get_settings
from ..db import get_db
from ..i18n import SSBNError
from ..models import Facility, Practitioner
from ..schemas import FacilityIn, FacilityOut
from ..security import CurrentUser, current_user, issue_token, require

router = APIRouter(tags=["administration"])


@router.get("/facilities", response_model=list[FacilityOut])
def list_facilities(db: Session = Depends(get_db), _: CurrentUser = Depends(current_user)):
    return list(db.scalars(select(Facility).order_by(Facility.governorate, Facility.code)))


@router.post("/facilities", response_model=FacilityOut, status_code=201)
def create_facility(body: FacilityIn, db: Session = Depends(get_db),
                    user: CurrentUser = Depends(require("facility.manage"))):
    f = Facility(**body.model_dump(), is_synthetic=not get_settings().is_production)
    db.add(f)
    db.flush()
    audit.log(db, user, "create", "Organization", f.id)
    db.commit()
    return f


class DevTokenIn(BaseModel):
    username: str


@router.post("/auth/dev-token", tags=["auth"])
def dev_token(body: DevTokenIn, db: Session = Depends(get_db)):
    """Development only: sign in as a synthetic practitioner. In production
    tokens come from the national OpenID Connect provider and this route
    refuses every request."""
    if get_settings().is_production:
        raise SSBNError(403, "not_allowed_in_production")
    p = db.scalar(select(Practitioner).where(Practitioner.username == body.username))
    if p is None or not p.active or not p.is_synthetic:
        raise SSBNError(401, "not_authenticated")
    return {"access_token": issue_token(p), "token_type": "bearer", "role": p.role, "facility_id": p.facility_id}


@router.get("/auth/me", tags=["auth"])
def me(user: CurrentUser = Depends(current_user)):
    return {"id": user.id, "role": user.role, "facility_id": user.facility_id}
