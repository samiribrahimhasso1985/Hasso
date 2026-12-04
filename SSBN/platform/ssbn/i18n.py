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
    "role_inactive": {
        "ar": "هذا الدور موقوف أو منتهٍ. اختر بوابة أخرى أو راجع وزارة الصحة.",
        "ckb": "ئەم ڕۆڵە ڕاگیراوە یان کۆتایی هاتووە.",
        "en": "This role is suspended or expired. Choose another portal or contact the Ministry of Health.",
    },
    "integration_not_available": {
        "ar": "الربط مع الجهة الرسمية غير مفعّل بعد. يتطلب اتفاقاً تقنياً وقانونياً.",
        "ckb": "پەیوەندی لەگەڵ لایەنی فەرمی هێشتا چالاک نییە.",
        "en": "The official integration is not active yet; it requires a technical and legal agreement.",
    },
    "civil_id_not_verified": {
        "ar": "تعذّر التحقق من البطاقة الوطنية في سجل الأحوال المدنية.",
        "ckb": "پشتڕاستکردنەوەی کارتی نیشتمانی سەرکەوتوو نەبوو.",
        "en": "The national ID could not be verified with the civil registry.",
    },
    "already_registered": {
        "ar": "هذا الشخص مسجل مسبقاً. كل شخص يُسجَّل مرة واحدة فقط.",
        "ckb": "ئەم کەسە پێشتر تۆمار کراوە. هەر کەسێک تەنها یەک جار تۆمار دەکرێت.",
        "en": "This person is already registered. Each person registers only once.",
    },
    "registration_incomplete": {
        "ar": "بيانات مسار التسجيل المختار ناقصة.",
        "ckb": "زانیاری ڕێگای تۆمارکردن ناتەواوە.",
        "en": "Required information for the chosen registration pathway is missing.",
    },
    "guardian_invalid": {
        "ar": "ولي الأمر غير موجود، أو غير موثق، أو ليس بالغاً.",
        "ckb": "سەرپەرشتیار نەدۆزرایەوە یان پشتڕاست نەکراوەتەوە.",
        "en": "Guardian not found, not verified, or not an adult.",
    },
    "verification_required": {
        "ar": "يجب استكمال التحقق من الهوية أولاً.",
        "ckb": "سەرەتا دەبێت ناسنامە پشتڕاست بکرێتەوە.",
        "en": "Identity verification must be completed first.",
    },
    "cannot_grant_self": {
        "ar": "لا يمكنك منح صلاحية مهنية لنفسك.",
        "ckb": "ناتوانیت دەسەڵات بە خۆت بدەیت.",
        "en": "You cannot grant a professional role to yourself.",
    },
    "authority_mismatch": {
        "ar": "هذه المؤسسة خارج نطاق صلاحية جهتك (الوزارة الاتحادية أو وزارة صحة الإقليم).",
        "ckb": "ئەم دامەزراوەیە لە دەرەوەی دەسەڵاتی لایەنەکەتە.",
        "en": "This facility is outside your authority (federal or Kurdistan Region Ministry of Health).",
    },
    "role_not_grantable": {
        "ar": "هذا الدور لا يُمنح من هنا؛ يُمنح عبر إجراء الحوكمة الوطنية.",
        "ckb": "ئەم ڕۆڵە لێرەوە نادرێت.",
        "en": "This role is not granted here; it follows the national governance procedure.",
    },
    "role_exists": {
        "ar": "هذا الدور ممنوح مسبقاً لهذا الشخص في المؤسسة نفسها.",
        "ckb": "ئەم ڕۆڵە پێشتر دراوە.",
        "en": "This role is already active for this person at this facility.",
    },
    "invalid_portal": {
        "ar": "هذه البوابة غير متاحة لحسابك.",
        "ckb": "ئەم دەروازەیە بۆ هەژمارەکەت بەردەست نییە.",
        "en": "This portal is not available to your account.",
    },
    "already_enrolled": {
        "ar": "لهذا الشخص بطاقة ضمان صحي صادرة مسبقاً.",
        "ckb": "ئەم کەسە پێشتر کارتی دڵنیایی تەندروستی هەیە.",
        "en": "This person already has a health-insurance card.",
    },
    "medication_safety_alert": {
        "ar": "تنبيه سلامة دوائية: غيّر الدواء أو اذكر سبب المتابعة.",
        "ckb": "ئاگاداری سەلامەتی دەرمان: دەرمانەکە بگۆڕە یان هۆکار بنووسە.",
        "en": "Medication safety alert: change the drug or state a reason to proceed.",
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
    "four_eyes_required": {
        "ar": "الموافقة المهنية يجب أن يمنحها موظف غير الذي فتح الطلب.",
        "ckb": "ڕەزامەندی پیشەیی دەبێت لەلایەن فەرمانبەرێکی ترەوە بێت.",
        "en": "Professional approval must come from an officer other than the one who opened the application.",
    },
    "credentials_incomplete": {
        "ar": "وثائق مطلوبة غير متحقق منها أو منتهية الصلاحية.",
        "ckb": "بەڵگەنامەی پێویست پشتڕاست نەکراوەتەوە یان بەسەرچووە.",
        "en": "Required documents are missing, unverified or expired.",
    },
    "document_not_verified": {
        "ar": "تعذّر التحقق من الوثيقة لدى الجهة المصدرة.",
        "ckb": "بەڵگەنامەکە لای دەرچوێنەر پشتڕاست نەکرایەوە.",
        "en": "The issuer could not confirm this document.",
    },
    "invalid_transition": {
        "ar": "لا يمكن تنفيذ هذه الخطوة في حالة الطلب الحالية.",
        "ckb": "ئەم هەنگاوە لەم دۆخەدا ناکرێت.",
        "en": "This step is not possible in the application's current state.",
    },
    "slot_unavailable": {
        "ar": "هذا الموعد غير متاح.",
        "ckb": "ئەم کاتە بەردەست نییە.",
        "en": "This appointment time is not available.",
    },
    "rating_not_allowed": {
        "ar": "يمكن تقييم زيارة مكتملة فقط، مرة واحدة، خلال 30 يوماً.",
        "ckb": "تەنها سەردانێکی تەواوبوو یەک جار لە ماوەی ٣٠ ڕۆژدا هەڵدەسەنگێنرێت.",
        "en": "Only a completed visit can be rated, once, within 30 days.",
    },
    "location_change_pending": {
        "ar": "يوجد طلب تغيير عنوان قيد التحقق.",
        "ckb": "داواکاری گۆڕینی ناونیشان لە پشکنیندایە.",
        "en": "An address change is already awaiting verification.",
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
