// Thin client for the SSBN server API.
import { getLang } from "./i18n";

const SERVER_KEY = "ssbn.server";
export const DEFAULT_SERVER = "http://127.0.0.1:8000";

export function serverUrl(): string {
  return (localStorage.getItem(SERVER_KEY) || DEFAULT_SERVER).replace(/\/+$/, "");
}
export function setServerUrl(url: string) {
  localStorage.setItem(SERVER_KEY, url.trim());
}

let token: string | null = null;
export function setToken(t: string | null) {
  token = t;
}

export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string, public data: any) {
    super(message);
  }
}

export async function api<T = any>(path: string, opts: { method?: string; body?: unknown } = {}): Promise<T> {
  let res: Response;
  try {
    res = await fetch(serverUrl() + path, {
      method: opts.method || (opts.body !== undefined ? "POST" : "GET"),
      headers: {
        "Content-Type": "application/json",
        "Accept-Language": getLang(),
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
      body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined,
    });
  } catch {
    throw new ApiError(0, "network", "", null);
  }
  const text = await res.text();
  const data = text ? JSON.parse(text) : null;
  if (!res.ok) {
    const e = data?.error || {};
    throw new ApiError(res.status, e.code || "error", e.message || res.statusText, e);
  }
  return data as T;
}

// ------------------------------------------------------------------ types --

export interface Portal {
  role: string;
  assignment_id: string | null;
  specialty?: string | null;
  facility_name?: string | null;
  usable: boolean;
}
export interface Me {
  person_id: string;
  health_id: string;
  name_ar: string;
  verification_level: string;
  active_portal: { role: string; assignment_id: string | null; facility_id: string | null };
  portals: Portal[];
  wards: { person_id: string; health_id: string; name_ar: string; relationship: string }[];
}
export interface Patient {
  id: string;
  health_id: string;
  name_ar: string;
  name_latin: string | null;
  sex: string;
  birth_date: string | null;
  governorate: string | null;
  verification_level: string;
  identity_basis: string;
  registration_channel: string;
  primary_facility_id: string | null;
}
export interface Observation {
  id: string;
  category: string;
  code: string;
  display: string;
  value_number: number | null;
  value_text: string | null;
  unit: string | null;
  reference_range: string | null;
  interpretation: string | null;
  effective_at: string;
  released_at: string | null;
  critical: boolean;
  critical_ack_at: string | null;
  status: string;
}
export interface PatientRecord {
  patient: Patient;
  encounters: any[];
  conditions: any[];
  allergies: any[];
  medications: any[];
  immunizations: any[];
  observations: Observation[];
}
export interface SafetyAlert {
  kind: string;
  severity: string;
  with_item: string;
  message_en: string;
  message_ar: string;
  source: string;
  updated: string;
}
