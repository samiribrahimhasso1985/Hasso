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
from datetime import date, datetime, time, timedelta, timezone

from sqlalchemy import select
from sqlalchemy.orm import Session

from . import audit, health_id
from .config import get_settings
from .db import get_db, init_db
from .models import (
    Allergy, CareRelationship, Condition, Encounter, Facility, Immunization, Medication, Observation,
    Patient, Practitioner,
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
}
VITALS = [("8480-6", "Systolic blood pressure", "mm[Hg]"), ("8462-4", "Diastolic blood pressure", "mm[Hg]"),
          ("8867-4", "Heart rate", "/min"), ("29463-7", "Body weight", "kg")]


def _interp(v: float, lo: float, hi: float) -> str:
    return "L" if v < lo else "H" if v > hi else "N"


def _dt(d: date, hour: int = 9) -> datetime:
    return datetime.combine(d, time(hour, 0), tzinfo=timezone.utc)


class Generator:
    def __init__(self, db: Session, seed: int):
        self.db = db
        self.r = random.Random(seed)
        self.today = date.today()

    def _actor(self, p: Practitioner) -> CurrentUser:
        return CurrentUser(id=p.id, role=p.role, facility_id=p.facility_id)

    def _add(self, row, rtype: str, actor: Practitioner):
        self.db.add(row)
        self.db.flush()
        audit.record_version(self.db, row, rtype, self._actor(actor))
        return row

    # ------------------------------------------------------------ facilities
    def facilities(self, n_governorates: int) -> list[tuple[Facility, dict[str, Practitioner]]]:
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
                staff = {role: self._practitioner(role, f) for role in roles}
                out.append((f, staff))
        for role in ("auditor", "admin"):
            self._practitioner(role, None)
        return out

    def _practitioner(self, role: str, f: Facility | None) -> Practitioner:
        username = f"{role}.{f.code.lower()}" if f else f"{role}.national"
        p = self.db.scalar(select(Practitioner).where(Practitioner.username == username))
        if p is None:
            p = Practitioner(username=username, full_name=f"Synthetic {role} ({f.code if f else 'national'})",
                             role=role, facility_id=f.id if f else None,
                             license_number=f"SYN-{self.r.randint(10000, 99999)}" if role in
                             ("doctor", "nurse", "pharmacist") else None, is_synthetic=True)
            self.db.add(p)
            self.db.flush()
        return p

    # -------------------------------------------------------------- patients
    def patients(self, n: int, sites) -> int:
        hospitals = [(f, s) for f, s in sites if f.kind == "hospital"]
        phcs = {f.governorate: (f, s) for f, s in sites if f.kind == "phc"}
        labs = {f.governorate: (f, s) for f, s in sites if f.kind == "lab"}
        for _ in range(n):
            hosp, hstaff = self.r.choice(hospitals)
            phc, pstaff = phcs[hosp.governorate]
            lab, lstaff = labs[hosp.governorate]
            self._patient(phc, pstaff, hosp, hstaff, lstaff)
        return n

    def _patient(self, phc, pstaff, hosp, hstaff, lstaff):
        r = self.r
        sex = r.choice(["male", "female"])
        first = r.choice(MALE if sex == "male" else FEMALE)
        father, grand = r.choice(MALE), r.choice(MALE)
        age = r.choice([r.randint(0, 5), r.randint(6, 17), r.randint(18, 44), r.randint(45, 85)])
        birth = self.today - timedelta(days=age * 365 + r.randint(0, 364))
        name_ar = f"{first[0]} {father[0]} {grand[0]}"

        hid = health_id.generate(synthetic=True, rng=r)
        while self.db.scalar(select(Patient.id).where(Patient.health_id == hid)):
            hid = health_id.generate(synthetic=True, rng=r)
        reg = pstaff["registrar"]
        p = self._add(Patient(
            health_id=hid, name_ar=name_ar, name_latin=f"{first[1]} {father[1]} {grand[1]}",
            name_key=normalize_name(name_ar), sex=sex, birth_date=birth,
            phone=f"0770000{r.randint(1000, 9999)}", governorate=phc.governorate,
            preferred_language="ckb" if phc.authority == "krg_moh" else "ar",
            primary_facility_id=phc.id, is_synthetic=True, created_by=reg.id, updated_by=reg.id,
        ), "Patient", reg)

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
        for key, val, lo_, hi_ in results:
            code, disp, unit = LABS[key][:3]
            self._add(Observation(patient_id=p.id, facility_id=tech.facility_id, created_by=tech.id,
                                  updated_by=tech.id, category="laboratory", code=code, display=disp,
                                  value_number=val, unit=unit, reference_range=f"{lo_}-{hi_}",
                                  interpretation=_interp(val, lo_, hi_), effective_at=_dt(lab_day, 11)),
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
