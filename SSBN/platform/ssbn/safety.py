"""Patient-safety rules: drug interactions, drug-allergy checks and critical
laboratory values.

THE TABLES BELOW ARE A SMALL DEVELOPMENT REFERENCE, NOT A CLINICAL KNOWLEDGE
BASE. Each pair is a well-documented interaction, but the list is far from
complete. Before clinical use SSBN must load a licensed, maintained drug
knowledge base approved by the national medical committee (blueprint §6, §9).
"""
from __future__ import annotations

from dataclasses import asdict, dataclass

REFERENCE = "SSBN development interaction table (synthetic; not for clinical use)"
REFERENCE_UPDATED = "2026-11-30"

# Escalate an unacknowledged critical result after this many minutes.
CRITICAL_ESCALATION_MINUTES = 60


@dataclass(frozen=True)
class Alert:
    kind: str          # interaction | allergy
    severity: str      # contraindicated | major
    with_item: str     # the current drug or the allergy it clashes with
    message_en: str
    message_ar: str
    source: str = REFERENCE
    updated: str = REFERENCE_UPDATED

    def to_dict(self) -> dict:
        return asdict(self)


# (ingredient keywords A, ingredient keywords B, severity, English, Arabic)
INTERACTIONS: list[tuple[tuple[str, ...], tuple[str, ...], str, str, str]] = [
    (("clarithromycin",), ("simvastatin",), "contraindicated",
     "Clarithromycin strongly raises simvastatin levels: risk of myopathy and rhabdomyolysis.",
     "الكلاريثرومايسين يرفع تركيز السيمفاستاتين بشدة: خطر اعتلال العضلات وانحلال الربيدات."),
    (("warfarin",), ("aspirin", "ibuprofen", "diclofenac", "naproxen"), "major",
     "Anticoagulant with antiplatelet/NSAID: high bleeding risk.",
     "مضاد تخثر مع مضاد صفيحات أو مسكن غير ستيرويدي: خطر نزف مرتفع."),
    (("sildenafil", "tadalafil"), ("nitroglycerin", "isosorbide"), "contraindicated",
     "PDE-5 inhibitor with nitrate: severe hypotension.",
     "مثبط PDE-5 مع النترات: هبوط شديد في ضغط الدم."),
    (("spironolactone",), ("potassium chloride",), "major",
     "Potassium-sparing diuretic with potassium supplement: hyperkalaemia.",
     "مدر حافظ للبوتاسيوم مع مكمل بوتاسيوم: ارتفاع البوتاسيوم في الدم."),
    (("methotrexate",), ("trimethoprim", "co-trimoxazole"), "major",
     "Methotrexate with trimethoprim: bone-marrow suppression.",
     "الميثوتريكسات مع التريميثوبريم: تثبيط نخاع العظم."),
    (("tramadol",), ("fluoxetine", "sertraline", "paroxetine"), "major",
     "Tramadol with SSRI: serotonin syndrome and seizure risk.",
     "الترامادول مع مضادات الاكتئاب SSRI: متلازمة السيروتونين وخطر النوبات."),
    (("ciprofloxacin",), ("tizanidine",), "contraindicated",
     "Ciprofloxacin greatly raises tizanidine levels: severe hypotension and sedation.",
     "السيبروفلوكساسين يرفع تركيز التيزانيدين بشدة: هبوط ضغط وتخدير شديد."),
]

# allergy keyword -> drug keywords that must not be given
ALLERGY_CLASSES: dict[str, tuple[str, ...]] = {
    "penicillin": ("penicillin", "amoxicillin", "ampicillin", "co-amoxiclav", "piperacillin"),
    "sulfonamide": ("sulfamethoxazole", "co-trimoxazole", "sulfasalazine"),
    "aspirin": ("aspirin",),
}


def _has(name: str, keywords: tuple[str, ...]) -> bool:
    n = name.lower()
    return any(k in n for k in keywords)


def check_prescription(new_drug: str, current_drugs: list[str], allergies: list[str]) -> list[Alert]:
    alerts: list[Alert] = []
    for a, b, severity, en, ar in INTERACTIONS:
        for cur in current_drugs:
            if (_has(new_drug, a) and _has(cur, b)) or (_has(new_drug, b) and _has(cur, a)):
                alerts.append(Alert("interaction", severity, cur, en, ar))
    for allergy in allergies:
        for cls, drugs in ALLERGY_CLASSES.items():
            if cls in allergy.lower() and _has(new_drug, drugs):
                alerts.append(Alert("allergy", "contraindicated", allergy,
                                    f"Patient is allergic to {allergy}; {new_drug} belongs to the same class.",
                                    f"المريض لديه حساسية من {allergy}، و{new_drug} من الفئة نفسها."))
    return alerts


# LOINC code -> (low, high) critical limits, in the unit the lab reports.
CRITICAL_LIMITS: dict[str, tuple[float | None, float | None]] = {
    "2823-3": (2.8, 6.0),     # Potassium, mmol/L
    "2951-2": (120, 160),     # Sodium, mmol/L
    "2345-7": (40, 450),      # Glucose, mg/dL
    "1558-6": (40, 450),      # Fasting glucose, mg/dL
    "718-7": (7.0, None),     # Hemoglobin, g/dL
    "777-3": (20, None),      # Platelets, 10^3/uL
}


def is_critical(code: str, value: float | None) -> bool:
    if value is None or code not in CRITICAL_LIMITS:
        return False
    low, high = CRITICAL_LIMITS[code]
    return (low is not None and value < low) or (high is not None and value > high)
