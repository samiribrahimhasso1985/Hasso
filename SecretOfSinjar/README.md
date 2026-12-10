# سر جبال سنجار — The Secret of Sinjar

لعبة مغامرات وقصة ثلاثية الأبعاد للأندرويد، تُبنى بمحرك Unity 6 وخط الرسم URP.
البطلان سعيد (13 عاماً) ومطّو (15 عاماً)، وأحداثها مستوحاة من سنجار عام 2014.

**الحالة:** المرحلة 1 (البنية التقنية) بانتظار الموافقة.

## المتطلبات
- Unity Hub + **Unity 6000.0 LTS** مع وحدة **Android Build Support** (OpenJDK وAndroid SDK وNDK).
- Git + Git LFS (`git lfs install`).
- اختياري: .NET 8 SDK لتشغيل اختبارات المنطق خارج Unity.

## أول تشغيل
1. Unity Hub ▸ **Add project from disk** ▸ اختر مجلد `SecretOfSinjar`.
   - إن كانت نسخة Unity عندك مختلفة قليلاً (6000.0.x) فاقبل الفتح بها، وستحدّث Unity الحزم تلقائياً.
2. بعد الفتح، من القائمة العلوية: **Sinjar ▸ Setup ▸ Run Full Setup**.
   - يضبط إعدادات أندرويد، وينشئ فئات الجودة الثلاث، وينشئ المشاهد ويضيفها للبناء.
   - إن طلبت Unity إعادة التشغيل بسبب Input System فاقبل، ثم شغّل **Run Full Setup** مرة ثانية للتأكد.
3. **File ▸ Build Profiles ▸ Android ▸ Switch Platform**.
4. افتح `Assets/_Project/Scenes/Boot.unity` واضغط **Play**، فتظهر لوحة اختبار المرحلة 1.
5. ارفع ملفات `.meta` والمشاهد الجديدة التي أنشأتها Unity إلى Git.

## الاختبارات
- داخل Unity: **Window ▸ General ▸ Test Runner ▸ EditMode ▸ Run All**.
- خارج Unity: `dotnet test Tools/CoreTests`.

## بناء APK للتجربة
**Sinjar ▸ Build ▸ Android Development APK**، ويظهر الملف في `Builds/Android/`.
للتثبيت: `adb install -r Builds/Android/SecretOfSinjar-dev.apk` أو انسخ الملف إلى الهاتف وثبّته.

## الوثائق
- [Docs/ARCHITECTURE.md](Docs/ARCHITECTURE.md): البنية التقنية.
- [Docs/ART_DIRECTION.md](Docs/ART_DIRECTION.md): الأسلوب الفني والبطلان.
- [Docs/STAGE1_REPORT.md](Docs/STAGE1_REPORT.md): تقرير المرحلة 1.
