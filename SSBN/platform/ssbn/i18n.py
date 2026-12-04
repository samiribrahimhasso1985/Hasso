"""User-facing error messages in Arabic (default), Kurdish Sorani and English.

The Kurdish strings are a working draft and must be reviewed by a
professional medical translator before release (blueprint §10).
"""
from __future__ import annotations

from fastapi import HTTPException, Request

MESSAGES: dict[str, dict[str, str]] = {
    "not_authenticated": {
        "ar": "يجب تسجيل الدخول.",
        "ckb": "پێویستە بچیتە ژوورەوە.",
        "en": "Authentication required.",
    },
    "forbidden": {
        "ar": "لا تملك صلاحية تنفيذ هذا الإجراء.",
        "ckb": "دەسەڵاتی ئەنجامدانی ئەم کارەت نییە.",
        "en": "You are not permitted to perform this action.",
    },
    "no_care_relationship": {
        "ar": "لا توجد علاقة رعاية بينك وبين هذا المريض. افتح زيارة أو استخدم الوصول الطارئ.",
        "ckb": "هیچ پەیوەندییەکی چاودێری لە نێوانت و ئەم نەخۆشە نییە.",
        "en": "No care relationship with this patient. Open an encounter or use emergency access.",
    },
    "patient_not_found": {
        "ar": "المريض غير موجود.",
        "ckb": "نەخۆشەکە نەدۆزرایەوە.",
        "en": "Patient not found.",
    },
    "record_not_found": {
        "ar": "السجل غير موجود.",
        "ckb": "تۆمارەکە نەدۆزرایەوە.",
        "en": "Record not found.",
    },
    "invalid_health_id": {
        "ar": "الرقم الصحي غير صحيح.",
        "ckb": "ژمارەی تەندروستی هەڵەیە.",
        "en": "Invalid health number.",
    },
    "possible_duplicate": {
        "ar": "يوجد مريض مسجل بنفس الاسم وتاريخ الميلاد والجنس. تحقق قبل إنشاء ملف جديد.",
        "ckb": "نەخۆشێک بە هەمان ناو و ڕێکەوتی لەدایکبوون تۆمار کراوە.",
        "en": "A patient with the same name, birth date and sex exists. Verify before creating a new record.",
    },
    "version_conflict": {
        "ar": "عدّل مستخدم آخر هذا السجل. حمّل النسخة الحالية ثم أعد المحاولة.",
        "ckb": "بەکارهێنەرێکی تر ئەم تۆمارەی گۆڕیوە.",
        "en": "This record was changed by someone else. Reload the current version and retry.",
    },
    "synthetic_only": {
        "ar": "هذه البيئة لا تقبل إلا البيانات الاصطناعية.",
        "ckb": "ئەم ژینگەیە تەنها داتای دەستکرد وەردەگرێت.",
        "en": "This environment accepts synthetic data only.",
    },
    "not_allowed_in_production": {
        "ar": "غير مسموح في بيئة الإنتاج.",
        "ckb": "لە ژینگەی بەرهەمهێناندا ڕێگەپێدراو نییە.",
        "en": "Not allowed in production.",
    },
    "invalid_search": {
        "ar": "ابحث بالرقم الصحي، أو بالاسم مع تاريخ الميلاد.",
        "ckb": "بە ژمارەی تەندروستی بگەڕێ، یان بە ناو لەگەڵ ڕێکەوتی لەدایکبوون.",
        "en": "Search by health number, or by name together with birth date.",
    },
    "invalid_status": {
        "ar": "حالة السجل غير مسموحة.",
        "ckb": "دۆخی تۆمارەکە ڕێگەپێدراو نییە.",
        "en": "Status not allowed for this record.",
    },
    "invalid_input": {
        "ar": "البيانات المرسلة غير صحيحة.",
        "ckb": "زانیارییە نێردراوەکان هەڵەن.",
        "en": "The submitted data is invalid.",
    },
    "invalid_category": {
        "ar": "لا يمكنك تسجيل هذا النوع من الفحوصات.",
        "ckb": "ناتوانیت ئەم جۆرە پشکنینە تۆمار بکەیت.",
        "en": "You cannot record this observation category.",
    },
}

SUPPORTED = ("ar", "ckb", "en")


def pick_language(accept_language: str | None) -> str:
    for part in (accept_language or "").split(","):
        tag = part.split(";")[0].strip().lower()
        if tag in SUPPORTED:
            return tag
        if tag.split("-")[0] in ("ku", "ckb"):
            return "ckb"
        if tag.split("-")[0] in SUPPORTED:
            return tag.split("-")[0]
    return "ar"


class SSBNError(HTTPException):
    def __init__(self, status: int, code: str, **extra):
        super().__init__(status_code=status, detail={"code": code, **extra})
        self.code = code


def localize(request: Request, detail: dict) -> dict:
    lang = pick_language(request.headers.get("accept-language"))
    code = detail.get("code")
    if code in MESSAGES:
        return {**detail, "message": MESSAGES[code][lang], "lang": lang}
    return detail
