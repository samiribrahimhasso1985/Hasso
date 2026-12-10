# سر جبال سنجار — الوثيقة المعمارية التقنية
**THE SECRET OF SINJAR — Technical Architecture** · الإصدار 0.1 · المرحلة 1

---

## 1. الأهداف التقنية

| البند | القرار |
|---|---|
| المحرك | Unity 6 (6000.0 LTS) |
| خط الرسم | Universal Render Pipeline (URP 17) |
| المنصة | Android 8.0+ (API 26)، معمارية ARM64، IL2CPP |
| واجهات الرسم | Vulkan أولاً، ثم OpenGL ES 3 احتياطياً |
| الاتجاه | أفقي فقط (Landscape) |
| الأداء | 30 إطاراً كحد أدنى، و60 اختيارياً على فئة High |
| اللغات | العربية (RTL) والإنجليزية |
| الأسلوب الفني | ثلاثي الأبعاد مُنمَّق بروح الرسومات المرجعية (انظر ART_DIRECTION.md) |

## 2. البنية العامة (طبقات)

```
┌───────────────────────────────────────────────────────────┐
│  Sinjar.Editor   (أدوات المحرر فقط: الإعداد، البناء)       │
├───────────────────────────────────────────────────────────┤
│  Sinjar.Runtime  (كود Unity: مشاهد، إدخال، حفظ ملفات،     │
│                   واجهة، جودة، وسيُضاف: شخصيات، مهمات)     │
├───────────────────────────────────────────────────────────┤
│  Sinjar.Core     (C# نقي بلا Unity: منطق اللعبة والبيانات) │
└───────────────────────────────────────────────────────────┘
```

**القاعدة الذهبية:** كل منطق يمكن فصله عن المحرك يوضع في `Sinjar.Core` (الحفظ، اللغات، المهمات، الحوار، المخزون). ميزتان لذلك:
1. يُختبر آلياً خارج Unity في ثوانٍ (`dotnet test`) وداخل Unity بالاختبارات نفسها.
2. يبقى منطق القصة والمهمات مستقلاً عن الرسوميات، فلا ينكسر عند تغيير المشاهد.

الاتجاه مسموح من الأعلى إلى الأسفل فقط: Editor → Runtime → Core. ويمنع ملف `Sinjar.Core.asmdef` أي إشارة إلى Unity (`noEngineReferences: true`).

## 3. هيكل المجلدات

```
SecretOfSinjar/
├── Assets/_Project/
│   ├── Scripts/
│   │   ├── Core/            Events · Save · Localization · Characters · Settings · Scenes
│   │   ├── Runtime/         Bootstrap · Save · Localization · Scenes · Input · Rendering · Debugging
│   │   └── Editor/          ProjectSetupWizard · AndroidBuild
│   ├── Tests/EditMode/      اختبارات NUnit (تعمل في Unity وفي dotnet)
│   ├── Resources/
│   │   ├── Localization/    ar.json · en.json
│   │   └── Input/           SinjarControls.inputactions
│   ├── Scenes/              Boot · MainMenu · Sandbox  (يُنشئها معالج الإعداد)
│   ├── Settings/URP/        URP_Low · URP_Medium · URP_High (يُنشئها معالج الإعداد)
│   ├── Art/                 Characters/Saeed · Characters/Matou · Environment · Materials · Shaders · UI
│   ├── Audio/               Music · SFX · Ambience · Voice
│   ├── Prefabs/
│   └── Data/                Missions · Dialogue   (المرحلتان 5 و6)
├── Packages/manifest.json
├── ProjectSettings/ProjectVersion.txt
├── Docs/                    هذه الوثائق + References/Characters (المرجع الرسمي للبطلين)
└── Tools/CoreTests/         مشروع dotnet لتشغيل اختبارات Core خارج Unity
```

كل ما يخص اللعبة داخل `_Project`، وأي أصول من متجر Unity تذهب إلى `Assets/ThirdParty/` لتبقى منفصلة.

## 4. دورة الإقلاع والخدمات

```
تشغيل التطبيق
  └─ GameBootstrap  [RuntimeInitializeOnLoad: BeforeSceneLoad]
       └─ ينشئ "[Game]" دائم (DontDestroyOnLoad)
            └─ GameServices.Initialize
                 ├─ EventBus
                 ├─ SaveService  ← FileSaveStorage + UnityJsonSerializer
                 ├─ GameSettings ← settings.json
                 ├─ LocalizationService ← Resources/Localization (+ لغة الجهاز في أول تشغيل)
                 ├─ QualityManager.Apply (اكتشاف تلقائي لفئة الجهاز)
                 ├─ SceneLoader
                 └─ InputReader
  └─ مشهد Boot ← BootEntry ← MainMenu
```

- يعمل الإقلاع **أياً كان المشهد** الذي تضغط فيه Play في المحرر، فلا داعي للبدء من Boot أثناء التطوير.
- الوصول إلى الخدمات يتم عبر `GameServices.X` فقط. لا Singletons متفرقة ولا `FindObjectOfType`.
- الأنظمة تتواصل عبر **EventBus** بأحداث مكتوبة النوع (`GameEvents.cs`). مثال: حين يبدّل اللاعب البطل، يُنشر `ActiveCharacterChangedEvent` فتستجيب الواجهة والكاميرا والصوت دون أن يعرف أحدها الآخر.

## 5. نظام الحفظ

| الخاصية | التنفيذ |
|---|---|
| الخانات | 0 = حفظ تلقائي عند نقاط التفتيش، و1–3 = خانات يدوية |
| المكان | `Application.persistentDataPath/saves/slotN.sav` |
| الكتابة الذرّية | الكتابة إلى `.tmp` ثم الاستبدال، فانقطاع البطارية أثناء الحفظ لا يُتلف الحفظ القديم |
| كشف التلف | غلاف `SaveEnvelope` فيه بصمة FNV-1a 64 للمحتوى |
| نسخة احتياطية | قبل كل كتابة يُنسخ آخر حفظ سليم إلى `slotN.bak`، وعند التلف يُسترجع تلقائياً |
| الإصدارات | `SaveData.version` + سلسلة `ISaveMigration` لترقية الحفظ القديم بعد تحديث اللعبة |
| الصيغة | JSON عبر JsonUtility (متوافق مع IL2CPP وبلا مكتبات خارجية) |
| الإعدادات | ملف منفصل `settings.json` (اللغة، الجودة، الصوت، الترجمة النصية...) |

محتوى الحفظ (`SaveData`): المشهد ونقطة التفتيش، والبطل النشط، وموقع كل بطل واتجاهه، وحالة المهمات وأهدافها، والمخزون، والأدلة المجموعة، والأعلام القصصية (flags).

## 6. نظام اللغات (العربية والإنجليزية)

- **الجداول:** `Resources/Localization/ar.json` و`en.json`، مفتاح ← نص. يتحقق اختبار آلي من أن **المفاتيح متطابقة في اللغتين** وأنه لا توجد قيم فارغة أو مفاتيح مكررة.
- **الاحتياط:** إن غاب نص عربي يظهر الإنجليزي. وإن غاب المفتاح كلياً يظهر `#key#` بشكل واضح أثناء الاختبار بدل نص فارغ.
- **أول تشغيل:** تُختار لغة الجهاز تلقائياً (عربي إن كان الجهاز عربياً)، ويمكن التغيير من الإعدادات في أي وقت مع تحديث فوري للنصوص.
- **تشكيل الحروف العربية:** TextMeshPro في Unity 6.0 لا يصل الحروف العربية ببعضها، ولذلك بنينا `ArabicShaper`، وهو يقوم بما يلي:
  - يحوّل الحروف إلى أشكالها المتصلة (أول/وسط/آخر/منفصل) مع لام-ألف.
  - يدعم حروف الكردية والفارسية (گ ژ ڤ پ چ ک ی) لأسماء الأماكن والأشخاص.
  - يحافظ على الحركات (الشدة والتنوين) على حروفها.
  - يرتب النص بصرياً من اليمين إلى اليسار، مع إبقاء الأرقام والكلمات اللاتينية بترتيبها الصحيح وعكس الأقواس.
- **المكوّن:** يوضع `LocalizedText` على أي نص TMP، فيعرض النص المناسب ويعكس المحاذاة عند العربية ويتحدث تلقائياً عند تغيير اللغة.
- **الخط (المرحلة 4 أو 7):** يجب أن يحتوي TMP Font Asset على نطاقَي Arabic Presentation Forms-A وForms-B ‏(U+FB50–FDFF وU+FE70–FEFF). مرشحون بترخيص مفتوح: Noto Naskh Arabic أو Noto Kufi Arabic أو Cairo.
- **قيد معروف:** الالتفاف التلقائي للأسطر الطويلة في TMP يحدث بعد العكس، فيحتاج النص العربي متعدد الأسطر معالجة إضافية في طبقة الواجهة. الفواصل اليدوية `\n` تعمل الآن بشكل صحيح. سنعالج ذلك في مرحلة الواجهة والترجمة النصية.

## 7. الإدخال (Input System)

- ملف واحد هو `SinjarControls.inputactions`، فيه خريطة Gameplay بسبعة أفعال: Move وLook وJump وSprint وInteract وSwitchCharacter وPause.
- `InputReader` هو **الكلاس الوحيد** الذي يقرأ الإدخال، والباقي يقرأ منه قيماً وأحداثاً.
- لكل فعل ربط بلوحة المفاتيح ويد التحكم للاختبار في المحرر. أما أزرار اللمس وعصا التحكم الافتراضية (المرحلة 4) فستُربط بمسارات Gamepad نفسها عبر مكوّنات OnScreenStick وOnScreenButton، فيعمل كل شيء بالكود نفسه.
- `SetGameplayEnabled(false)` يعطّل التحكم أثناء المشاهد السينمائية والحوار.

## 8. المشاهد

| المشهد | الدور |
|---|---|
| Boot | المشهد رقم 0: ينتقل فوراً إلى القائمة الرئيسية |
| MainMenu | القائمة (حالياً لوحة اختبار المرحلة 1) |
| Sandbox | أرض اختبار مع **مُجسّمَي قياس** بطول سعيد (142 سم) ومطّو (156 سم). هما ليسا شخصيات، بل لمعايرة الكاميرا وارتفاع الأبواب والتسلق إلى أن تجهز النماذج الحقيقية |

`SceneLoader` يحمّل المشاهد بشكل غير متزامن مع نسبة تقدّم، ويحرر الذاكرة بعد كل انتقال (مهم للأجهزة محدودة الذاكرة). وفي الفصول الكبيرة سنستخدم التحميل الإضافي (Additive) لتقسيم الجبل إلى مناطق.

## 9. الرسوميات والأداء

ثلاث فئات جودة، لكل منها URP Asset خاص يُنشئه معالج الإعداد:

| | Low | Medium | High |
|---|---|---|---|
| Render Scale | 0.75 | 0.9 | 1.0 |
| MSAA | بدون | 2x | 4x |
| HDR | لا | لا | نعم |
| مسافة الظلال | 20 م | 35 م | 60 م |
| دقة الظل | 512 | 1024 | 2048 |
| ظلال ناعمة | لا | نعم | نعم |
| أضواء إضافية | بدون | 2 لكل جسم | 4 لكل جسم |
| الإطارات | 30 | 30 | 30 أو 60 |

- **الاكتشاف التلقائي** حسب ذاكرة الجهاز والمعالج ومعالج الرسوم، ويمكن للاعب التغيير.
- هذه قيم أولية، وستُضبط نهائياً بقياس فعلي على أجهزة حقيقية في المرحلة 8.
- **ميزانيات أولية للمرحلة 2 وما بعدها:** البطل حتى 20–25 ألف مثلث في High، مع LOD حتى 6 آلاف. حجم الإكسسوارات 1024، والبطلان 2048 ثم 1024 على Low. ضغط ASTC للأنسجة. هدف الذاكرة أقل من 1.2 GB على Medium.

## 10. البناء والإصدار

- **من القائمة:** `Sinjar ▸ Build ▸ Android Development APK`.
- **من سطر الأوامر:**
  ```
  Unity -batchmode -quit -projectPath . -executeMethod Sinjar.EditorTools.AndroidBuild.BuildDevelopmentApk -logFile build.log
  ```
- **التوقيع:** يُقرأ مفتاح التوقيع للإصدار النهائي من متغيرات البيئة (`SINJAR_KEYSTORE_PATH` وغيره)، و**لا يُحفظ أبداً في Git**. ملفات `.keystore` و`.jks` مستثناة في `.gitignore`.
- ملف APK للاختبار وAAB لاحقاً لمتجر Google Play.

## 11. التحكم بالنسخ (Git)

- `.gitignore` خاص بـ Unity: يستثني Library وTemp وBuilds وملفات المشروع المولّدة والمفاتيح.
- `.gitattributes`: دمج ملفات YAML في Unity بأداة UnityYAMLMerge، و**Git LFS** للملفات الكبيرة (FBX وBlend وPSD والصوت والخطوط). يلزم تشغيل `git lfs install` مرة واحدة على جهازك.
- ملفات `.meta` **تُرفع دائماً** مع الأصول. ستولّدها Unity عند أول فتح ويجب رفعها في أول commit بعد الفتح.

## 12. الاختبارات

| النوع | الأداة | الحالة |
|---|---|---|
| منطق Core | `dotnet test Tools/CoreTests` | ✅ 33 اختباراً ناجحاً |
| منطق Core داخل Unity | Test Runner ▸ EditMode (الملفات نفسها) | ⏳ يحتاج تشغيل Unity |
| تكامل Runtime | لوحة `Stage1DiagnosticsOverlay` | ⏳ يحتاج تشغيل Unity أو جهاز |
| فحص بصري للعربية | `Docs/stage1_arabic_shaping_check.png` | ✅ |

## 13. الأنظمة القادمة وأماكنها

| المرحلة | النظام | الطبقة |
|---|---|---|
| 2 | نموذجا سعيد ومطّو، Rig، Animator، تعابير الوجه، الضفائر والقماش | Art + Runtime/Characters |
| 3 | القرية والجبل والإضاءة | Scenes + Art/Environment |
| 4 | الحركة والتسلق والكاميرا (Cinemachine) والتبديل واتباع الرفيق (NavMesh) وعصا اللمس | Runtime/Characters + Runtime/UI |
| 5 | الحوار والمشاهد السينمائية (Timeline) والترجمة النصية | Core/Dialogue + Runtime/Cinematics |
| 6 | المهمات والأهداف والأدلة والمخزون ونقاط التفتيش | Core/Missions + Runtime/World |
| 7 | الصوت والموسيقى والطقس وفئات الجودة النهائية | Runtime/Audio + Settings |
| 8 | الاختبار الشامل والقياس والتوقيع والإصدار | Tools + Docs |
