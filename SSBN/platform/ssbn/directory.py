"""SSBN Healthcare Directory & Smart Matching, and the National Health Map.

What the public directory shows, and what it never shows:
  * Facilities: name, kind, verified workplace address and location, services,
    hours, accessibility, doctors working there, rating summary.
    A location appears only after the competent authority has verified it.
  * Doctors: name, specialty, verified qualifications, licence validity and
    workplaces. Never a home address, phone, health record or patient list.
  * Ratings: averages only, shown once there are at least MIN_RATINGS_SHOWN,
    never with the rater's identity. Only a completed visit can be rated.
  * Ranking: transparent rules (distance, soonest appointment, rating). There
    is no paid placement.
"""
from __future__ import annotations

import math
from datetime import datetime, timedelta, timezone

SERVICES = {
    "general_consultation": ("استشارة عامة", "General consultation"),
    "specialist_consultation": ("استشارة اختصاص", "Specialist consultation"),
    "emergency": ("طوارئ", "Emergency"),
    "ambulance": ("إسعاف", "Ambulance"),
    "maternity": ("ولادة ورعاية الحوامل", "Maternity"),
    "vaccination": ("تلقيح", "Vaccination"),
    "laboratory": ("تحاليل مختبرية", "Laboratory tests"),
    "xray": ("أشعة سينية", "X-ray"),
    "ultrasound": ("سونار", "Ultrasound"),
    "ct": ("مفراس", "CT scan"),
    "mri": ("رنين مغناطيسي", "MRI"),
    "pharmacy": ("صيدلية", "Pharmacy"),
    "dialysis": ("غسيل الكلى", "Dialysis"),
    "chronic_care": ("الأمراض المزمنة", "Chronic disease care"),
    "dental": ("أسنان", "Dental"),
    "home_visits": ("زيارات منزلية", "Home visits"),
}

ACCESSIBILITY = {
    "wheelchair": ("مدخل لكراسي المتحركة", "Wheelchair access"),
    "elevator": ("مصعد", "Elevator"),
    "accessible_toilet": ("دورة مياه مهيأة", "Accessible toilet"),
    "parking": ("موقف قريب لذوي الإعاقة", "Accessible parking"),
    "sign_language": ("لغة الإشارة", "Sign language"),
    "priority_elderly": ("أولوية لكبار السن", "Priority for older people"),
    "home_visits": ("زيارات منزلية", "Home visits"),
}

SPECIALTIES = {
    "family_medicine": ("طب الأسرة", "Family medicine"),
    "general_practice": ("ممارس عام", "General practice"),
    "internal_medicine": ("الباطنية", "Internal medicine"),
    "paediatrics": ("طب الأطفال", "Paediatrics"),
    "obstetrics_gynaecology": ("النسائية والتوليد", "Obstetrics & gynaecology"),
    "cardiology": ("القلبية", "Cardiology"),
    "general_surgery": ("الجراحة العامة", "General surgery"),
    "orthopaedics": ("العظام والكسور", "Orthopaedics"),
    "ophthalmology": ("العيون", "Ophthalmology"),
    "ent": ("الأنف والأذن والحنجرة", "ENT"),
    "dermatology": ("الجلدية", "Dermatology"),
    "psychiatry": ("الطب النفسي", "Psychiatry"),
    "radiology": ("الأشعة", "Radiology"),
    "emergency_medicine": ("طب الطوارئ", "Emergency medicine"),
}

# Approximate centre of each governorate (used when the device location is
# unknown) — the governorate capital.
GOVERNORATE_CENTRES = {
    "Baghdad": (33.315, 44.366), "Basra": (30.508, 47.783), "Nineveh": (36.340, 43.130),
    "Najaf": (32.000, 44.336), "Karbala": (32.616, 44.024), "Babil": (32.468, 44.421),
    "Anbar": (33.426, 43.299), "Diyala": (33.750, 44.643), "Kirkuk": (35.468, 44.392),
    "Saladin": (34.600, 43.680), "Wasit": (32.512, 45.818), "Maysan": (31.836, 47.144),
    "Dhi Qar": (31.044, 46.257), "Muthanna": (31.318, 45.280), "Qadisiyyah": (31.987, 44.925),
    "Erbil": (36.191, 44.009), "Sulaymaniyah": (35.557, 45.435), "Duhok": (36.867, 42.988),
    "Halabja": (35.177, 45.986),
}

MIN_RATINGS_SHOWN = 5
RATING_WINDOW_DAYS = 30
MAX_OPEN_BOOKINGS = 3

# Distance is straight-line × ROAD_FACTOR; time assumes AVG_SPEED_KMH. Both
# are rough until a routing service is agreed: the app labels them as estimates.
ROAD_FACTOR = 1.3
AVG_SPEED_KMH = 30

BAGHDAD_TZ = timezone(timedelta(hours=3))  # Iraq has no daylight saving time


def distance_km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    r = 6371.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


def travel(lat: float | None, lon: float | None, f_lat: float | None, f_lon: float | None) -> dict:
    if None in (lat, lon, f_lat, f_lon):
        return {"distance_km": None, "eta_minutes": None}
    km = distance_km(lat, lon, f_lat, f_lon) * ROAD_FACTOR
    return {"distance_km": round(km, 1), "eta_minutes": max(1, round(km / AVG_SPEED_KMH * 60))}


def directions(lat: float | None, lon: float | None) -> dict | None:
    if lat is None or lon is None:
        return None
    return {"web": f"https://www.google.com/maps/dir/?api=1&destination={lat},{lon}",
            "geo": f"geo:{lat},{lon}?q={lat},{lon}"}


def rating_summary(rows) -> dict:
    rows = list(rows)
    n = len(rows)
    if n < MIN_RATINGS_SHOWN:
        return {"count": n, "shown": False, "overall": None, "courtesy": None, "explanation": None,
                "waiting": None, "service": None, "min_shown": MIN_RATINGS_SHOWN}
    avg = lambda k: round(sum(getattr(r, k) for r in rows) / n, 1)
    dims = {k: avg(k) for k in ("courtesy", "explanation", "waiting", "service")}
    return {"count": n, "shown": True, "overall": round(sum(dims.values()) / 4, 1), **dims,
            "min_shown": MIN_RATINGS_SHOWN}


def slot_times(schedules, days: int, now: datetime | None = None) -> list[datetime]:
    """Future appointment times (UTC) from weekly schedules."""
    now = now or datetime.now(timezone.utc)
    local_today = now.astimezone(BAGHDAD_TZ).date()
    out = []
    for i in range(days):
        day = local_today + timedelta(days=i)
        for s in schedules:
            if day.weekday() not in s.weekdays:
                continue
            m = s.start_minute
            while m + s.slot_minutes <= s.end_minute:
                t = datetime(day.year, day.month, day.day, m // 60, m % 60, tzinfo=BAGHDAD_TZ)
                if t > now:
                    out.append(t.astimezone(timezone.utc))
                m += s.slot_minutes
    return sorted(out)


def match_score(distance: float | None, days_to_slot: float | None, rating: float | None) -> float:
    """Transparent ranking: 50% distance, 30% soonest appointment, 20% rating.
    Unknown values count as average."""
    d = 0.5 if distance is None else 1 / (1 + distance / 10)
    s = 0.0 if days_to_slot is None else 1 / (1 + days_to_slot)
    r = 0.5 if rating is None else (rating - 1) / 4
    return round(0.5 * d + 0.3 * s + 0.2 * r, 3)
