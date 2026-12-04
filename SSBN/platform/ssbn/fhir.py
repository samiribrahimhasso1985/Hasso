"""HL7 FHIR R4 representation of SSBN records (read-only, Phase 1).

The internal model is SSBN's own; FHIR is the exchange format with hospitals,
laboratories and other national systems (blueprint §4, §6). Identifier and
code-system URIs marked "urn:ssbn:" are placeholders until the national
terminology committee assigns official ones.
"""
from __future__ import annotations

from datetime import date, datetime

from . import models

NHN_SYSTEM = "urn:ssbn:identifier:nhn"
ICD11 = "http://id.who.int/icd/release/11/mms"
LOINC = "http://loinc.org"
UCUM = "http://unitsofmeasure.org"
SYNTHETIC_TAG = {"system": "urn:ssbn:tag", "code": "synthetic", "display": "Synthetic test data"}

_CODE_SYSTEMS = {"ICD-11": ICD11, "LOINC": LOINC}
_ENCOUNTER_CLASS = {"outpatient": "AMB", "inpatient": "IMP", "emergency": "EMER", "virtual": "VR"}
_LANG = {"ar": "ar", "ckb": "ckb", "kmr": "kmr", "en": "en"}


def _iso(v):
    return v.isoformat() if isinstance(v, (date, datetime)) else v


def _ref(p_id: str) -> dict:
    return {"reference": f"Patient/{p_id}"}


def _clean(d: dict) -> dict:
    return {k: v for k, v in d.items() if v not in (None, [], {})}


def patient(p: models.Patient) -> dict:
    names = [{"use": "official", "text": p.name_ar, "extension": [
        {"url": "urn:ssbn:extension:script", "valueCode": "Arab"}]}]
    if p.name_latin:
        names.append({"use": "usual", "text": p.name_latin})
    if p.name_ku:
        names.append({"use": "usual", "text": p.name_ku})
    return _clean({
        "resourceType": "Patient",
        "id": p.id,
        "meta": _clean({"versionId": str(p.version), "lastUpdated": _iso(p.updated_at),
                        "tag": [SYNTHETIC_TAG] if p.is_synthetic else []}),
        "identifier": [{"system": NHN_SYSTEM, "value": p.health_id}],
        "active": p.status == "active",
        "name": names,
        "gender": p.sex,
        "birthDate": _iso(p.birth_date),
        "telecom": [{"system": "phone", "value": p.phone}] if p.phone else [],
        "address": [{"state": p.governorate, "country": "IQ"}] if p.governorate else [],
        "communication": [{"language": {"coding": [{"system": "urn:ietf:bcp:47",
                                                    "code": _LANG.get(p.preferred_language, "ar")}]},
                           "preferred": True}],
        "managingOrganization": {"reference": f"Organization/{p.primary_facility_id}"}
        if p.primary_facility_id else None,
    })


def _meta(e) -> dict:
    return {"versionId": str(e.version), "lastUpdated": _iso(e.updated_at)}


def encounter(e: models.Encounter) -> dict:
    status = {"active": "in-progress", "completed": "finished"}.get(e.status, e.status)
    return _clean({
        "resourceType": "Encounter", "id": e.id, "meta": _meta(e), "status": status,
        "class": {"system": "http://terminology.hl7.org/CodeSystem/v3-ActCode",
                  "code": _ENCOUNTER_CLASS[e.encounter_class]},
        "subject": _ref(e.patient_id),
        "period": _clean({"start": _iso(e.started_at), "end": _iso(e.ended_at)}),
        "reasonCode": [{"text": e.reason}] if e.reason else [],
        "serviceProvider": {"reference": f"Organization/{e.facility_id}"} if e.facility_id else None,
    })


def condition(c: models.Condition) -> dict:
    return _clean({
        "resourceType": "Condition", "id": c.id, "meta": _meta(c),
        "clinicalStatus": {"coding": [{"system": "http://terminology.hl7.org/CodeSystem/condition-clinical",
                                       "code": c.clinical_status}]},
        "verificationStatus": {"coding": [{
            "system": "http://terminology.hl7.org/CodeSystem/condition-ver-status",
            "code": "entered-in-error" if c.status == "entered-in-error" else "confirmed"}]},
        "code": {"coding": [{"system": _CODE_SYSTEMS.get(c.code_system, f"urn:ssbn:codesystem:{c.code_system}"),
                             "code": c.code, "display": c.display}], "text": c.display},
        "subject": _ref(c.patient_id),
        "encounter": {"reference": f"Encounter/{c.encounter_id}"} if c.encounter_id else None,
        "onsetDateTime": _iso(c.onset_date),
        "note": [{"text": c.note}] if c.note else [],
    })


def allergy(a: models.Allergy) -> dict:
    crit = {"unknown": "unable-to-assess"}.get(a.criticality, a.criticality)
    return _clean({
        "resourceType": "AllergyIntolerance", "id": a.id, "meta": _meta(a),
        "clinicalStatus": {"coding": [{
            "system": "http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical",
            "code": "inactive" if a.status == "inactive" else "active"}]},
        "verificationStatus": {"coding": [{
            "system": "http://terminology.hl7.org/CodeSystem/allergyintolerance-verification",
            "code": "entered-in-error" if a.status == "entered-in-error" else "confirmed"}]},
        "criticality": crit,
        "code": {"text": a.substance},
        "patient": _ref(a.patient_id),
        "reaction": [{"manifestation": [{"text": a.reaction}]}] if a.reaction else [],
    })


def medication(m: models.Medication) -> dict:
    return _clean({
        "resourceType": "MedicationStatement", "id": m.id, "meta": _meta(m), "status": m.status,
        "medicationCodeableConcept": {"text": m.name},
        "subject": _ref(m.patient_id),
        "effectivePeriod": _clean({"start": _iso(m.start_date), "end": _iso(m.end_date)}),
        "dosage": [{"text": m.dosage}] if m.dosage else [],
    })


def immunization(i: models.Immunization) -> dict:
    return _clean({
        "resourceType": "Immunization", "id": i.id, "meta": _meta(i),
        "status": "entered-in-error" if i.status == "entered-in-error" else "completed",
        "vaccineCode": {"text": i.vaccine},
        "patient": _ref(i.patient_id),
        "occurrenceDateTime": _iso(i.administered_on),
        "lotNumber": i.lot_number,
        "protocolApplied": [{"doseNumberPositiveInt": i.dose_number}] if i.dose_number else [],
    })


def observation(o: models.Observation) -> dict:
    status = {"active": "final"}.get(o.status, o.status)
    value = {}
    if o.value_number is not None:
        value["valueQuantity"] = _clean({"value": o.value_number, "unit": o.unit,
                                         "system": UCUM if o.unit else None})
    elif o.value_text is not None:
        value["valueString"] = o.value_text
    return _clean({
        "resourceType": "Observation", "id": o.id, "meta": _meta(o), "status": status,
        "category": [{"coding": [{"system": "http://terminology.hl7.org/CodeSystem/observation-category",
                                  "code": o.category}]}],
        "code": {"coding": [{"system": _CODE_SYSTEMS.get(o.code_system, f"urn:ssbn:codesystem:{o.code_system}"),
                             "code": o.code, "display": o.display}], "text": o.display},
        "subject": _ref(o.patient_id),
        "encounter": {"reference": f"Encounter/{o.encounter_id}"} if o.encounter_id else None,
        "effectiveDateTime": _iso(o.effective_at),
        **value,
        "interpretation": [{"coding": [{
            "system": "http://terminology.hl7.org/CodeSystem/v3-ObservationInterpretation",
            "code": o.interpretation}]}] if o.interpretation else [],
        "referenceRange": [{"text": o.reference_range}] if o.reference_range else [],
    })


MAPPERS = {
    "encounters": encounter, "conditions": condition, "allergies": allergy,
    "medications": medication, "immunizations": immunization, "observations": observation,
}


def bundle(resources: list[dict]) -> dict:
    return {
        "resourceType": "Bundle",
        "type": "searchset",
        "total": len(resources),
        "entry": [{"fullUrl": f"{r['resourceType']}/{r['id']}", "resource": r} for r in resources],
    }
