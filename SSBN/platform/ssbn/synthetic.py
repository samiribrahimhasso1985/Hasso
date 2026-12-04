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

from . import audit, credentialing, health_id, safety
from . import directory as D
from .config import get_settings
from .db import get_db, init_db
from .models import (
    Allergy, Appointment, CareRelationship, Condition, CredentialDocument, Encounter, Facility, FacilityCapacity,
    Guardianship, Immunization, Incident, InsuranceEnrollment, Medication, Observation, Person,
    PractitionerSchedule, Rating, RoleAssignment, StockItem,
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

# Facility kinds per governorate: kind, Arabic label, English label, code suffix, staff roles.
FACILITY_KINDS = [
    ("hospital", "مستشفى", "Hospital", "H1", ["doctor", "nurse", "registrar", "pharmacist"]),
    ("phc", "مركز صحي", "Primary Health Centre", "P1", ["doctor", "nurse", "registrar"]),
    ("lab", "مختبر", "Laboratory", "L1", ["lab_tech"]),
    ("clinic", "عيادة", "Private Clinic", "C1", []),
    ("imaging", "مركز أشعة", "Imaging Centre", "X1", []),
    ("pharmacy", "صيدلية", "Pharmacy", "R1", []),
    ("emergency", "مركز إسعاف وطوارئ", "Ambulance & Emergency Station", "E1", ["doctor"]),
]
KIND_SERVICES = {
    "hospital": ["emergency", "specialist_consultation", "laboratory", "xray", "ultrasound", "ct", "maternity",
                 "pharmacy"],
    "phc": ["general_consultation", "vaccination", "chronic_care", "maternity", "pharmacy"],
    "clinic": ["specialist_consultation"],
    "lab": ["laboratory"],
    "imaging": ["xray", "ultrasound", "ct"],
    "pharmacy": ["pharmacy"],
    "emergency": ["emergency", "ambulance"],
}
KIND_HOURS = {"hospital": "24/7", "emergency": "24/7", "phc": "Sun–Thu 08:00–14:00",
              "clinic": "Sat–Thu 17:00–21:00", "lab": "Sat–Thu 08:00–20:00", "imaging": "Sat–Thu 09:00–21:00",
              "pharmacy": "Daily 09:00–23:00"}
HOSPITAL_SPECIALTIES = ["internal_medicine", "paediatrics", "obstetrics_gynaecology", "cardiology",
                        "general_surgery", "orthopaedics"]
QUALIFICATION = {"doctor": "MBChB", "nurse": "BSc Nursing", "pharmacist": "BPharm",
                 "lab_tech": "Diploma in Medical Laboratory Technology", "trainer": "First-aid instructor certificate",
                 "registrar": None}
RATING_COMMENTS = ["شرح الطبيب الحالة بوضوح وأجاب عن أسئلتي.", "الانتظار كان طويلاً لكن التعامل ممتاز.",
                   "المكان نظيف والموعد كان في وقته.", "الطبيب مستعجل قليلاً.", "خدمة جيدة وتنظيم واضح.",
                   "الاستقبال يحتاج إلى تحسين.", None, None, None]
# weekday numbers: Monday=0 ... Sunday=6. Iraqi working week: Sunday to Thursday.
SUN_THU = [6, 0, 1, 2, 3]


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
        self._second_registrars()
        out = []
        for code, ar, en, authority in GOVERNORATES[:n_governorates]:
            for kind, label_ar, label_en, suffix, roles in FACILITY_KINDS:
                fcode = f"SYN-{code}-{suffix}"
                f = self.db.scalar(select(Facility).where(Facility.code == fcode))
                if f is None:
                    f = self._facility(fcode, kind, label_ar, label_en, ar, en, authority, suffix)
                staff = {role: self._staff(role, f, authority=authority,
                                           granted_by=self.registrars[authority].id) for role in roles}
                out.append((f, staff))
                self._operations(f, code)
            self._clinic_and_schedules(code, out)
        # One person, several verified roles: the first primary-care doctor is
        # also a certified first-aid trainer, through a separate portal.
        if out:
            doc = next(s for f, s in out if f.kind == "phc")["doctor"]
            if not self.db.scalar(select(RoleAssignment.id).where(
                    RoleAssignment.person_id == doc.id, RoleAssignment.role == "trainer")):
                t = RoleAssignment(person_id=doc.id, role="trainer", specialty="first_aid",
                                   authority=doc.authority, evidence_ref="SYN-ACADEMY-CERT-001",
                                   granted_by=self.registrars[doc.authority].id, is_synthetic=True)
                self.db.add(t)
                self.db.flush()
                self._credentials(t)
        # One address change waiting for verification, to show the workflow.
        bsr = self.db.scalar(select(Facility).where(Facility.code == "SYN-BSR-C1"))
        if bsr is not None and bsr.pending_location is None:
            bsr.pending_location = {"address": "حي تجريبي 9، شارع 40، البصرة", "lat": round(bsr.lat + 0.01, 5),
                                    "lon": round(bsr.lon + 0.01, 5), "evidence_ref": "SYN-LEASE-001",
                                    "requested_by": "synthetic-generator",
                                    "requested_at": _dt(self.today, 8).isoformat()}
        return out

    def _second_registrars(self) -> None:
        """A second MoH officer in each ministry, so that professional approval
        is given by someone other than the officer who opened the file."""
        self.approvers = {}
        for auth in ("federal_moh", "krg_moh"):
            rows = list(self.db.scalars(select(RoleAssignment).where(
                RoleAssignment.role == "moh_registrar", RoleAssignment.authority == auth)
                .order_by(RoleAssignment.granted_at)))
            if len(rows) < 2:
                p = self._person(sex=self.r.choice(["male", "female"]), age=self.r.randint(35, 60),
                                 governorate="Baghdad" if auth == "federal_moh" else "Erbil", facility_id=None,
                                 created_by="synthetic-generator")
                a = RoleAssignment(person_id=p.id, role="moh_registrar", authority=auth,
                                   evidence_ref="SYN-GOV-2", is_synthetic=True)
                self.db.add(a)
                self.db.flush()
                rows.append(a)
            self.approvers[auth] = rows[1].person_id

    def _facility(self, fcode, kind, label_ar, label_en, ar, en, authority, suffix) -> Facility:
        r = self.r
        clat, clon = D.GOVERNORATE_CENTRES[en]
        lat, lon = round(clat + r.uniform(-0.035, 0.035), 5), round(clon + r.uniform(-0.035, 0.035), 5)
        services = list(KIND_SERVICES[kind])
        if kind == "hospital" and r.random() < 0.5:
            services.append("dialysis")
        if kind == "imaging" and r.random() < 0.5:
            services.append("mri")
        if kind == "phc" and r.random() < 0.4:
            services.append("home_visits")
        access = [a for a, pr in [("wheelchair", 0.8), ("elevator", 0.6 if kind == "hospital" else 0.2),
                                  ("accessible_toilet", 0.5), ("parking", 0.5), ("sign_language", 0.1),
                                  ("priority_elderly", 0.7 if kind in ("phc", "hospital") else 0.3)]
                  if r.random() < pr]
        if "home_visits" in services:
            access.append("home_visits")
        f = Facility(code=fcode, name_ar=f"{label_ar} تجريبي — {ar}", name_en=f"Synthetic {label_en} — {en}",
                     kind=kind, governorate=en, authority="private" if kind in ("clinic", "pharmacy") else authority,
                     address=f"حي تجريبي {r.randint(1, 30)}، شارع {r.randint(1, 60)}، {ar}", lat=lat, lon=lon,
                     location_verified_by=self.registrars[authority].id, location_verified_at=_dt(self.today, 8),
                     phone=f"0780000{r.randint(1000, 9999)}", opening_hours=KIND_HOURS[kind],
                     emergency_24h=kind in ("hospital", "emergency"), services=services, accessibility=access,
                     is_synthetic=True)
        self.db.add(f)
        self.db.flush()
        return f

    def _clinic_and_schedules(self, code: str, out) -> None:
        """Clinic hours, and a hospital specialist who also works evenings in
        a private clinic: one doctor, two workplaces, each with its own address."""
        sites = {f.kind: (f, s) for f, s in out if f.code.startswith(f"SYN-{code}-")}
        hosp, hstaff = sites["hospital"]
        phc, pstaff = sites["phc"]
        clinic, _ = sites["clinic"]
        hdoc = self.db.get(RoleAssignment, hstaff["doctor"].assignment_id)
        pdoc = self.db.get(RoleAssignment, pstaff["doctor"].assignment_id)
        second = self.db.scalar(select(RoleAssignment).where(RoleAssignment.person_id == hdoc.person_id,
                                                             RoleAssignment.facility_id == clinic.id))
        if second is None:
            second = RoleAssignment(person_id=hdoc.person_id, role="doctor", specialty=hdoc.specialty,
                                    facility_id=clinic.id, authority=hdoc.authority,
                                    license_number=hdoc.license_number, evidence_ref="SYN-MOH-DECISION",
                                    requested_by=self.registrars[hdoc.authority].id,
                                    approved_by=self.approvers[hdoc.authority],
                                    granted_by=self.registrars[hdoc.authority].id, is_synthetic=True)
            self.db.add(second)
            self.db.flush()
            self._credentials(second)
        for a, days, start, end, slot in [(pdoc, SUN_THU, 8 * 60, 13 * 60, 20),
                                          (hdoc, [6, 0, 1, 2], 9 * 60, 12 * 60, 20),
                                          (second, [5, 6, 0, 1, 2, 3], 17 * 60, 21 * 60, 30)]:
            if not self.db.scalar(select(PractitionerSchedule.id).where(PractitionerSchedule.assignment_id == a.id)):
                self.db.add(PractitionerSchedule(assignment_id=a.id, weekdays=days, start_minute=start,
                                                 end_minute=end, slot_minutes=slot))
        self.db.flush()

    def _credentials(self, a: RoleAssignment) -> None:
        """Verified documents behind a synthetic role, as the credentialing
        workflow would have left them."""
        if self.db.scalar(select(CredentialDocument.id).where(CredentialDocument.assignment_id == a.id)):
            return
        r = self.r
        issued = self.today - timedelta(days=r.randint(400, 6000))
        docs = [("moh_letter", "Ministry of Health appointment letter", "SYN Ministry of Health", None)]
        if QUALIFICATION.get(a.role):
            docs.append(("qualification", QUALIFICATION[a.role],
                         r.choice(["SYN University of Baghdad", "SYN University of Basra", "SYN University of Mosul",
                                   "SYN Hawler Medical University", "SYN University of Sulaimani"]), None))
        if a.role in ("doctor", "nurse", "pharmacist"):
            docs.append(("practice_license", None, f"SYN {'Iraqi Medical' if a.role == 'doctor' else 'Health'} Syndicate",
                         self.today + timedelta(days=r.randint(90, 1100))))
        if a.role == "doctor" and a.specialty not in credentialing.GENERAL_PRACTICE:
            label = D.SPECIALTIES.get(a.specialty, (a.specialty, a.specialty))[1]
            docs.append(("specialty_certificate", f"Board certificate — {label}",
                         "SYN Iraqi Board for Medical Specializations", None))
        for kind, title, issuer, expires in docs:
            self.db.add(CredentialDocument(
                assignment_id=a.id, kind=kind, title=title, reference=f"SYN-{kind[:3].upper()}-{r.randint(10000, 99999)}",
                issuer=issuer, issued_on=issued, expires_on=expires, status="verified",
                submitted_by=self.registrars[a.authority].id, verified_by=self.registrars[a.authority].id,
                verified_at=_dt(issued + timedelta(days=30)), verification_method="registry_check",
                verification_ref=f"SYN-REG-{r.randint(10000, 99999)}", is_synthetic=True))
        self.db.flush()
        a.valid_until = credentialing.check(self.db, a)["valid_until"]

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
            kind = f.kind if f else None
            specialty = {"doctor": self.r.choice(HOSPITAL_SPECIALTIES) if kind == "hospital" else
                         "emergency_medicine" if kind == "emergency" else "family_medicine"}
            a = RoleAssignment(person_id=p.id, role=role, specialty=specialty.get(role),
                               facility_id=f.id if f else None, authority=authority,
                               license_number=f"SYN-{self.r.randint(10000, 99999)}"
                               if role in ("doctor", "nurse", "pharmacist") else None,
                               evidence_ref="SYN-MOH-DECISION", granted_by=granted_by,
                               requested_by=granted_by, approved_by=self.approvers.get(authority) if granted_by else None,
                               is_synthetic=True)
            self.db.add(a)
            self.db.flush()
            if granted_by:
                self._credentials(a)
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


def _appointments(self) -> None:
    """Past visits booked through SSBN, most rated by the patient, and a few
    upcoming appointments."""
    r = self.r
    if self.db.scalar(select(Appointment.id).limit(1)):
        return
    now = datetime.now(timezone.utc)
    rows = self.db.execute(select(RoleAssignment, Facility).join(Facility, Facility.id == RoleAssignment.facility_id)
                           .join(PractitionerSchedule, PractitionerSchedule.assignment_id == RoleAssignment.id))
    for a, f in rows:
        patients = [p for p in self.adults.get(f.governorate, []) if p.id != a.person_id]
        if not patients:
            continue
        for _ in range(r.randint(0, 9)):
            p = r.choice(patients)
            when = _dt(self.today - timedelta(days=r.randint(1, 25)), r.choice([6, 7, 8, 14, 15]))
            x = Appointment(patient_id=p.id, booked_by=p.id, assignment_id=a.id, facility_id=f.id, start_at=when,
                            reason="Consultation", status="completed", completed_at=when + timedelta(minutes=20),
                            is_synthetic=True)
            self.db.add(x)
            self.db.flush()
            if r.random() < 0.85:
                base = r.choice([5, 5, 4, 4, 4, 3, 2])
                dim = lambda: max(1, min(5, base + r.choice([-1, 0, 0, 0, 1])))
                self.db.add(Rating(appointment_id=x.id, patient_id=p.id, assignment_id=a.id,
                                   practitioner_id=a.person_id, facility_id=f.id, courtesy=dim(), explanation=dim(),
                                   waiting=max(1, dim() - 1), service=dim(), comment=r.choice(RATING_COMMENTS),
                                   created_at=x.completed_at + timedelta(hours=3), is_synthetic=True))
        schedules = list(self.db.scalars(select(PractitionerSchedule).where(PractitionerSchedule.assignment_id == a.id)))
        upcoming = D.slot_times(schedules, 3, now)
        k = min(len(upcoming), len(patients), r.randint(1, 3))
        for t, p in zip(r.sample(upcoming, k), r.sample(patients, k)):
            self.db.add(Appointment(patient_id=p.id, booked_by=p.id, assignment_id=a.id, facility_id=f.id,
                                    start_at=t, reason="Follow-up", is_synthetic=True))
    self.db.flush()


Generator.appointments = _appointments


def _credentialing_examples(self) -> None:
    """Applications at each stage of the credentialing workflow, so the
    Ministry of Health portal has work to show."""
    r = self.r
    if self.db.scalar(select(RoleAssignment.id).where(RoleAssignment.evidence_ref == "SYN-EXAMPLE")):
        return
    facs = {f.code: f for f in self.db.scalars(select(Facility))}
    examples = [("SYN-BGD-H1", "doctor", "cardiology", "pending", 2), ("SYN-BGD-P1", "nurse", None, "pending", 0),
                ("SYN-BSR-H1", "doctor", "paediatrics", "documents_verified", 9),
                ("SYN-NIN-H1", "pharmacist", None, "professionally_approved", 9),
                ("SYN-KRB-P1", "doctor", "family_medicine", "expired", 9),
                ("SYN-ERB-H1", "doctor", "general_surgery", "pending", 1)]
    for code, role, specialty, state, n_verified in examples:
        f = facs.get(code)
        if f is None:
            continue
        auth = "krg_moh" if f.authority == "krg_moh" else "federal_moh"
        p = self._person(sex=r.choice(["male", "female"]), age=r.randint(27, 50), governorate=f.governorate,
                         facility_id=None, created_by="synthetic-generator")
        a = RoleAssignment(person_id=p.id, role=role, specialty=specialty, facility_id=f.id, authority=auth,
                           license_number=f"SYN-{r.randint(10000, 99999)}", evidence_ref="SYN-EXAMPLE",
                           status="pending", requested_by=self.registrars[auth].id, is_synthetic=True)
        self.db.add(a)
        self.db.flush()
        req = sorted(credentialing.required_documents(role, specialty))
        for i, kind in enumerate(req):
            expires = (self.today - timedelta(days=12) if state == "expired" else self.today + timedelta(days=700)) \
                if kind == "practice_license" else None
            verified = i < n_verified
            self.db.add(CredentialDocument(
                assignment_id=a.id, kind=kind, title=QUALIFICATION.get(role) if kind == "qualification" else None,
                reference=f"SYN-{kind[:3].upper()}-{r.randint(10000, 99999)}", issuer="SYN issuing body",
                issued_on=self.today - timedelta(days=900), expires_on=expires,
                status="verified" if verified else "submitted", submitted_by=self.registrars[auth].id,
                verified_by=self.registrars[auth].id if verified else None,
                verified_at=_dt(self.today - timedelta(days=3)) if verified else None,
                verification_method="registry_check" if verified else None, is_synthetic=True))
        if state == "pending" and role == "nurse":
            self.db.add(CredentialDocument(assignment_id=a.id, kind="employment_letter", reference="SYN-EMP-1",
                                           issuer="SYN Hospital HR", status="submitted",
                                           submitted_by=self.registrars[auth].id, is_synthetic=True))
        self.db.flush()
        if state != "pending":
            a.status = {"expired": "active"}.get(state, state)
            if state in ("professionally_approved", "expired"):
                a.approved_by = self.approvers[auth]
            if state == "expired":
                a.granted_by = self.registrars[auth].id
                a.valid_until = self.today - timedelta(days=12)
    self.db.flush()


Generator.credentialing_examples = _credentialing_examples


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
        g.appointments()
        g.credentialing_examples()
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
