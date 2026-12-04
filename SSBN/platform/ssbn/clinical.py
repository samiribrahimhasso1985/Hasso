"""Registry of clinical entry kinds, shared by the REST routes, the FHIR
mapping and the synthetic data generator."""
from __future__ import annotations

from dataclasses import dataclass

from pydantic import BaseModel

from . import models, schemas


@dataclass(frozen=True)
class Kind:
    name: str            # URL segment, e.g. "conditions"
    resource_type: str   # FHIR-style type name, used in audit and history
    model: type
    schema_in: type[BaseModel]
    schema_out: type[BaseModel]
    order_by: str
    statuses: tuple[str, ...]


KINDS: dict[str, Kind] = {k.name: k for k in [
    Kind("encounters", "Encounter", models.Encounter, schemas.EncounterIn, schemas.EncounterOut,
         "started_at", ("active", "completed", "cancelled", "entered-in-error")),
    Kind("conditions", "Condition", models.Condition, schemas.ConditionIn, schemas.ConditionOut,
         "created_at", ("active", "entered-in-error")),
    Kind("allergies", "AllergyIntolerance", models.Allergy, schemas.AllergyIn, schemas.AllergyOut,
         "created_at", ("active", "inactive", "entered-in-error")),
    Kind("medications", "MedicationStatement", models.Medication, schemas.MedicationIn, schemas.MedicationOut,
         "created_at", ("active", "completed", "stopped", "entered-in-error")),
    Kind("immunizations", "Immunization", models.Immunization, schemas.ImmunizationIn, schemas.ImmunizationOut,
         "administered_on", ("active", "entered-in-error")),
    Kind("observations", "Observation", models.Observation, schemas.ObservationIn, schemas.ObservationOut,
         "effective_at", ("active", "amended", "entered-in-error")),
]}

PROTECTED_FIELDS = {"id", "patient_id", "version", "created_at", "created_by",
                    "updated_at", "updated_by", "client_ref", "facility_id"}
