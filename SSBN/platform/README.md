<div dir="rtl">

# SSBN Core Platform — المرحلة الأولى

قلب المنظومة الذي تُبنى عليه الأنظمة الطبية لاحقاً: **قاعدة البيانات، الهوية الصحية، الملف الطبي، الصلاحيات، وسجل التدقيق.**

> ⚠️ **بيانات اصطناعية فقط.** في أي بيئة غير `production` تُعلَّم كل السجلات بأنها اصطناعية، وتبدأ كل الأرقام الصحية بالرقم 9 المحجوز للاختبار. لا تُدخَل بيانات مرضى حقيقية قبل استيفاء شروط القسم 17 من المخطط.

## ما الذي يعمل الآن

| الوحدة | ما تم بناؤه | مرجع المخطط |
|---|---|---|
| الهوية والتسجيل الوطني | شخص واحد، حساب واحد، عدة أدوار موثقة؛ مسارات: البطاقة الوطنية، ولي الأمر، فاقدو الوثائق؛ قنوات: المؤسسة، الفرق الميدانية، القنصلية. التفاصيل في [SSBN-IDR-001](../SSBN-IDR-001_National_Identity_and_Registration.md) | IDR-001 |
| البوابات المهنية | أدوار يمنحها مسجّل وزارة الصحة (الاتحادية أو الإقليم) حسب المهنة والاختصاص والمؤسسة والقسم؛ الانتقال بين البوابات دون جمع الصلاحيات؛ الإيقاف يسري فوراً | IDR-001 §4 |
| بطاقة الضمان الصحي | مستقلة عن الهوية وعن الرقم الصحي؛ التغطية بانتظار السياسة الوطنية | IDR-001 §2 |
| بوابة المواطن | ملفه وملفات أطفاله، النتائج بعد اعتماد الطبيب فقط، من اطّلع على ملفه | IDR-001 §5 |
| الهوية الصحية | رقم صحي وطني من 12 رقماً `XXXX-XXXX-XXXX` مع رقم تحقق (Luhn) يكشف أخطاء الإدخال؛ البادئة 9 محجوزة للاختبار | §5 |
| منع التكرار | مطابقة الاسم بعد توحيد الإملاء العربي (أحمد/احمد، فاطمة/فاطمه، التشكيل)؛ تحذير عند تطابق الاسم وتاريخ الميلاد والجنس | §5، §12 |
| الملف الطبي | الزيارات، التشخيصات (ICD-11)، الحساسية، الأدوية، التطعيمات، التحاليل والعلامات الحيوية (LOINC) | §5، §6 |
| قابلية التدقيق | لا حذف نهائياً (`entered-in-error` بدلاً منه)؛ لكل سجل رقم إصدار، ونسخة كاملة بعد كل تعديل، وهوية من عدّل | §5 |
| الصلاحيات | أدوار: موظف تسجيل، طبيب، ممرض، فني مختبر، صيدلي، مدقق، مدير نظام. **مدير النظام والمدقق لا يقرآن الملف الطبي** | §2، §11 |
| علاقة الرعاية | لا يقرأ الطبيب الملف إلا إذا كان المريض تابعاً لمؤسسته، أو فُتحت له زيارة فيها، أو استخدم الوصول الطارئ | §11 |
| الوصول الطارئ | Break-glass: وصول فوري لمدة 4 ساعات مع سبب إلزامي، يُسجَّل ويراجعه المدقق | §11 |
| سجل الوصول | تسجيل كل قراءة وكتابة وبحث ورفض. في PostgreSQL يمنع محرك القاعدة نفسه تعديل السجل أو حذفه | §11 |
| العمل دون اتصال | `client_ref` يمنع تكرار السجل عند إعادة المزامنة؛ رقم الإصدار يكشف تعارض التعديلات | §12 |
| HL7 FHIR R4 | `Patient` و `Patient/$everything` (Bundle) للقراءة | §4، §6 |
| اللغات | رسائل الأخطاء بالعربية (افتراضي) والكردية السورانية والإنجليزية؛ الاسم بالعربية واللاتينية والكردية | §10 |
| البيانات الاصطناعية | 19 محافظة (منها 4 تابعة لوزارة صحة الإقليم)، 3 مؤسسات تجريبية لكل محافظة، موظفون، ومرضى بملفات طبية واقعية | — |

## التشغيل

</div>

```bash
cd SSBN/platform
pip install -r requirements.txt

# SQLite (fastest way to try it)
python -m ssbn.synthetic --patients 200          # synthetic data
uvicorn ssbn.main:app --reload                   # http://127.0.0.1:8000/docs

# PostgreSQL
docker compose up -d db
export SSBN_DATABASE_URL=postgresql+psycopg://ssbn:ssbn_dev@localhost:5432/ssbn
python -m ssbn.synthetic --patients 500
uvicorn ssbn.main:app

# Tests
pytest -q                                                   # SQLite
SSBN_TEST_DATABASE_URL=postgresql+psycopg://... pytest -q   # PostgreSQL
```

<div dir="rtl">

تسجيل الدخول في التطوير: الدخول برقم صحي اصطناعي يفتح بوابة المواطن، ثم يُختار الدور المهني:

</div>

```bash
curl localhost:8000/auth/dev-directory                     # synthetic staff and their roles
curl -X POST localhost:8000/auth/dev-token -H 'content-type: application/json' \
     -d '{"health_id": "9xxx-xxxx-xxxx"}'                    # citizen portal
curl -X POST localhost:8000/auth/switch -H "Authorization: Bearer $TOKEN" \
     -H 'content-type: application/json' -d '{"assignment_id": "..."}'   # professional portal
```

<div dir="rtl">

## الواجهات الرئيسية

| الطريقة | المسار | الغرض |
|---|---|---|
| POST | `/registration/persons` | تسجيل شخص مرة واحدة (يتحقق من التكرار؛ `?force=true` للتجاوز مع تسجيل ذلك) |
| POST | `/persons/{id}/roles` | فتح طلب اعتماد مهني بحالة Pending (مسجّل وزارة الصحة) |
| POST | `/roles/{id}/documents` ، `/credential-documents/{id}/verify` ، `/reject` | الوثائق والتحقق منها لدى الجهة المصدرة |
| POST | `/roles/{id}/approve` ، `/activate` ، `/revoke` | الموافقة المهنية (موظف ثانٍ)، التفعيل، الإيقاف أو الإلغاء |
| GET | `/credentialing/queue` ، `/roles/{id}/credentials` | طلبات الاعتماد وتفاصيلها |
| GET | `/directory/practitioners` ، `/directory/facilities` ، `/directory/map` | الدليل والمطابقة الذكية والخريطة الوطنية |
| GET/POST | `/directory/assignments/{id}/slots` ، `/appointments` ، `/appointments/{id}/complete` ، `/rating` | الحجز وإكمال الزيارة والتقييم |
| PUT | `/practice/schedule` | ساعات الحجز لمكان العمل (الطبيب) |
| POST | `/facilities/{id}/location-change` ، `/location-change/decision` | طلب تغيير العنوان واعتماده |
| POST | `/auth/switch` ، GET `/me` | الانتقال بين البوابات |
| GET | `/me/record` ، `/me/wards/{id}/record` ، `/me/access-log` | بوابة المواطن |
| POST | `/records/observations/{id}/release` | اعتماد نتيجة المختبر ونشرها للمريض |
| GET | `/patients?health_id=` أو `?name=&birth_date=` | البحث (لا بحث بالاسم وحده) |
| PATCH | `/patients/{id}` | تعديل البيانات الأساسية مع `version` |
| GET | `/patients/{id}/record` | الملف الطبي الكامل |
| GET/POST | `/patients/{id}/{encounters\|conditions\|allergies\|medications\|immunizations\|observations}` | قراءة وإضافة |
| PATCH | `/records/{kind}/{id}` | تعديل أو تعليم كخطأ، مع `version` |
| GET | `/records/{kind}/{id}/history` | كل نسخ السجل |
| POST | `/patients/{id}/break-glass` | وصول طارئ |
| GET | `/patients/{id}/access-log` | من اطّلع على الملف (للمدقق) |
| GET | `/fhir/Patient/{id}` ، `/fhir/Patient/{id}/$everything` | FHIR R4 |

التوثيق التفاعلي الكامل على `/docs`.

## صلاحيات الكتابة

| السجل | من يكتب |
|---|---|
| الزيارات | طبيب، ممرض (فتح زيارة ينشئ علاقة رعاية للمؤسسة) |
| التشخيصات، الأدوية | طبيب |
| الحساسية | طبيب، ممرض، صيدلي |
| التطعيمات | طبيب، ممرض |
| التحاليل | فني مختبر (دون أن يقرأ الملف)، طبيب |
| العلامات الحيوية | ممرض، طبيب |

## البنية

</div>

```
ssbn/
  config.py      environment settings and production gates
  db.py          engine, sessions, append-only triggers (PostgreSQL)
  models.py      data model
  health_id.py   national health number
  text.py        Arabic name normalisation
  security.py    portals, roles, tokens, care relationships, guardianship
  integrations.py civil registry, insurance issuer and credential registries (synthetic until agreements)
  credentialing.py professional credentialing rules (states, required documents, expiry)
  directory.py   directory, ratings, distance, slots and matching rules
  audit.py       access log and record history
  clinical.py    registry of clinical entry kinds
  fhir.py        FHIR R4 mapping
  i18n.py        ar / ckb / en messages
  synthetic.py   synthetic data generator
  routers/       registration (patients.py), accounts & roles (admin.py), credentialing, directory,
                 records, citizen, safety_center, fhir
tests/           83 tests, run on SQLite and PostgreSQL
```

<div dir="rtl">

## ما لم يُبنَ بعد (مقصود في هذه المرحلة)

- **تسجيل الدخول الحقيقي:** في الإنتاج تأتي الرموز من مزود OpenID Connect وطني مع مصادقة متعددة العوامل. نقطة `/auth/dev-token` مغلقة في الإنتاج.
- **الربط الفعلي مع سجل الأحوال المدنية والجهة المسؤولة عن الضمان:** الواجهات جاهزة، والتنفيذ اصطناعي حتى الاتفاقات الرسمية.
- **ترحيل قاعدة البيانات (Alembic):** الجداول تُنشأ حالياً تلقائياً؛ يجب إضافة الترحيل قبل أول بيئة دائمة.
- **دمج سجلات المريض المكررة:** الحقلان `status=merged` و `merged_into_id` موجودان، وعملية الدمج نفسها غير مبنية.
- **التشفير على مستوى الحقول** ومفاتيح تُدار داخل العراق (§3.1).
- **ربط المستشفيات والمختبرات** (المرحلة C): استقبال نتائج المختبر بصيغة FHIR/HL7، والطلبات والإحالات.
- **المراجعات:** رموز ICD-11 و LOINC والقيم المرجعية في البيانات الاصطناعية تحتاج مراجعة اللجنة الطبية، والنصوص الكردية تحتاج مترجماً طبياً.

</div>
