import { ensureOnboardingSchema, getSql } from "./db";
import { isValidWallpaperId } from "./wallpapers";

export type WallpaperMode = "auto" | "fixed";

export const MIN_UI_SCALE_PERCENT = 85;
export const MAX_UI_SCALE_PERCENT = 120;
export const DEFAULT_UI_SCALE_PERCENT = 100;
export const MAX_ADDON_URLS = 10;

export interface TvPreferences {
  // Canonical onboarding keys
  weatherCity: string;
  weatherLat: number | null;
  weatherLon: number | null;
  weatherAuto: boolean;
  wallpaperMode: WallpaperMode;
  wallpaperId: string;
  uiScalePercent: number;
  m3uUrl: string;
  m3uName: string;
  epgUrl: string;
  addonUrls: string[];
  // Backward-compatible aliases consumed by existing Android TV versions
  cityName: string;
  latitude: number | null;
  longitude: number | null;
}

export interface RawTvPreferencesInput {
  weatherCity?: unknown;
  cityName?: unknown;
  weatherLat?: unknown;
  latitude?: unknown;
  weatherLon?: unknown;
  longitude?: unknown;
  weatherAuto?: unknown;
  autoLocation?: unknown;
  wallpaperMode?: unknown;
  wallpaperId?: unknown;
  uiScalePercent?: unknown;
  m3uUrl?: unknown;
  m3uName?: unknown;
  epgUrl?: unknown;
  addonUrls?: unknown;
}

export const DEFAULT_TV_PREFERENCES: TvPreferences = {
  weatherCity: "",
  weatherLat: null,
  weatherLon: null,
  weatherAuto: true,
  wallpaperMode: "auto",
  wallpaperId: "auto",
  uiScalePercent: DEFAULT_UI_SCALE_PERCENT,
  m3uUrl: "",
  m3uName: "",
  epgUrl: "",
  addonUrls: [],
  cityName: "",
  latitude: null,
  longitude: null,
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function sanitizeText(raw: unknown, maxLen: number): string {
  if (typeof raw !== "string") return "";
  return raw.trim().slice(0, maxLen);
}

export function sanitizeHttpUrl(raw: unknown, maxLen = 500): string {
  if (typeof raw !== "string") return "";
  const trimmed = raw.trim();
  if (!/^https?:\/\/\S+$/i.test(trimmed)) return "";
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") return "";
    return trimmed.slice(0, maxLen);
  } catch {
    return "";
  }
}

export function sanitizeUiScalePercent(raw: unknown, fallback = DEFAULT_UI_SCALE_PERCENT): number {
  const num =
    typeof raw === "number"
      ? raw
      : typeof raw === "string" && raw.trim() !== ""
      ? Number(raw.trim())
      : NaN;
  if (!Number.isFinite(num)) return fallback;
  return Math.max(MIN_UI_SCALE_PERCENT, Math.min(MAX_UI_SCALE_PERCENT, Math.round(num)));
}

function parseCoordinate(raw: unknown, min: number, max: number): number | null {
  const num =
    typeof raw === "number"
      ? raw
      : typeof raw === "string" && raw.trim() !== ""
      ? Number(raw.trim())
      : NaN;
  if (!Number.isFinite(num) || num < min || num > max) return null;
  return Number(num.toFixed(6));
}

export function sanitizeAddonUrls(raw: unknown): string[] {
  const items: unknown[] = Array.isArray(raw)
    ? raw
    : typeof raw === "string"
    ? raw.split(/[\r\n,]+/)
    : [];

  const seen = new Set<string>();
  const out: string[] = [];

  for (const item of items) {
    const url = sanitizeHttpUrl(item, 500);
    if (!url) continue;
    const key = url.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    out.push(url);
    if (out.length >= MAX_ADDON_URLS) break;
  }

  return out;
}

function buildNormalized(fields: {
  weatherCity: string;
  weatherLat: number | null;
  weatherLon: number | null;
  weatherAuto: boolean;
  wallpaperMode: WallpaperMode;
  wallpaperId: string;
  uiScalePercent: number;
  m3uUrl: string;
  m3uName: string;
  epgUrl: string;
  addonUrls: string[];
}): TvPreferences {
  const validWallId = isValidWallpaperId(fields.wallpaperId) ? fields.wallpaperId : "auto";
  const resolvedWallMode: WallpaperMode =
    fields.wallpaperMode === "auto" || validWallId === "auto" ? "auto" : "fixed";
  const resolvedWallId = resolvedWallMode === "auto" ? "auto" : validWallId;

  const hasValidCoordPair = fields.weatherLat !== null && fields.weatherLon !== null;
  const lat = fields.weatherAuto || !hasValidCoordPair ? null : fields.weatherLat;
  const lon = fields.weatherAuto || !hasValidCoordPair ? null : fields.weatherLon;
  const city = fields.weatherAuto ? "" : fields.weatherCity;

  return {
    weatherCity: city,
    weatherLat: lat,
    weatherLon: lon,
    weatherAuto: fields.weatherAuto,
    wallpaperMode: resolvedWallMode,
    wallpaperId: resolvedWallId,
    uiScalePercent: sanitizeUiScalePercent(fields.uiScalePercent, DEFAULT_UI_SCALE_PERCENT),
    m3uUrl: fields.m3uUrl,
    m3uName: fields.m3uUrl ? fields.m3uName : "",
    epgUrl: fields.epgUrl,
    addonUrls: fields.addonUrls,
    cityName: city,
    latitude: lat,
    longitude: lon,
  };
}

export function sanitizeTvPreferences(raw: unknown): TvPreferences {
  if (!isRecord(raw)) {
    return { ...DEFAULT_TV_PREFERENCES, addonUrls: [] };
  }

  const input = raw as RawTvPreferencesInput;

  const rawAuto =
    typeof input.weatherAuto === "boolean"
      ? input.weatherAuto
      : typeof input.autoLocation === "boolean"
      ? input.autoLocation
      : undefined;

  const weatherCity = sanitizeText(input.weatherCity ?? input.cityName, 80);
  const weatherLat = parseCoordinate(input.weatherLat ?? input.latitude, -90, 90);
  const weatherLon = parseCoordinate(input.weatherLon ?? input.longitude, -180, 180);

  // If weatherAuto was not explicitly specified, default to false when a city was supplied, else true.
  const weatherAuto = rawAuto !== undefined ? rawAuto : weatherCity === "";

  const rawWallId = sanitizeText(input.wallpaperId, 40);
  const rawWallMode = sanitizeText(input.wallpaperMode, 16).toLowerCase();
  const wallpaperId = isValidWallpaperId(rawWallId) ? rawWallId : "auto";
  const wallpaperMode: WallpaperMode =
    rawWallMode === "auto"
      ? "auto"
      : rawWallMode === "fixed" && wallpaperId !== "auto"
      ? "fixed"
      : wallpaperId === "auto"
      ? "auto"
      : "fixed";

  const m3uUrl = sanitizeHttpUrl(input.m3uUrl, 500);
  const m3uName = sanitizeText(input.m3uName, 80);
  const epgUrl = sanitizeHttpUrl(input.epgUrl, 500);
  const addonUrls = sanitizeAddonUrls(input.addonUrls);

  return buildNormalized({
    weatherCity,
    weatherLat,
    weatherLon,
    weatherAuto,
    wallpaperMode,
    wallpaperId,
    uiScalePercent: sanitizeUiScalePercent(input.uiScalePercent, DEFAULT_UI_SCALE_PERCENT),
    m3uUrl,
    m3uName,
    epgUrl,
    addonUrls,
  });
}

export function hasAnyPreferenceField(raw: unknown): boolean {
  if (!isRecord(raw)) return false;
  return Object.keys(raw).some((key) => raw[key] !== undefined);
}

/**
 * Merges incoming onboarding preferences with previously saved account preferences.
 * - When `useSavedPreferences` is true, saved values are preserved unless overridden by a non-empty incoming value.
 * - When `useSavedPreferences` is false/omitted, explicit incoming fields win (including clearing optional fields),
 *   while omitted (`undefined`) fields fall back to `saved`.
 * - If the city changed without new valid coordinates, stale saved coordinates are cleared so geocoding can resolve them.
 */
export function mergeTvPreferences(
  saved: TvPreferences | null,
  incomingRaw: unknown,
  options?: { useSavedPreferences?: boolean }
): TvPreferences {
  const base = saved ? sanitizeTvPreferences(saved) : { ...DEFAULT_TV_PREFERENCES, addonUrls: [] };

  if (!isRecord(incomingRaw) || !hasAnyPreferenceField(incomingRaw)) {
    return base;
  }

  const raw = incomingRaw as Record<string, unknown>;
  const preferSavedOnEmpty = Boolean(options?.useSavedPreferences && saved);

  const hasAuto = typeof raw.weatherAuto === "boolean" || typeof raw.autoLocation === "boolean";
  const hasCity = raw.weatherCity !== undefined || raw.cityName !== undefined;
  const hasLat = raw.weatherLat !== undefined || raw.latitude !== undefined;
  const hasLon = raw.weatherLon !== undefined || raw.longitude !== undefined;

  const incomingCity = sanitizeText(raw.weatherCity ?? raw.cityName, 80);
  const incomingLat = parseCoordinate(raw.weatherLat ?? raw.latitude, -90, 90);
  const incomingLon = parseCoordinate(raw.weatherLon ?? raw.longitude, -180, 180);

  let weatherAuto = base.weatherAuto;
  if (hasAuto) {
    weatherAuto = Boolean(raw.weatherAuto ?? raw.autoLocation);
  } else if (hasCity && incomingCity !== "") {
    weatherAuto = false;
  }

  let weatherCity = base.weatherCity;
  let weatherLat = base.weatherLat;
  let weatherLon = base.weatherLon;

  if (weatherAuto) {
    weatherCity = "";
    weatherLat = null;
    weatherLon = null;
  } else {
    const cityChanged =
      hasCity &&
      (!preferSavedOnEmpty || incomingCity !== "") &&
      incomingCity.toLowerCase() !== base.weatherCity.toLowerCase();

    if (hasCity && (!preferSavedOnEmpty || incomingCity !== "")) {
      weatherCity = incomingCity;
    }

    if (incomingLat !== null && incomingLon !== null) {
      weatherLat = incomingLat;
      weatherLon = incomingLon;
    } else if (cityChanged) {
      // Never retain old city's coordinates when user picked a different city
      weatherLat = null;
      weatherLon = null;
    } else if (!preferSavedOnEmpty && (hasLat || hasLon) && (incomingLat === null || incomingLon === null)) {
      weatherLat = null;
      weatherLon = null;
    }
  }

  let wallpaperId = base.wallpaperId;
  let wallpaperMode = base.wallpaperMode;
  const rawWallId = sanitizeText(raw.wallpaperId, 40);
  const rawWallMode = sanitizeText(raw.wallpaperMode, 16).toLowerCase();

  if (raw.wallpaperMode !== undefined && (rawWallMode === "auto" || rawWallMode === "fixed")) {
    if (rawWallMode === "auto") {
      wallpaperMode = "auto";
      wallpaperId = "auto";
    } else if (rawWallId && isValidWallpaperId(rawWallId) && rawWallId !== "auto") {
      wallpaperMode = "fixed";
      wallpaperId = rawWallId;
    } else if (base.wallpaperId !== "auto") {
      wallpaperMode = "fixed";
      wallpaperId = base.wallpaperId;
    }
  } else if (raw.wallpaperId !== undefined && (!preferSavedOnEmpty || rawWallId !== "")) {
    if (isValidWallpaperId(rawWallId)) {
      wallpaperId = rawWallId;
      wallpaperMode = rawWallId === "auto" ? "auto" : "fixed";
    }
  }

  let uiScalePercent = base.uiScalePercent;
  if (raw.uiScalePercent !== undefined && raw.uiScalePercent !== null && raw.uiScalePercent !== "") {
    uiScalePercent = sanitizeUiScalePercent(raw.uiScalePercent, base.uiScalePercent);
  }

  let m3uUrl = base.m3uUrl;
  if (raw.m3uUrl !== undefined) {
    const clean = sanitizeHttpUrl(raw.m3uUrl, 500);
    if (!preferSavedOnEmpty || clean !== "") {
      m3uUrl = clean;
    }
  }

  let m3uName = base.m3uName;
  if (raw.m3uName !== undefined) {
    const clean = sanitizeText(raw.m3uName, 80);
    if (!preferSavedOnEmpty || clean !== "") {
      m3uName = clean;
    }
  }

  let epgUrl = base.epgUrl;
  if (raw.epgUrl !== undefined) {
    const clean = sanitizeHttpUrl(raw.epgUrl, 500);
    if (!preferSavedOnEmpty || clean !== "") {
      epgUrl = clean;
    }
  }

  let addonUrls = base.addonUrls;
  if (raw.addonUrls !== undefined) {
    const clean = sanitizeAddonUrls(raw.addonUrls);
    if (!preferSavedOnEmpty || clean.length > 0) {
      addonUrls = clean;
    }
  }

  return buildNormalized({
    weatherCity,
    weatherLat,
    weatherLon,
    weatherAuto,
    wallpaperMode,
    wallpaperId,
    uiScalePercent,
    m3uUrl,
    m3uName,
    epgUrl,
    addonUrls,
  });
}

export interface GeocodedCityResult {
  name: string;
  admin1?: string;
  country?: string;
  lat: number;
  lon: number;
}

/**
 * Server-side geocoding fallback via Open-Meteo Geocoding API (3s timeout, silent null on failure).
 */
export async function geocodeCityOpenMeteo(
  cityName: string,
  fetchImpl: typeof fetch = fetch,
  timeoutMs = 3000
): Promise<GeocodedCityResult | null> {
  const clean = cityName.trim();
  if (clean.length < 2) return null;

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const url = `https://geocoding-api.open-meteo.com/v1/search?name=${encodeURIComponent(clean)}&count=1&language=pt&format=json`;
    const res = await fetchImpl(url, {
      method: "GET",
      headers: { Accept: "application/json" },
      signal: controller.signal,
      cache: "no-store",
    });
    if (!res.ok) return null;
    const data = (await res.json()) as {
      results?: Array<{
        name?: string;
        admin1?: string;
        country?: string;
        latitude?: number;
        longitude?: number;
      }>;
    };
    const hit = data.results?.[0];
    if (!hit) return null;
    const lat = parseCoordinate(hit.latitude, -90, 90);
    const lon = parseCoordinate(hit.longitude, -180, 180);
    if (lat === null || lon === null) return null;
    return {
      name: typeof hit.name === "string" && hit.name.trim() ? hit.name.trim() : clean,
      admin1: typeof hit.admin1 === "string" ? hit.admin1.trim() : undefined,
      country: typeof hit.country === "string" ? hit.country.trim() : undefined,
      lat,
      lon,
    };
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

export async function resolveWeatherCoordinatesIfNeeded(
  prefs: TvPreferences,
  fetchImpl: typeof fetch = fetch
): Promise<TvPreferences> {
  if (prefs.weatherAuto || !prefs.weatherCity) return prefs;
  if (prefs.weatherLat !== null && prefs.weatherLon !== null) return prefs;

  const geocoded = await geocodeCityOpenMeteo(prefs.weatherCity, fetchImpl, 3000);
  if (!geocoded) return prefs;

  return {
    ...prefs,
    weatherLat: geocoded.lat,
    weatherLon: geocoded.lon,
    latitude: geocoded.lat,
    longitude: geocoded.lon,
  };
}

export async function getUserTvPreferences(
  userId: string
): Promise<{ config: TvPreferences; updatedAt: string } | null> {
  const sql = getSql();
  await ensureOnboardingSchema(sql);
  const rows = await sql`
    SELECT config_json, updated_at
    FROM user_tv_preferences
    WHERE user_id = ${userId}
    LIMIT 1
  `;
  if (rows.length === 0) return null;
  return {
    config: sanitizeTvPreferences(rows[0].config_json),
    updatedAt: String(rows[0].updated_at ?? ""),
  };
}

export async function upsertUserTvPreferences(
  userId: string,
  prefs: TvPreferences
): Promise<TvPreferences> {
  const sql = getSql();
  await ensureOnboardingSchema(sql);
  const clean = sanitizeTvPreferences(prefs);
  await sql`
    INSERT INTO user_tv_preferences (user_id, config_json, updated_at)
    VALUES (${userId}, ${JSON.stringify(clean)}::jsonb, NOW())
    ON CONFLICT (user_id) DO UPDATE
    SET config_json = EXCLUDED.config_json,
        updated_at = NOW()
  `;
  return clean;
}
