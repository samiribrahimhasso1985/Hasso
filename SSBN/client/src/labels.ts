// Shared labels and helpers for the directory and credentialing screens.
import { Capacitor } from "@capacitor/core";
import { api } from "./api";
import { getLang } from "./i18n";

export interface RefItem { code: string; ar: string; en: string }
export interface Reference { services: RefItem[]; accessibility: RefItem[]; specialties: RefItem[];
  governorates: string[]; min_ratings_shown: number; eta_note: string }

let refCache: Promise<Reference> | null = null;
export const reference = () => (refCache ??= api<Reference>("/directory/reference").catch((e) => { refCache = null; throw e; }));

export const label = (items: RefItem[] | undefined, code: string | null | undefined) => {
  if (!code) return "";
  const x = items?.find((i) => i.code === code);
  return x ? (getLang() === "en" ? x.en : x.ar) : code.replace(/_/g, " ");
};

export const KIND: Record<string, [string, string, string]> = {
  // label, colour, short mark for the map legend
  hospital: ["مستشفى", "#c62f2f", "H"], phc: ["مركز صحي", "#0f7c78", "P"], clinic: ["عيادة", "#2f6fb3", "C"],
  lab: ["مختبر", "#7a52b3", "L"], imaging: ["مركز أشعة", "#b36b00", "X"], pharmacy: ["صيدلية", "#3c8d3c", "R"],
  emergency: ["إسعاف وطوارئ", "#8a1c1c", "E"],
};

export const GOV_AR: Record<string, string> = {
  Duhok: "دهوك", Erbil: "أربيل", Sulaymaniyah: "السليمانية", Halabja: "حلبجة", Nineveh: "نينوى", Saladin: "صلاح الدين",
  Kirkuk: "كركوك", Diyala: "ديالى", Anbar: "الأنبار", Baghdad: "بغداد", Wasit: "واسط", Karbala: "كربلاء", Babil: "بابل",
  Qadisiyyah: "القادسية", Maysan: "ميسان", Najaf: "النجف", Muthanna: "المثنى", "Dhi Qar": "ذي قار", Basra: "البصرة",
};
export const govName = (g: string | null | undefined) => (g ? (getLang() === "en" ? g : GOV_AR[g] ?? g) : "");

export const STATE: Record<string, [string, string]> = {
  pending: ["قيد مراجعة الوثائق", "amber"],
  documents_verified: ["تم التحقق من الوثائق", "blue"],
  professionally_approved: ["تمت الموافقة المهنية", "teal"],
  active: ["مفعّل", "green"],
  suspended: ["موقوف", "red"],
  expired: ["انتهت صلاحية وثيقة", "red"],
  revoked: ["ملغى", "gray"],
};

export const DOC_KIND: Record<string, string> = {
  moh_letter: "كتاب رسمي من وزارة الصحة", qualification: "الشهادة", specialty_certificate: "شهادة الاختصاص",
  practice_license: "إجازة ممارسة المهنة", syndicate_membership: "هوية النقابة", employment_letter: "كتاب تعيين",
};

// Weekday numbers follow the server: Monday=0 ... Sunday=6.
export const WEEKDAYS: [number, string][] = [[5, "السبت"], [6, "الأحد"], [0, "الاثنين"], [1, "الثلاثاء"],
  [2, "الأربعاء"], [3, "الخميس"], [4, "الجمعة"]];

const TZ = "Asia/Baghdad";
const loc = () => (getLang() === "en" ? "en-GB" : "ar-IQ-u-nu-latn");
export const fmtSlot = (s: string) => new Date(s).toLocaleTimeString(loc(), { timeZone: TZ, hour: "2-digit", minute: "2-digit" });
export const fmtDay = (s: string) => new Date(s).toLocaleDateString(loc(), { timeZone: TZ, weekday: "long", day: "numeric", month: "numeric" });
export const dayKey = (s: string) => new Date(s).toLocaleDateString("en-CA", { timeZone: TZ });

/** Open turn-by-turn directions in the phone's maps app or the browser. */
export function openDirections(d: { web: string; geo: string } | null | undefined) {
  if (!d) return;
  if (Capacitor.getPlatform() === "android") window.location.href = d.geo;
  else window.open(d.web, "_blank");
}

export interface Rating { count: number; shown: boolean; overall: number | null; courtesy: number | null;
  explanation: number | null; waiting: number | null; service: number | null; min_shown: number }
