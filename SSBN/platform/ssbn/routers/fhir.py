from __future__ import annotations

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.orm import Session

from .. import audit, fhir
from ..clinical import KINDS
from ..db import get_db
from ..security import CurrentUser, current_user, require
from .patients import load_patient
from .records import ensure_clinical_read

router = APIRouter(prefix="/fhir", tags=["fhir"])
FHIR_JSON = "application/fhir+json"


@router.get("/metadata")
def capability_statement():
    return {
        "resourceType": "CapabilityStatement",
        "status": "draft",
        "kind": "instance",
        "fhirVersion": "4.0.1",
        "format": ["json"],
        "rest": [{"mode": "server", "resource": [
            {"type": "Patient", "interaction": [{"code": "read"}],
             "operation": [{"name": "everything", "definition": "http://hl7.org/fhir/OperationDefinition/Patient-everything"}]},
        ]}],
    }


@router.get("/Patient/{patient_id}")
def read_patient(patient_id: str, db: Session = Depends(get_db),
                 user: CurrentUser = Depends(require("patient.demographics"))):
    p = load_patient(db, patient_id)
    audit.log(db, user, "read", "Patient", p.id, p.id, purpose="fhir read")
    db.commit()
    return fhir.patient(p)


@router.get("/Patient/{patient_id}/$everything")
def patient_everything(patient_id: str, db: Session = Depends(get_db),
                       user: CurrentUser = Depends(current_user)):
    p = load_patient(db, patient_id)
    ensure_clinical_read(db, user, p)
    resources = [fhir.patient(p)]
    for name, k in KINDS.items():
        for row in db.scalars(select(k.model).where(k.model.patient_id == p.id)):
            resources.append(fhir.MAPPERS[name](row))
    audit.log(db, user, "read", "Patient", p.id, p.id, purpose="fhir $everything")
    db.commit()
    return fhir.bundle(resources)
