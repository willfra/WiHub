import crypto from "crypto";

export const MAX_TELEMETRY_BODY_BYTES = 128 * 1024;
export const MAX_EVENTS_PER_BATCH = 50;
export const MAX_STACKTRACE_CHARS = 16 * 1024;

export const ALLOWED_SUBTITLE_MODES = ["none", "embedded", "external"] as const;
export type SubtitleMode = (typeof ALLOWED_SUBTITLE_MODES)[number];

export const ALLOWED_MISSING_SOURCE_REASONS = [
  "zero_sources",
  "torrent_only",
  "cam_only",
  "no_digital_yet",
  "addon_timeout",
  "all_sources_failed",
  "live_all_failed",
] as const;

export const ALLOWED_SOURCE_HEALTH_KINDS = [
  "addon_catalog",
  "addon_stream",
  "stream_mirror",
  "iptv_playlist",
  "iptv_channel",
  "trailer",
  "subtitles",
  "credits",
] as const;

export const ALLOWED_CRASH_KINDS = ["crash", "anr", "lmk"] as const;

const PRIVATE_IPV4_RE =
  /^(10\.|127\.|169\.254\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|0\.0\.0\.0)/;

export function isPrivateOrLocalHost(host: string): boolean {
  const lower = host.trim().toLowerCase();
  if (!lower) return true;
  if (lower === "localhost" || lower.endsWith(".local") || lower.endsWith(".lan") || lower.endsWith(".internal")) {
    return true;
  }
  if (PRIVATE_IPV4_RE.test(lower)) return true;
  if (lower === "::1" || lower.startsWith("fe80:") || lower.startsWith("fc") || lower.startsWith("fd")) {
    return true;
  }
  return false;
}

/**
 * Extracts only a safe, public hostname (no credentials, path, query params or private LAN IPs).
 * User-private or local hosts collapse strictly to "custom_host".
 */
export function extractSafeHost(
  raw: unknown,
  options?: { isUserCustom?: boolean }
): string {
  if (options?.isUserCustom) return "custom_host";
  if (typeof raw !== "string") return "";
  const trimmed = raw.trim();
  if (!trimmed) return "";
  if (trimmed.toLowerCase() === "custom_host") return "custom_host";

  // Bare known addon/server token without protocol or slash (e.g. "fenixflix", "crown")
  if (/^[a-z0-9][a-z0-9._-]{0,119}$/i.test(trimmed) && !trimmed.includes("@")) {
    const lower = trimmed.toLowerCase();
    return isPrivateOrLocalHost(lower) ? "custom_host" : lower;
  }

  try {
    const candidate = /^https?:\/\//i.test(trimmed) ? trimmed : `https://${trimmed}`;
    const parsed = new URL(candidate);
    const hostname = parsed.hostname.toLowerCase().replace(/^\[|\]$/g, "");
    if (!hostname) return "";
    if (isPrivateOrLocalHost(hostname)) return "custom_host";
    return hostname.slice(0, 120);
  } catch {
    return "";
  }
}

export function normalizeSubtitleMode(raw: unknown): SubtitleMode {
  const val = typeof raw === "string" ? raw.trim().toLowerCase() : "";
  if (val === "embedded" || val === "external") return val;
  return "none";
}

export function clampInt(
  raw: unknown,
  min: number,
  max: number
): number | null {
  if (raw === null || raw === undefined || raw === "") return null;
  const n = Number(raw);
  if (!Number.isFinite(n)) return null;
  return Math.max(min, Math.min(max, Math.round(n)));
}

export function clampText(raw: unknown, maxLen: number): string {
  if (typeof raw !== "string") return "";
  return raw.trim().slice(0, maxLen);
}

export function sanitizeOccurredAt(raw: unknown, nowMs: number = Date.now()): string {
  const parsed =
    typeof raw === "number"
      ? raw
      : typeof raw === "string" && raw.trim()
      ? Date.parse(raw)
      : NaN;
  if (!Number.isFinite(parsed)) return new Date(nowMs).toISOString();
  // Guard against wild clock skew (allow up to 14 days in the past, 10 min in the future)
  const minMs = nowMs - 14 * 24 * 60 * 60 * 1000;
  const maxMs = nowMs + 10 * 60 * 1000;
  const clamped = Math.max(minMs, Math.min(maxMs, parsed));
  return new Date(clamped).toISOString();
}

export function computeCrashFingerprint(params: {
  kind: string;
  exceptionClass: string;
  stacktrace: string;
}): string {
  const lines = params.stacktrace
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => l.startsWith("at "));

  const appFrames = lines.filter((l) => l.includes("com.wihub.")).slice(0, 3);
  const keyFrames = (appFrames.length > 0 ? appFrames : lines.slice(0, 3)).map((l) =>
    // Strip volatile line numbers if needed? Keep file:line for precision across builds
    l.replace(/\$\d+/g, "$")
  );

  const seed = `${params.kind.toLowerCase()}|${params.exceptionClass.trim()}|${keyFrames.join("|")}`;
  return crypto.createHash("sha256").update(seed, "utf8").digest("hex").slice(0, 32);
}

// ============================================================================
// Lightweight in-memory sliding-window rate limiter per device_id
// ============================================================================

interface DeviceRateBucket {
  windowStartMs: number;
  requests: number;
  events: number;
}

const RATE_WINDOW_MS = 5 * 60 * 1000; // 5 minutes
const MAX_REQUESTS_PER_WINDOW = 15;
const MAX_EVENTS_PER_WINDOW = 300;
const MAX_TRACKED_DEVICES = 5000;

const deviceRateBuckets = new Map<string, DeviceRateBucket>();

export function checkDeviceTelemetryRateLimit(
  deviceId: string,
  incomingEvents: number,
  nowMs: number = Date.now()
): { allowed: boolean; retryAfterSec: number; reason?: string } {
  if (deviceRateBuckets.size > MAX_TRACKED_DEVICES) {
    for (const [k, v] of deviceRateBuckets.entries()) {
      if (nowMs - v.windowStartMs > RATE_WINDOW_MS) {
        deviceRateBuckets.delete(k);
      }
    }
  }

  let bucket = deviceRateBuckets.get(deviceId);
  if (!bucket || nowMs - bucket.windowStartMs >= RATE_WINDOW_MS) {
    bucket = { windowStartMs: nowMs, requests: 0, events: 0 };
  }

  const nextRequests = bucket.requests + 1;
  const nextEvents = bucket.events + Math.max(1, incomingEvents);

  if (nextRequests > MAX_REQUESTS_PER_WINDOW) {
    const retryAfterSec = Math.max(1, Math.ceil((bucket.windowStartMs + RATE_WINDOW_MS - nowMs) / 1000));
    return { allowed: false, retryAfterSec, reason: "requests_limit" };
  }
  if (nextEvents > MAX_EVENTS_PER_WINDOW) {
    const retryAfterSec = Math.max(1, Math.ceil((bucket.windowStartMs + RATE_WINDOW_MS - nowMs) / 1000));
    return { allowed: false, retryAfterSec, reason: "events_limit" };
  }

  bucket.requests = nextRequests;
  bucket.events = nextEvents;
  deviceRateBuckets.set(deviceId, bucket);
  return { allowed: true, retryAfterSec: 0 };
}

export function resetTelemetryRateLimitForTests(): void {
  deviceRateBuckets.clear();
}

// ============================================================================
// R8 / ProGuard Mapping Filter & Pure-TS Stacktrace Retrace
// ============================================================================

const CRITICAL_MAPPING_PREFIXES = [
  "com.wihub.",
  "androidx.media3.",
  "okhttp3.",
  "coil.",
  "kotlinx.coroutines.",
];

/**
 * Filters a large R8 mapping.txt down to com.wihub.* and critical runtime libraries
 * so uploads stay well below Vercel's 4.5 MB serverless payload limit.
 */
export function filterR8MappingText(rawMapping: string): {
  filteredText: string;
  keptClasses: number;
  totalClasses: number;
} {
  const lines = rawMapping.split(/\r?\n/);
  const out: string[] = [];
  let keepCurrent = false;
  let totalClasses = 0;
  let keptClasses = 0;

  for (const line of lines) {
    if (!line || line.startsWith("#")) continue;
    if (!line.startsWith(" ") && !line.startsWith("\t") && line.includes(" -> ") && line.endsWith(":")) {
      totalClasses += 1;
      const origClass = line.split(" -> ")[0].trim();
      keepCurrent = CRITICAL_MAPPING_PREFIXES.some((prefix) => origClass.startsWith(prefix));
      if (keepCurrent) {
        keptClasses += 1;
        out.push(line);
      }
    } else if (keepCurrent) {
      out.push(line);
    }
  }

  return {
    filteredText: out.join("\n"),
    keptClasses,
    totalClasses,
  };
}

interface RetraceMethodEntry {
  obfStart: number;
  obfEnd: number;
  origMethod: string;
  origStart: number;
}

interface RetraceClassEntry {
  origClass: string;
  methods: Map<string, RetraceMethodEntry[]>;
}

function parseMappingForRetrace(mappingText: string): Map<string, RetraceClassEntry> {
  const byObfClass = new Map<string, RetraceClassEntry>();
  let current: RetraceClassEntry | null = null;

  for (const rawLine of mappingText.split(/\r?\n/)) {
    if (!rawLine || rawLine.startsWith("#")) continue;
    if (!rawLine.startsWith(" ") && !rawLine.startsWith("\t")) {
      const m = /^(.+?)\s+->\s+(.+?):$/.exec(rawLine.trim());
      if (m) {
        current = { origClass: m[1].trim(), methods: new Map() };
        byObfClass.set(m[2].trim(), current);
      } else {
        current = null;
      }
      continue;
    }

    if (!current) continue;
    // Standard R8 method line:
    //   12:24:void foo.bar(int):101:113 -> a
    //   12:24:void foo.bar(int):101 -> a
    //   void foo.bar(int) -> a
    const trimmed = rawLine.trim();
    const mm = /^(?:(\d+):(\d+):)?[^\s]+\s+([^\s(]+)\([^)]*\)(?::(\d+)(?::\d+)?)?\s+->\s+([^\s]+)$/.exec(
      trimmed
    );
    if (!mm) continue;

    const obfStart = mm[1] ? Number(mm[1]) : 0;
    const obfEnd = mm[2] ? Number(mm[2]) : obfStart;
    const origMethod = mm[3];
    const origStart = mm[4] ? Number(mm[4]) : obfStart;
    const obfMethod = mm[5];

    const list = current.methods.get(obfMethod) ?? [];
    list.push({ obfStart, obfEnd, origMethod, origStart });
    current.methods.set(obfMethod, list);
  }

  return byObfClass;
}

/**
 * Pure TypeScript R8/ProGuard stacktrace retrace helper for the /admin Stability view.
 */
export function retraceStacktrace(stacktrace: string, mappingText: string): string {
  if (!stacktrace.trim() || !mappingText.trim()) return stacktrace;
  const byObfClass = parseMappingForRetrace(mappingText);
  if (byObfClass.size === 0) return stacktrace;

  const frameRe = /^(\s*at\s+)([a-zA-Z0-9_.$]+)\.([a-zA-Z0-9_$<>]+)\(([^:()]*)(?::(\d+))?\)(.*)$/;

  return stacktrace
    .split(/\r?\n/)
    .map((line) => {
      const match = frameRe.exec(line);
      if (!match) return line;
      const [, prefix, obfClass, obfMethod, sourceFile, lineStr, suffix] = match;
      const cls = byObfClass.get(obfClass);
      if (!cls) return line;

      const lineNum = lineStr ? Number(lineStr) : 0;
      const candidates = cls.methods.get(obfMethod) ?? [];
      let chosen: RetraceMethodEntry | undefined;
      if (lineNum > 0) {
        chosen = candidates.find((c) => c.obfStart > 0 && lineNum >= c.obfStart && lineNum <= c.obfEnd);
      }
      if (!chosen && candidates.length > 0) {
        chosen = candidates[0];
      }

      const resolvedMethod = chosen ? chosen.origMethod : obfMethod;
      const resolvedLine =
        chosen && lineNum > 0 && chosen.obfStart > 0
          ? chosen.origStart + (lineNum - chosen.obfStart)
          : lineNum;
      const simpleFile = cls.origClass.split(".").pop()?.split("$")[0] ?? sourceFile;
      const filePart = resolvedLine > 0 ? `${simpleFile}.kt:${resolvedLine}` : `${simpleFile}.kt`;
      return `${prefix}${cls.origClass}.${resolvedMethod}(${filePart})${suffix}`;
    })
    .join("\n");
}

// ============================================================================
// Telemetry Batch Validation & Sanitization
// ============================================================================

export interface SanitizedHardwareCaps {
  deviceRamMb: number | null;
  isLowRam: boolean | null;
  androidApi: number | null;
  supports4k: boolean | null;
  codecCaps: Record<string, unknown> | null;
  diagnosticsEnabled: boolean | null;
}

export interface SanitizedTelemetryEvent {
  eventType: string;
  occurredAt: string;
  payload: Record<string, unknown>;
}

export interface SanitizedTelemetryBatch {
  appVersion: string;
  versionCode: number | null;
  deviceName: string;
  hardwareCaps: SanitizedHardwareCaps | null;
  events: SanitizedTelemetryEvent[];
}

function sanitizeJsonValue(val: unknown, depth = 0): unknown {
  if (depth > 4) return null;
  if (val === null || val === undefined) return null;
  if (typeof val === "boolean") return val;
  if (typeof val === "number") return Number.isFinite(val) ? val : null;
  if (typeof val === "string") {
    // Strip any embedded URL credentials/query params if a string looks like an HTTP URL
    if (/^https?:\/\//i.test(val.trim())) {
      return extractSafeHost(val);
    }
    return val.slice(0, 500);
  }
  if (Array.isArray(val)) {
    return val.slice(0, 20).map((item) => sanitizeJsonValue(item, depth + 1));
  }
  if (typeof val === "object") {
    const out: Record<string, unknown> = {};
    const entries = Object.entries(val as Record<string, unknown>).slice(0, 40);
    for (const [k, v] of entries) {
      const cleanKey = k.slice(0, 64);
      // Never accept PII-like keys in technical payloads
      if (/^(email|password|token|authorization|cookie|secret|ip)$/i.test(cleanKey)) {
        continue;
      }
      out[cleanKey] = sanitizeJsonValue(v, depth + 1);
    }
    return out;
  }
  return null;
}

export function sanitizeTelemetryBatch(rawBody: unknown, nowMs: number = Date.now()): SanitizedTelemetryBatch {
  const body = (rawBody && typeof rawBody === "object" ? rawBody : {}) as Record<string, unknown>;
  const appVersion = clampText(body.appVersion, 24);
  const versionCode = clampInt(body.versionCode, 1, 10_000_000);
  const deviceName = clampText(body.deviceName, 60);

  let hardwareCaps: SanitizedHardwareCaps | null = null;
  if (body.hardwareCaps && typeof body.hardwareCaps === "object") {
    const hc = body.hardwareCaps as Record<string, unknown>;
    const rawCodecs = hc.codecCaps && typeof hc.codecCaps === "object" ? (sanitizeJsonValue(hc.codecCaps) as Record<string, unknown>) : null;
    hardwareCaps = {
      deviceRamMb: clampInt(hc.deviceRamMb, 128, 131_072),
      isLowRam: typeof hc.isLowRam === "boolean" ? hc.isLowRam : null,
      androidApi: clampInt(hc.androidApi, 21, 99),
      supports4k: typeof hc.supports4k === "boolean" ? hc.supports4k : null,
      codecCaps: rawCodecs,
      diagnosticsEnabled: typeof hc.diagnosticsEnabled === "boolean" ? hc.diagnosticsEnabled : null,
    };
  }

  const rawEvents = Array.isArray(body.events) ? body.events.slice(0, MAX_EVENTS_PER_BATCH) : [];
  const events: SanitizedTelemetryEvent[] = [];

  for (const item of rawEvents) {
    if (!item || typeof item !== "object") continue;
    const ev = item as Record<string, unknown>;
    const eventType = clampText(ev.eventType ?? ev.type, 48).toLowerCase();
    if (!eventType || !/^[a-z0-9_.-]+$/.test(eventType)) continue;
    const occurredAt = sanitizeOccurredAt(ev.occurredAt ?? ev.occurredAtMs, nowMs);
    const rawPayload =
      ev.payload && typeof ev.payload === "object" ? (ev.payload as Record<string, unknown>) : {};

    // Preserve up to 16KB for stacktrace on crash events; sanitize everything else
    let cleanPayload: Record<string, unknown>;
    if (eventType === "crash_report") {
      const stacktrace = clampText(rawPayload.stacktrace, MAX_STACKTRACE_CHARS);
      const rest = { ...rawPayload };
      delete rest.stacktrace;
      cleanPayload = {
        ...(sanitizeJsonValue(rest) as Record<string, unknown>),
        stacktrace,
      };
    } else {
      cleanPayload = sanitizeJsonValue(rawPayload) as Record<string, unknown>;
    }

    events.push({ eventType, occurredAt, payload: cleanPayload });
  }

  return { appVersion, versionCode, deviceName, hardwareCaps, events };
}
