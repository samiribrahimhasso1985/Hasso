"""Synthetic test data for development and testing.

Nothing here describes a real person or a real facility:
  * patients are random combinations of common Iraqi given names,
  * every health number starts with 9 (reserved for test identities),
  * facilities are named "تجريبي" (test) with SYN- codes,
  * every row is flagged is_synthetic.

The generator refuses to run when SSBN_ENV=production.

Clinical content is plausible, not clinically validated: ICD-11 and LOINC
codes and reference ranges must be checked by the medical committee before
being reused anywhere outside testing.

Usage:  python -m ssbn.synthetic --patients 200 --seed 42
"""
from __future__ import annotations

import argparse
import random
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta, timezone

from sqlalchemy import select
from sqlalchemy.orm import Session

from . import audit, health_id, safety
from .config import get_settings
from .db import get_db, init_db
from .models import (
    Allergy, CareRelationship, Condition, Encounter, Facility, FacilityCapacity, Guardianship, Immunization,
    Incident, InsuranceEnrollment, Medication, Observation, Person, RoleAssignment, StockItem,
)
from .security import CurrentUser
from .text import normalize_name

# Governorate code, Arabic, English, authority
GOVERNORATES = [
    ("BGD", "بغداد", "Baghdad", "federal_moh"), ("BSR", "البصرة", "Basra", "federal_moh"),
    ("NIN", "نينوى", "Nineveh", "federal_moh"), ("NJF", "النجف", "Najaf", "federal_moh"),
    ("KRB", "كربلاء", "Karbala", "federal_moh"), ("BBL", "بابل", "Babil", "federal_moh"),
    ("ANB", "الأنبار", "Anbar", "federal_moh"), ("DYL", "ديالى", "Diyala", "federal_moh"),
    ("KRK", "كركوك", "Kirkuk", "federal_moh"), ("SLD", "صلاح الدين", "Saladin", "federal_moh"),
    ("WST", "واسط", "Wasit", "federal_moh"), ("MYS", "ميسان", "Maysan", "federal_moh"),
    ("DHQ", "ذي قار", "Dhi Qar", "federal_moh"), ("MTH", "المثنى", "Muthanna", "federal_moh"),
    ("QDS", "القادسية", "Qadisiyyah", "federal_moh"), ("ERB", "أربيل", "Erbil", "krg_moh"),
    ("SLY", "السليمانية", "Sulaymaniyah", "krg_moh"), ("DHK", "دهوك", "Duhok", "krg_moh"),
    ("HLB", "حلبجة", "Halabja", "krg_moh"),
]

MALE = [("محمد", "Mohammed"), ("علي", "Ali"), ("حسين", "Hussein"), ("أحمد", "Ahmed"), ("عمر", "Omar"),
        ("مصطفى", "Mustafa"), ("حيدر", "Haider"), ("يوسف", "Yousif"), ("عباس", "Abbas"), ("زيد", "Zaid"),
        ("كرار", "Karrar"), ("سامي", "Sami"), ("ئاراس", "Aras"), ("ريبوار", "Rebwar"), ("هوشيار", "Hoshyar")]
FEMALE = [("فاطمة", "Fatima"), ("زينب", "Zainab"), ("مريم", "Maryam"), ("نور", "Noor"), ("سارة", "Sara"),
          ("رقية", "Ruqaya"), ("هدى", "Huda"), ("زهراء", "Zahraa"), ("آية", "Aya"), ("شيماء", "Shaimaa"),
          ("شيلان", "Shilan"), ("ڤيان", "Vian"), ("نسرين", "Nasreen")]

# ICD-11 code, display, typical minimum age, prevalence, medication (name, dosage) or None
CONDITIONS = [
    ("BA00", "Essential hypertension", 35, 0.25, ("Amlodipine 5 mg", "1 tablet once daily")),
    ("5A11", "Type 2 diabetes mellitus", 30, 0.18, ("Metformin 500 mg", "1 tablet twice daily")),
    ("CA23", "Asthma", 5, 0.07, ("Salbutamol inhaler 100 mcg", "2 puffs as needed")),
    ("3A00", "Iron deficiency anaemia", 2, 0.10, ("Ferrous sulfate 200 mg", "1 tablet daily")),
    ("5A00", "Hypothyroidism", 20, 0.05, ("Levothyroxine 50 mcg", "1 tablet daily before breakfast")),
    ("3A50", "Thalassaemia", 0, 0.03, ("Folic acid 5 mg", "1 tablet daily")),
    ("GB61", "Chronic kidney disease", 45, 0.04, None),
    ("5C80.0", "Hypercholesterolaemia", 40, 0.15, ("Simvastatin 40 mg", "1 tablet at night")),
]
ALLERGENS = [("Penicillin", "high", "Urticaria"), ("Sulfonamides", "high", "Rash"),
             ("Aspirin", "low", "Gastric pain"), ("Peanut", "high", "Swelling of lips"),
             ("Latex", "low", "Contact dermatitis")]
CHILD_VACCINES = [("BCG", 1, 0), ("Hepatitis B", 1, 0), ("OPV", 1, 60), ("Pentavalent", 1, 60),
                  ("Pentavalent", 2, 120), ("Pentavalent", 3, 180), ("Measles", 1, 270), ("MMR", 1, 365)]
# LOINC, display, unit, low, high
LABS = {
    "hb": ("718-7", "Hemoglobin [Mass/volume] in Blood", "g/dL"),
    "glu": ("1558-6", "Fasting glucose [Mass/volume] in Serum or Plasma", "mg/dL", 70, 99),
    "a1c": ("4548-4", "Hemoglobin A1c/Hemoglobin.total in Blood", "%", 4.0, 5.6),
    "cr": ("2160-0", "Creatinine [Mass/volume] in Serum or Plasma", "mg/dL", 0.6, 1.3),
    "tsh": ("3016-3", "Thyrotropin [Units/volume] in Serum or Plasma", "m[IU]/L", 0.4, 4.0),
    "k": ("2823-3", "Potassium [Moles/volume] in Serum or Plasma", "mmol/L", 3.5, 5.1),
}
# Occupancy pressure per governorate code, for a plausible national picture.
PRESSURE = {"BSR": 0.95, "BGD": 0.87, "KRB": 0.90, "NIN": 0.88, "NJF": 0.84, "MYS": 0.83}
ESSENTIAL_MEDICINES = [("Insulin (rapid-acting) 100 IU/mL", "vial", 400), ("Metformin 500 mg", "tablet", 30000),
                       ("Amoxicillin 500 mg", "capsule", 12000), ("Salbutamol inhaler", "inhaler", 600),
                       ("Paracetamol 500 mg", "tablet", 50000), ("Amlodipine 5 mg", "tablet", 20000)]
INCIDENT_SAMPLES = [("medication_error", "no_harm", "Paediatric dose prepared at adult strength; caught before administration."),
                    ("delayed_result", "harm", "Critical potassium result not acknowledged for over an hour."),
                    ("fall", "no_harm", "Elderly inpatient fell while walking to the bathroom at night."),
                    ("wrong_patient", "near_miss", "Two patients with similar names; wrong wristband nearly applied."),
                    ("communication", "no_harm", "Discharge medication list incomplete at handover.")]
VITALS = [("8480-6", "Systolic blood pressure", "mm[Hg]"), ("8462-4", "Diastolic blood pressure", "mm[Hg]"),
          ("8867-4", "Heart rate", "/min"), ("29463-7", "Body weight", "kg")]


def _interp(v: float, lo: float, hi: float) -> str:
    return "L" if v < lo else "H" if v > hi else "N"


def _dt(d: date, hour: int = 9) -> datetime:
    return datetime.combine(d, time(hour, 0), tzinfo=timezone.utc)


@dataclass(frozen=True)
class Staff:
    id: str            # person id
    role: str
    facility_id: str | None
    assignment_id: str
    authority: str


class Generator:
    def __init__(self, db: Session, seed: int):
        self.db = db
        self.r = random.Random(seed)
        self.today = date.today()

    def _actor(self, st: "Staff") -> CurrentUser:
        return CurrentUser(id=st.id, role=st.role, facility_id=st.facility_id, assignment_id=st.assignment_id)

    def _add(self, row, rtype: str, actor: "Staff"):
        self.db.add(row)
        self.db.flush()
        audit.record_version(self.db, row, rtype, self._actor(actor))
        return row

    def _new_health_id(self) -> str:
        hid = health_id.generate(synthetic=True, rng=self.r)
        while self.db.scalar(select(Person.id).where(Person.health_id == hid)):
            hid = health_id.generate(synthetic=True, rng=self.r)
        return hid

    def _civil_id(self) -> str:
        return "SYN" + "".join(str(self.r.randrange(1, 10)) for _ in range(10))

    def _person(self, *, sex, age, governorate, facility_id, created_by, basis="civil_id", channel="facility",
                language="ar", **extra) -> Person:
        r = self.r
        first = r.choice(MALE if sex == "male" else FEMALE)
        father, grand = extra.pop("father", None) or r.choice(MALE), r.choice(MALE)
        name_ar = f"{first[0]} {father[0]} {grand[0]}"
        birth = self.today - timedelta(days=age * 365 + r.randint(0, 364))
        civil = self._civil_id() if basis == "civil_id" else None
        p = Person(health_id=self._new_health_id(), civil_id=civil, name_ar=name_ar,
                   name_latin=f"{first[1]} {father[1]} {grand[1]}", name_key=normalize_name(name_ar),
                   sex=sex, birth_date=birth, phone=f"0770000{r.randint(1000, 9999)}", governorate=governorate,
                   preferred_language=language, primary_facility_id=facility_id, identity_basis=basis,
                   registration_channel=channel,
                   verification_level="provisional" if basis == "alternative" else "verified",
                   verification_ref=f"SYN-CR-{r.randint(100000, 999999)}" if civil else extra.pop("ref", None),
                   verifying_authority="civil_registry" if civil else extra.pop("authority", None),
                   is_synthetic=True, created_by=created_by, updated_by=created_by, **extra)
        self.db.add(p)
        self.db.flush()
        return p

    # ------------------------------------------------------------ facilities
    def facilities(self, n_governorates: int) -> list[tuple[Facility, dict[str, "Staff"]]]:
        # National-level accounts. The two Ministry of Health registrars (federal
        # and Kurdistan Region) are created by the governance procedure, which
        # this bootstrap stands in for; every other role is granted by them.
        self.registrars = {auth: self._staff("moh_registrar", None, authority=auth, granted_by=None)
                           for auth in ("federal_moh", "krg_moh")}
        for role in ("auditor", "admin", "planner", "safety_officer"):
            self._staff(role, None, authority="federal_moh", granted_by=None)
        out = []
        for code, ar, en, authority in GOVERNORATES[:n_governorates]:
            for kind, label_ar, label_en, suffix in [("hospital", "مستشفى", "Hospital", "H1"),
                                                     ("phc", "مركز صحي", "Primary Health Centre", "P1"),
                                                     ("lab", "مختبر", "Laboratory", "L1")]:
                fcode = f"SYN-{code}-{suffix}"
                f = self.db.scalar(select(Facility).where(Facility.code == fcode))
                if f is None:
                    f = Facility(code=fcode, name_ar=f"{label_ar} تجريبي — {ar}",
                                 name_en=f"Synthetic {label_en} — {en}", kind=kind, governorate=en,
                                 authority=authority, is_synthetic=True)
                    self.db.add(f)
                    self.db.flush()
                roles = {"lab": ["lab_tech"], "phc": ["doctor", "nurse", "registrar"],
                         "hospital": ["doctor", "nurse", "registrar", "pharmacist"]}[kind]
                staff = {role: self._staff(role, f, authority=authority,
                                           granted_by=self.registrars[authority].id) for role in roles}
                out.append((f, staff))
                self._operations(f, code)
        # One person, several verified roles: the first primary-care doctor is
        # also a certified first-aid trainer, through a separate portal.
        if out:
            doc = next(s for f, s in out if f.kind == "phc")["doctor"]
            if not self.db.scalar(select(RoleAssignment.id).where(
                    RoleAssignment.person_id == doc.id, RoleAssignment.role == "trainer")):
                self.db.add(RoleAssignment(person_id=doc.id, role="trainer", specialty="first_aid",
                                           authority=doc.authority, evidence_ref="SYN-ACADEMY-CERT-001",
                                           granted_by=self.registrars[doc.authority].id, is_synthetic=True))
        return out

    def _operations(self, f: Facility, gov_code: str) -> None:
        """Synthetic capacity, medicine stock and safety incidents."""
        r = self.r
        if f.kind == "hospital" and self.db.get(FacilityCapacity, f.id) is None:
            beds = r.choice([120, 200, 260, 340, 450, 600])
            pressure = PRESSURE.get(gov_code, r.uniform(0.6, 0.8))
            icu = max(8, beds // 15)
            self.db.add(FacilityCapacity(facility_id=f.id, beds_total=beds,
                                         beds_occupied=min(beds, int(beds * min(0.99, r.gauss(pressure, 0.03)))),
                                         icu_total=icu, icu_occupied=min(icu, int(icu * r.uniform(0.6, 0.97)))))
        if f.kind in ("hospital", "phc") and not self.db.scalar(select(StockItem.id).where(StockItem.facility_id == f.id)):
            for item, unit, monthly in ESSENTIAL_MEDICINES:
                use = int(monthly * (1 if f.kind == "hospital" else 0.3))
                low = r.random() < (0.35 if gov_code in ("MYS", "MTH", "NIN") else 0.08)
                qty = int(use * (r.uniform(0.1, 0.45) if low else r.uniform(0.8, 3.0)))
                self.db.add(StockItem(facility_id=f.id, item=item, unit=unit, quantity=qty,
                                      min_level=int(use * 0.5), monthly_use=use))
        if f.kind == "hospital":
            for _ in range(r.randint(0, 3)):
                cat, sev, text = r.choice(INCIDENT_SAMPLES)
                self.db.add(Incident(reporter_role=r.choice(["nurse", "doctor", "pharmacist"]), facility_id=f.id,
                                     category=cat, severity=sev, description=text,
                                     reported_at=_dt(self.today - timedelta(days=r.randint(0, 20)), 13),
                                     status=r.choice(["new", "under_review", "rca", "closed"]), is_synthetic=True))

    def _staff(self, role: str, f: Facility | None, authority: str, granted_by: str | None) -> "Staff":
        a = self.db.scalar(select(RoleAssignment).where(
            RoleAssignment.role == role,
            RoleAssignment.facility_id == (f.id if f else None) if f else RoleAssignment.facility_id.is_(None),
            RoleAssignment.authority == authority, RoleAssignment.is_synthetic.is_(True)))
        if a is None:
            p = self._person(sex=self.r.choice(["male", "female"]), age=self.r.randint(28, 60),
                             governorate=f.governorate if f else "Baghdad", facility_id=None,
                             created_by="synthetic-generator")
            specialty = {"doctor": "internal_medicine" if f and f.kind == "hospital" else "family_medicine"}
            a = RoleAssignment(person_id=p.id, role=role, specialty=specialty.get(role),
                               facility_id=f.id if f else None, authority=authority,
                               license_number=f"SYN-{self.r.randint(10000, 99999)}"
                               if role in ("doctor", "nurse", "pharmacist") else None,
                               evidence_ref="SYN-MOH-DECISION", granted_by=granted_by, is_synthetic=True)
            self.db.add(a)
            self.db.flush()
        return Staff(id=a.person_id, role=a.role, facility_id=a.facility_id, assignment_id=a.id,
                     authority=a.authority)

    # -------------------------------------------------------------- patients
    def patients(self, n: int, sites) -> int:
        hospitals = [(f, s) for f, s in sites if f.kind == "hospital"]
        phcs = {f.governorate: (f, s) for f, s in sites if f.kind == "phc"}
        labs = {f.governorate: (f, s) for f, s in sites if f.kind == "lab"}
        self.adults: dict[str, list[Person]] = {}
        for _ in range(n):
            hosp, hstaff = self.r.choice(hospitals)
            phc, pstaff = phcs[hosp.governorate]
            lab, lstaff = labs[hosp.governorate]
            self._patient(phc, pstaff, hosp, hstaff, lstaff)
        return n

    def _register(self, phc, reg, age, sex) -> Person:
        """Pick a registration pathway the way it would happen in practice."""
        r, gov = self.r, phc.governorate
        lang = "ckb" if phc.authority == "krg_moh" else "ar"
        common = dict(sex=sex, age=age, governorate=gov, facility_id=phc.id, created_by=reg.id, language=lang)
        adults = self.adults.setdefault(gov, [])
        if age < 18:
            # Children are registered by a verified parent and linked to them.
            if not adults:
                adults.append(self._person(sex="female", age=r.randint(25, 45), governorate=gov,
                                           facility_id=phc.id, created_by=reg.id, language=lang))
            parent = r.choice(adults)
            child = self._person(**common, basis="guardian", father=None,
                                 ref=f"guardian:{parent.health_id}", authority=f"guardian:{parent.health_id}")
            self.db.add(Guardianship(ward_id=child.id, guardian_id=parent.id,
                                     relationship="mother" if parent.sex == "female" else "father",
                                     valid_until=child.birth_date.replace(year=child.birth_date.year + 18)
                                     if not (child.birth_date.month == 2 and child.birth_date.day == 29)
                                     else child.birth_date.replace(year=child.birth_date.year + 18, day=28),
                                     created_by=reg.id))
            return child
        roll = r.random()
        if roll < 0.03:
            p = self._person(**common, basis="alternative", ref=f"SYN-CASE-{r.randint(1000, 9999)}",
                             authority="Synthetic civil status directorate")
        elif roll < 0.05:
            p = self._person(**common, channel="consulate", country_of_residence=r.choice(["DE", "SE", "TR", "JO"]))
        elif age >= 70 and roll < 0.5:
            p = self._person(**common, channel="field_team", assisted_reason="elderly")
        else:
            p = self._person(**common)
        if p.verification_level == "verified":
            adults.append(p)
            if r.random() < 0.6:
                self.db.add(InsuranceEnrollment(
                    person_id=p.id, card_number="SYN-HI-" + "".join(str(r.randrange(10)) for _ in range(10)),
                    issuer="SSBN synthetic insurance issuer", issued_by=self.registrars[phc.authority].id,
                    is_synthetic=True))
        return p

    def _patient(self, phc, pstaff, hosp, hstaff, lstaff):
        r = self.r
        sex = r.choice(["male", "female"])
        age = r.choice([r.randint(0, 5), r.randint(6, 17), r.randint(18, 44), r.randint(45, 85)])
        reg = pstaff["registrar"]
        p = self._register(phc, reg, age, sex)
        birth = p.birth_date
        audit.record_version(self.db, p, "Patient", self._actor(reg))

        doc, nurse = pstaff["doctor"], pstaff["nurse"]
        meta = lambda who, fac: dict(patient_id=p.id, facility_id=fac.id, created_by=who.id, updated_by=who.id)

        # Primary care visit with vitals.
        visit_day = self.today - timedelta(days=r.randint(1, 365))
        enc = self._add(Encounter(**meta(doc, phc), encounter_class="outpatient", reason="Routine check-up",
                                  started_at=_dt(visit_day), ended_at=_dt(visit_day, 10), status="completed",
                                  note="Synthetic visit note."), "Encounter", doc)
        if age >= 3:
            sbp = r.randint(105, 165) if age > 35 else r.randint(95, 128)
            for (code, disp, unit), val in zip(VITALS, [sbp, r.randint(62, 98), r.randint(60, 100),
                                                        round(r.uniform(12 + age * 2, 30 + age * 2.5) if age < 18
                                                              else r.uniform(52, 105), 1)]):
                self._add(Observation(**meta(nurse, phc), encounter_id=enc.id, category="vital-signs",
                                      code=code, display=disp, value_number=val, unit=unit,
                                      effective_at=_dt(visit_day)), "Observation", nurse)

        # Chronic conditions and their medication.
        diagnoses = set()
        for code, disp, min_age, prev, med in CONDITIONS:
            if age >= min_age and r.random() < prev:
                diagnoses.add(code)
                onset = max(birth, self.today - timedelta(days=r.randint(60, 3650)))
                self._add(Condition(**meta(doc, phc), encounter_id=enc.id, code=code, display=disp,
                                    onset_date=onset), "Condition", doc)
                if med:
                    self._add(Medication(**meta(doc, phc), encounter_id=enc.id, name=med[0], dosage=med[1],
                                         start_date=onset), "MedicationStatement", doc)

        if r.random() < 0.12:
            sub, crit, reac = r.choice(ALLERGENS)
            self._add(Allergy(**meta(doc, phc), substance=sub, criticality=crit, reaction=reac),
                      "AllergyIntolerance", doc)

        if age <= 5:
            for vaccine, dose, at_day in CHILD_VACCINES:
                when = birth + timedelta(days=at_day + r.randint(0, 14))
                if when <= self.today and r.random() < 0.9:
                    self._add(Immunization(**meta(nurse, phc), vaccine=vaccine, dose_number=dose,
                                           administered_on=when, lot_number=f"SYN-LOT-{r.randint(100, 999)}"),
                              "Immunization", nurse)

        # Laboratory results reported by the governorate lab.
        tech = lstaff["lab_tech"]
        lab_day = visit_day + timedelta(days=1)
        if lab_day > self.today:
            lab_day = self.today
        lo, hi = (13.5, 17.5) if sex == "male" else (12.0, 15.5)
        hb = round(r.uniform(8.0, 11.5) if diagnoses & {"3A00", "3A50"} else r.uniform(lo - 0.5, hi), 1)
        results = [("hb", hb, lo, hi)]
        if age >= 18:
            glu = r.randint(130, 240) if "5A11" in diagnoses else r.randint(72, 108)
            results.append(("glu", glu, *LABS["glu"][3:]))
            cr = round(r.uniform(1.6, 3.5) if "GB61" in diagnoses else r.uniform(0.6, 1.2), 2)
            results.append(("cr", cr, *LABS["cr"][3:]))
        if "5A11" in diagnoses:
            results.append(("a1c", round(r.uniform(6.8, 10.5), 1), *LABS["a1c"][3:]))
        if "5A00" in diagnoses:
            results.append(("tsh", round(r.uniform(4.5, 12.0), 2), *LABS["tsh"][3:]))
        if "GB61" in diagnoses or (age >= 18 and r.random() < 0.08):
            # Kidney disease raises potassium; some values reach critical levels.
            kval = round(r.uniform(5.6, 6.8) if "GB61" in diagnoses else r.uniform(3.6, 6.5), 1)
            results.append(("k", kval, *LABS["k"][3:]))
        for key, val, lo_, hi_ in results:
            code, disp, unit = LABS[key][:3]
            released = r.random() < 0.8
            critical = safety.is_critical(code, val)
            self._add(Observation(patient_id=p.id, facility_id=tech.facility_id, created_by=tech.id,
                                  updated_by=tech.id, category="laboratory", code=code, display=disp,
                                  value_number=val, unit=unit, reference_range=f"{lo_}-{hi_}",
                                  interpretation=_interp(val, lo_, hi_), effective_at=_dt(lab_day, 11),
                                  # most results already reviewed by the doctor; the rest still pending
                                  released_at=_dt(lab_day, 15) if released else None,
                                  released_by=doc.id if released else None, critical=critical,
                                  # most critical values were acknowledged; a few still wait
                                  critical_ack_at=_dt(lab_day, 12) if critical and r.random() < 0.6 else None,
                                  critical_ack_by=doc.id if critical else None),
                      "Observation", tech)

        # About one patient in six was also admitted to hospital.
        if r.random() < 0.17:
            hdoc = hstaff["doctor"]
            adm = self.today - timedelta(days=r.randint(5, 300))
            stay = r.randint(1, 6)
            self._add(Encounter(**meta(hdoc, hosp), encounter_class=r.choice(["inpatient", "emergency"]),
                                reason="Synthetic admission", started_at=_dt(adm), ended_at=_dt(adm + timedelta(days=stay)),
                                status="completed", note="Synthetic hospital course.",
                                discharge_instructions="Follow up at primary health centre in 2 weeks."),
                      "Encounter", hdoc)
            self.db.add(CareRelationship(patient_id=p.id, facility_id=hosp.id, reason="encounter"))


def run(patients: int, seed: int, governorates: int = len(GOVERNORATES), db: Session | None = None) -> dict:
    if get_settings().is_production:
        raise RuntimeError("Synthetic data generation is not allowed when SSBN_ENV=production")
    own = db is None
    if own:
        init_db()
        db = next(get_db())
    try:
        g = Generator(db, seed)
        sites = g.facilities(governorates)
        g.patients(patients, sites)
        db.commit()
        return {"facilities": len(sites), "patients": patients}
    finally:
        if own:
            db.close()


def main() -> None:
    ap = argparse.ArgumentParser(description="Generate SSBN synthetic test data")
    ap.add_argument("--patients", type=int, default=200)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--governorates", type=int, default=len(GOVERNORATES), help="how many governorates (1-19)")
    a = ap.parse_args()
    print(run(a.patients, a.seed, a.governorates))


if __name__ == "__main__":
    main()
