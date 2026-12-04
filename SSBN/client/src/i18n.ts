// Interface strings in Arabic (default), Kurdish Sorani and English.
// The Kurdish strings are a working draft for review by a medical translator.
export type Lang = "ar" | "ckb" | "en";

let lang: Lang = (localStorage.getItem("ssbn.lang") as Lang) || "ar";
export const getLang = () => lang;
export function setLang(l: Lang) {
  lang = l;
  localStorage.setItem("ssbn.lang", l);
  document.documentElement.lang = l;
  document.documentElement.dir = l === "en" ? "ltr" : "rtl";
}
setLang(lang);

const S: Record<string, [string, string, string]> = {
  // [ar, ckb, en]
  appSubtitle: ["المنظومة الصحية الوطنية", "سیستەمی تەندروستی نیشتمانی", "National Health System"],
  synthetic: ["بيانات اصطناعية", "داتای دەستکرد", "Synthetic data"],
  server: ["عنوان الخادم", "ناونیشانی سێرڤەر", "Server address"],
  serverHelp: ["عنوان خادم SSBN في مؤسستك أو على حاسوبك.", "ناونیشانی سێرڤەری SSBN.", "Address of the SSBN server."],
  connect: ["اتصال", "پەیوەندی", "Connect"],
  signIn: ["تسجيل الدخول", "چوونەژوورەوە", "Sign in"],
  signOut: ["خروج", "دەرچوون", "Sign out"],
  healthId: ["الرقم الصحي", "ژمارەی تەندروستی", "Health number"],
  asCitizen: ["الدخول كمواطن", "چوونەژوورەوە وەک هاووڵاتی", "Sign in as citizen"],
  staffDirectory: ["حسابات تجريبية للموظفين", "هەژماری تاقیکاری", "Test staff accounts"],
  devOnly: ["للتطوير فقط. في التشغيل الفعلي يتم الدخول عبر الهوية الرقمية الوطنية.", "تەنها بۆ گەشەپێدان.", "Development only. Production sign-in uses the national digital identity."],
  networkError: ["تعذّر الاتصال بالخادم. تحقق من العنوان وأن الخادم يعمل.", "پەیوەندی بە سێرڤەرەوە نەکرا.", "Cannot reach the server. Check the address and that it is running."],
  portal: ["البوابة", "دەروازە", "Portal"],
  citizenPortal: ["بوابة المواطن", "دەروازەی هاووڵاتی", "Citizen portal"],
  loading: ["جارٍ التحميل…", "بارکردن…", "Loading…"],
  search: ["بحث", "گەڕان", "Search"],
  save: ["حفظ", "پاشەکەوت", "Save"],
  cancel: ["إلغاء", "پاشگەزبوونەوە", "Cancel"],
  none: ["لا يوجد", "نییە", "None"],
  // roles
  r_citizen: ["مواطن", "هاووڵاتی", "Citizen"],
  r_doctor: ["طبيب", "پزیشک", "Doctor"],
  r_nurse: ["ممرض", "پەرستار", "Nurse"],
  r_lab_tech: ["فني مختبر", "تەکنیکاری تاقیگە", "Lab technician"],
  r_pharmacist: ["صيدلي", "دەرمانساز", "Pharmacist"],
  r_registrar: ["موظف تسجيل", "تۆمارکار", "Registrar"],
  r_trainer: ["مدرب", "ڕاهێنەر", "Trainer"],
  r_moh_registrar: ["مسجّل وزارة الصحة", "تۆمارکاری وەزارەت", "MoH registrar"],
  r_planner: ["مخطط وطني", "پلاندانەر", "National planner"],
  r_safety_officer: ["مسؤول سلامة المرضى", "بەرپرسی سەلامەتی", "Patient safety officer"],
  r_auditor: ["مدقق", "وردبین", "Auditor"],
  r_admin: ["مدير النظام", "بەڕێوەبەری سیستەم", "System admin"],
  // citizen
  hello: ["مرحباً", "بەخێربێیت", "Hello"],
  myHealthFile: ["ملفي الصحي الوطني", "دۆسیەی تەندروستیم", "My national health file"],
  home: ["الرئيسية", "سەرەکی", "Home"],
  directory: ["الدليل", "ڕێبەر", "Find care"],
  appointments: ["مواعيدي", "کاتەکانم", "My appointments"],
  findDoctor: ["ابحث عن طبيب", "دکتۆر بدۆزەرەوە", "Find a doctor"],
  rateVisit: ["قيّم", "هەڵسەنگاندن", "Rate"],
  credentialing: ["طلبات الاعتماد المهني", "داواکاری پەسەندکردن", "Credentialing"],
  addressChanges: ["تحقق العناوين", "پشکنینی ناونیشان", "Address verification"],
  myAppointments: ["مواعيد العيادة", "کاتەکانی کلینیک", "Clinic appointments"],
  myFile: ["ملفي", "دۆسیەکەم", "My file"],
  results: ["النتائج", "ئەنجامەکان", "Results"],
  family: ["العائلة", "خێزان", "Family"],
  access: ["الاطلاع", "بینین", "Access"],
  disclaimer: ["هذا التطبيق لا يراقب حالتك الطبية على مدار الساعة ولا يغني عن الإسعاف. في الطوارئ اتصل بالإسعاف فوراً.", "ئەم بەرنامەیە چاودێری بەردەوامی تەندروستیت ناکات و جێگەی فریاکەوتن ناگرێتەوە.", "This app does not monitor you around the clock and does not replace emergency services. In an emergency call an ambulance."],
  resultsAfterApproval: ["تظهر النتيجة بعد أن يعتمدها المختص المسؤول.", "ئەنجام دوای پەسەندکردنی پسپۆڕ دەردەکەوێت.", "Results appear after the responsible clinician approves them."],
  insuranceCard: ["بطاقة الضمان الصحي", "کارتی دڵنیایی تەندروستی", "Health insurance card"],
  noInsurance: ["لم تصدر بعد", "هێشتا دەرنەچووە", "Not issued yet"],
  coverageNote: ["البطاقة تثبت التسجيل فقط؛ التغطية تحددها السياسة الوطنية.", "کارتەکە تەنها تۆمارکردن دەسەلمێنێت.", "The card proves enrolment only; coverage follows national policy."],
  conditions: ["التشخيصات", "دەستنیشانکردنەکان", "Diagnoses"],
  medications: ["الأدوية", "دەرمانەکان", "Medicines"],
  allergies: ["الحساسية", "هەستیاری", "Allergies"],
  immunizations: ["التطعيمات", "کوتان", "Immunizations"],
  visits: ["الزيارات", "سەردانەکان", "Visits"],
  whoAccessed: ["من اطّلع على ملفي", "کێ دۆسیەکەمی بینیوە", "Who opened my file"],
  children: ["أطفالي ومن هم في رعايتي", "منداڵەکانم", "Children in my care"],
  noChildren: ["لا يوجد أطفال مرتبطون بحسابك.", "هیچ منداڵێک نییە.", "No children linked to your account."],
  // clinician
  patients: ["المرضى", "نەخۆشەکان", "Patients"],
  findPatient: ["البحث عن مريض بالرقم الصحي", "گەڕان بە ژمارەی تەندروستی", "Find patient by health number"],
  patientFile: ["ملف المريض", "دۆسیەی نەخۆش", "Patient file"],
  criticalResults: ["النتائج الحرجة", "ئەنجامە مەترسیدارەکان", "Critical results"],
  acknowledge: ["إقرار الاستلام", "پشتڕاستکردنەوە", "Acknowledge"],
  pendingRelease: ["نتائج بانتظار اعتمادك قبل نشرها للمريض", "ئەنجامەکان چاوەڕێی پەسەندکردنن", "Results awaiting your release to the patient"],
  release: ["اعتماد ونشر", "پەسەندکردن", "Release"],
  newPrescription: ["وصفة جديدة", "ڕەچەتەی نوێ", "New prescription"],
  drug: ["الدواء", "دەرمان", "Drug"],
  dosage: ["الجرعة", "ژەم", "Dosage"],
  prescribe: ["وصف", "نووسین", "Prescribe"],
  overrideReason: ["سبب المتابعة رغم التنبيه (يُسجَّل ويظهر للصيدلي)", "هۆکاری بەردەوامبوون", "Reason to proceed despite the alert (logged, shown to the pharmacist)"],
  proceed: ["المتابعة مع ذكر السبب", "بەردەوامبوون", "Proceed with reason"],
  changeDrug: ["تغيير الدواء", "گۆڕینی دەرمان", "Change drug"],
  reportIncident: ["الإبلاغ عن حادثة", "ڕاپۆرتی ڕووداو", "Report an incident"],
  incidentHelp: ["بلاغ غير عقابي يذهب إلى وحدة السلامة لتحليل الأسباب. يمكن الإبلاغ دون ذكر الاسم.", "ڕاپۆرتی بێ سزا.", "Non-punitive report for root-cause analysis. You may report anonymously."],
  anonymous: ["دون ذكر اسمي", "بێ ناو", "Anonymous"],
  send: ["إرسال", "ناردن", "Send"],
  openVisit: ["فتح زيارة", "کردنەوەی سەردان", "Open visit"],
  breakGlass: ["وصول طارئ", "دەستگەیشتنی فریاکەوتن", "Emergency access"],
  noCare: ["لا توجد علاقة رعاية مع هذا المريض.", "پەیوەندی چاودێری نییە.", "No care relationship with this patient."],
  // lab / registrar / moh
  enterResult: ["إدخال نتيجة فحص", "تۆمارکردنی ئەنجام", "Enter a result"],
  value: ["القيمة", "بەها", "Value"],
  test: ["الفحص", "پشکنین", "Test"],
  register: ["تسجيل شخص", "تۆمارکردنی کەس", "Register a person"],
  grantRole: ["منح دور مهني", "پێدانی ڕۆڵ", "Grant a professional role"],
  issueCard: ["إصدار بطاقة الضمان", "دەرکردنی کارت", "Issue insurance card"],
  incidents: ["الحوادث", "ڕووداوەکان", "Incidents"],
  commandCenter: ["مركز القيادة الوطني", "ناوەندی فەرماندەیی نیشتمانی", "National Command Center"],
  nationalPicture: ["الصورة الوطنية", "وێنەی نیشتمانی", "National picture"],
  done: ["تم", "تەواو", "Done"],
};

export function t(key: string): string {
  const v = S[key];
  if (!v) return key;
  return v[lang === "ar" ? 0 : lang === "ckb" ? 1 : 2];
}
export const roleName = (r: string) => t("r_" + r);
