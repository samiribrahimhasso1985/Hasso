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
    kind: Literal["hospital", "phc", "clinic", "lab", "imaging", "pharmacy", "emergency"]
    governorate: str
    authority: Literal["federal_moh", "krg_moh", "private"]


class FacilityOut(ORM, FacilityIn):
    id: str
    is_synthetic: bool


# --------------------------------------------------------------- patients --

class Demographics(BaseModel):
    name_ar: str = Field(min_length=2, max_length=255)
    name_latin: str | None = None
    name_ku: str | None = None
    sex: Sex
    birth_date: date | None = None
    birth_date_estimated: bool = False
    phone: str | None = None
    governorate: str | None = None
    address: str | None = None
    country_of_residence: str = Field("IQ", min_length=2, max_length=2)
    preferred_language: Lang = "ar"
    primary_facility_id: str | None = None


class RegistrationIn(Demographics):
    """One registration per person, through one of three identity pathways:
      civil_id     national civil status card, verified with the civil registry
      guardian     a child (or ward) registered by a verified parent/guardian
      alternative  no documents: provisional, backed by a case reference from
                   the competent authority, upgraded later with verify
    and one of three channels: at a facility, by a field team (elderly,
    disabled, remote areas), or through a consulate (citizens abroad)."""
    identity_basis: Literal["civil_id", "guardian", "alternative"]
    channel: Literal["facility", "field_team", "consulate"] = "facility"
    civil_id: str | None = None
    guardian_health_id: str | None = None
    relationship: Literal["mother", "father", "legal_guardian"] | None = None
    legal_basis: str | None = None
    case_reference: str | None = None
    verifying_authority: str | None = None
    assisted_reason: Literal["elderly", "disability", "remote_area"] | None = None
    client_ref: str | None = Field(default=None, max_length=64,
                                   description="Device-generated UUID; resending it never creates a duplicate.")


class VerifyIn(BaseModel):
    civil_id: str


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
    country_of_residence: str
    preferred_language: str
    primary_facility_id: str | None
    identity_basis: str
    registration_channel: str
    verification_level: str
    status: str
    is_synthetic: bool
    version: int
    created_at: datetime
    updated_at: datetime


# ------------------------------------------------------- roles & insurance --

DocKind = Literal["moh_letter", "qualification", "specialty_certificate", "practice_license",
                  "syndicate_membership", "employment_letter"]


class DocumentIn(BaseModel):
    kind: DocKind
    title: str | None = None
    reference: str = Field(min_length=3, max_length=128, description="Number printed on the document.")
    issuer: str = Field(min_length=2)
    issued_on: date | None = None
    expires_on: date | None = None


class DocumentOut(ORM, DocumentIn):
    id: str
    assignment_id: str
    status: str
    submitted_at: datetime
    verified_at: datetime | None
    verification_method: str | None
    verification_ref: str | None
    rejection_reason: str | None


class VerifyDocumentIn(BaseModel):
    method: Literal["registry_check", "issuer_confirmation"]
    confirmation_ref: str | None = Field(None, description="Issuer's written confirmation number; "
                                                           "required for issuer_confirmation.")


class RejectDocumentIn(BaseModel):
    reason: str = Field(min_length=5)


class RoleGrantIn(BaseModel):
    role: Literal["registrar", "doctor", "nurse", "lab_tech", "pharmacist", "trainer"]
    specialty: str | None = None
    facility_id: str | None = None
    department: str | None = None
    license_number: str | None = None
    evidence_ref: str = Field(min_length=3, description="Syndicate registration or ministry decision reference.")
    documents: list[DocumentIn] = []


class RoleOut(ORM):
    id: str
    person_id: str
    role: str
    specialty: str | None
    facility_id: str | None
    department: str | None
    authority: str
    license_number: str | None
    status: str
    state: str
    requested_by: str | None
    approved_by: str | None
    approved_at: datetime | None
    granted_by: str | None
    granted_at: datetime
    valid_until: date | None


class RevokeIn(BaseModel):
    reason: str = Field(min_length=5)
    status: Literal["suspended", "revoked"] = "revoked"


class SwitchIn(BaseModel):
    assignment_id: str | None = Field(None, description="Role to act as; null for the citizen portal.")


class InsuranceOut(ORM):
    card_number: str
    issuer: str
    status: str
    issued_at: datetime
    coverage_policy_ref: str | None
    is_synthetic: bool
    coverage_note: str = ("The card proves enrolment only. Covered services and entitlements follow the "
                          "national policy agreed with the competent authority.")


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
    override_reason: str | None = Field(None, min_length=10,
                                        description="Required to proceed despite a safety alert; logged.")
    code: str | None = None
    dosage: str | None = None
    start_date: date | None = None
    end_date: date | None = None
    encounter_id: str | None = None
    client_ref: str | None = None


class MedicationOut(EntryMeta, MedicationIn):
    safety_alerts: list | None = None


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
    released_at: datetime | None = None
    critical: bool = False
    critical_ack_at: datetime | None = None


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
