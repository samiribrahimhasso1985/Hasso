from __future__ import annotations

from datetime import date, datetime
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

Sex = Literal["male", "female", "unknown"]
Lang = Literal["ar", "ckb", "kmr", "en"]


class ORM(BaseModel):
    model_config = ConfigDict(from_attributes=True)


# ------------------------------------------------------------- facilities --

class FacilityIn(BaseModel):
    code: str = Field(min_length=2, max_length=32)
    name_ar: str
    name_en: str | None = None
    name_ku: str | None = None
    kind: Literal["hospital", "phc", "lab", "pharmacy"]
    governorate: str
    authority: Literal["federal_moh", "krg_moh", "private"]


class FacilityOut(ORM, FacilityIn):
    id: str
    is_synthetic: bool


# --------------------------------------------------------------- patients --

class PatientIn(BaseModel):
    name_ar: str = Field(min_length=2, max_length=255)
    name_latin: str | None = None
    name_ku: str | None = None
    sex: Sex
    birth_date: date | None = None
    birth_date_estimated: bool = False
    phone: str | None = None
    governorate: str | None = None
    address: str | None = None
    preferred_language: Lang = "ar"
    primary_facility_id: str | None = None
    client_ref: str | None = Field(default=None, max_length=64,
                                   description="Device-generated UUID; resending it never creates a duplicate.")


class PatientPatch(BaseModel):
    version: int = Field(description="The version you edited; rejected if the record changed since.")
    name_ar: str | None = None
    name_latin: str | None = None
    name_ku: str | None = None
    sex: Sex | None = None
    birth_date: date | None = None
    birth_date_estimated: bool | None = None
    phone: str | None = None
    governorate: str | None = None
    address: str | None = None
    preferred_language: Lang | None = None
    primary_facility_id: str | None = None


class PatientOut(ORM):
    id: str
    health_id: str
    name_ar: str
    name_latin: str | None
    name_ku: str | None
    sex: str
    birth_date: date | None
    birth_date_estimated: bool
    phone: str | None
    governorate: str | None
    preferred_language: str
    primary_facility_id: str | None
    status: str
    is_synthetic: bool
    version: int
    created_at: datetime
    updated_at: datetime


# -------------------------------------------------------- clinical entries --

class EntryMeta(ORM):
    id: str
    patient_id: str
    status: str
    facility_id: str | None
    version: int
    created_at: datetime
    created_by: str
    updated_at: datetime
    updated_by: str


class EncounterIn(BaseModel):
    encounter_class: Literal["outpatient", "inpatient", "emergency", "virtual"]
    reason: str | None = None
    started_at: datetime
    ended_at: datetime | None = None
    note: str | None = None
    discharge_instructions: str | None = None
    client_ref: str | None = None


class EncounterOut(EntryMeta, EncounterIn):
    pass


class ConditionIn(BaseModel):
    code_system: str = "ICD-11"
    code: str
    display: str
    clinical_status: Literal["active", "resolved"] = "active"
    onset_date: date | None = None
    encounter_id: str | None = None
    note: str | None = None
    client_ref: str | None = None


class ConditionOut(EntryMeta, ConditionIn):
    pass


class AllergyIn(BaseModel):
    substance: str
    code: str | None = None
    criticality: Literal["low", "high", "unknown"] = "unknown"
    reaction: str | None = None
    client_ref: str | None = None


class AllergyOut(EntryMeta, AllergyIn):
    pass


class MedicationIn(BaseModel):
    name: str
    code: str | None = None
    dosage: str | None = None
    start_date: date | None = None
    end_date: date | None = None
    encounter_id: str | None = None
    client_ref: str | None = None


class MedicationOut(EntryMeta, MedicationIn):
    pass


class ImmunizationIn(BaseModel):
    vaccine: str
    dose_number: int | None = None
    administered_on: date
    lot_number: str | None = None
    client_ref: str | None = None


class ImmunizationOut(EntryMeta, ImmunizationIn):
    pass


class ObservationIn(BaseModel):
    category: Literal["laboratory", "vital-signs", "imaging"]
    code_system: str = "LOINC"
    code: str
    display: str
    value_number: float | None = None
    value_text: str | None = None
    unit: str | None = None
    reference_range: str | None = None
    interpretation: Literal["L", "N", "H"] | None = None
    effective_at: datetime
    encounter_id: str | None = None
    client_ref: str | None = None


class ObservationOut(EntryMeta, ObservationIn):
    pass


class EntryPatch(BaseModel):
    """Change status (e.g. entered-in-error, resolved, completed) or any field.
    Unknown fields are ignored; patient_id and audit fields cannot be changed."""
    model_config = ConfigDict(extra="allow")
    version: int


class BreakGlassIn(BaseModel):
    reason: str = Field(min_length=10, description="Why emergency access is needed. Reviewed by auditors.")


class PatientRecord(BaseModel):
    patient: PatientOut
    encounters: list[EncounterOut]
    conditions: list[ConditionOut]
    allergies: list[AllergyOut]
    medications: list[MedicationOut]
    immunizations: list[ImmunizationOut]
    observations: list[ObservationOut]
