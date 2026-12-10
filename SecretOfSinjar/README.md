# THE SECRET OF SINJAR

A cinematic 3D adventure game.

## Platforms
- Android
- iOS

## Engine
- Unity 6
- Universal Render Pipeline (URP)
- C#

## Main Characters
- Saeed
- Matou

## Languages
- Arabic
- English

## Gameplay
- Third-person adventure
- Character switching
- Exploration
- Missions
- Dialogue system
- Mobile touch controls

## Development Rules
- Preserve the original character references.
- Optimize for mobile devices.
- Use one shared project for Android and iOS.
- Build the game in approved stages.

## Repository layout
- `Assets/_Project/` – all game content and code (see [Docs/TASK01_REPORT.md](Docs/TASK01_REPORT.md)).
- `Docs/` – project documentation (the suggested `Documentation/` folder is this one).
- `.claude/skills/` – the 17 Claude Code skills of the development team.
- `Tools/` – off-Unity tests and the Raspberry Pi storage tools.
- `.gitignore`, `.gitattributes` – Unity ignores and Git LFS rules.

---

# سر جبال سنجار — دليل التشغيل

لعبة مغامرات ثلاثية الأبعاد لأندرويد وiOS، تُبنى بمحرك Unity 6 وخط الرسم URP.
البطلان سعيد (13 عاماً) ومطّو (15 عاماً)، وأحداثها مستوحاة من سنجار عام 2014.

**الحالة:** المهمة 01 (أساس مشروع الجوال) بانتظار الموافقة.

## بدون حاسوب: البناء السحابي
Unity لا يعمل على الهاتف. الطريق المقترح هو **Unity Build Automation** من متصفح الهاتف:
1. اربط هذا المستودع بمشروع في Unity Cloud (cloud.unity.com ▸ DevOps ▸ Build Automation).
2. أنشئ هدف بناء Android (وبعدها iOS على مُنشئ Mac).
3. في الإعدادات المتقدمة: **Pre-Export Method** = `Sinjar.EditorTools.CloudBuild.PreExport`.
4. نزّل ملف APK الناتج على الهاتف وثبّته.

## مع حاسوب
- Unity Hub + **Unity 6000.0 LTS** مع وحدتي **Android Build Support** و**iOS Build Support**.
- Git + Git LFS (`git lfs install`).
- اختياري: .NET 8 SDK لتشغيل اختبارات المنطق خارج Unity.

1. Unity Hub ▸ **Add project from disk** ▸ اختر مجلد `SecretOfSinjar`.
2. من القائمة العلوية: **Sinjar ▸ Setup ▸ Run Full Setup**.
   - يضبط أندرويد وiOS، ويستورد موارد TextMeshPro، وينشئ فئات الجودة والمشاهد.
   - إن طلبت Unity إعادة التشغيل بسبب Input System فاقبل، ثم شغّل **Run Full Setup** مرة ثانية.
3. افتح `Assets/_Project/Scenes/Boot.unity` واضغط **Play**: القائمة الرئيسية ▸ لعبة جديدة ▸ ساحة التجربة.
4. ارفع ملفات `.meta` والمشاهد التي أنشأتها Unity إلى Git.

## الاختبارات
- داخل Unity: **Window ▸ General ▸ Test Runner ▸ EditMode ▸ Run All**.
- خارج Unity: `dotnet test Tools/CoreTests`.
- فحص الترجمة بدون Unity: `Tools/CompileCheck/run.sh`.

## نقل المشروع إلى مستودع مستقل
بعد إنشاء المستودع `THE-SECRET-OF-SINJAR` على GitHub:
`Tools/move_to_new_repo.sh https://github.com/<owner>/THE-SECRET-OF-SINJAR.git`
ينقل هذا المجلد مع تاريخه كاملاً، ويرفض الرفع إن وجد ملفات توقيع أو أسراراً.

## البناء
- أندرويد: **Sinjar ▸ Build ▸ Android Development APK** ← `Builds/Android/`.
- iOS: **Sinjar ▸ Build ▸ iOS Xcode Project** ← `Builds/iOS/` (يُكمل التوقيع والأرشفة على Mac).

## الوثائق
- [Docs/ARCHITECTURE.md](Docs/ARCHITECTURE.md): البنية التقنية.
- [Docs/ART_DIRECTION.md](Docs/ART_DIRECTION.md): الأسلوب الفني والبطلان.
- [Docs/STAGE1_REPORT.md](Docs/STAGE1_REPORT.md): تقرير المرحلة 1.
- [Docs/TASK01_REPORT.md](Docs/TASK01_REPORT.md): تقرير المهمة 01 وشرح كل ملف.
- [Docs/STORAGE_ARCHITECTURE.md](Docs/STORAGE_ARCHITECTURE.md): مركز التخزين على Raspberry Pi.
