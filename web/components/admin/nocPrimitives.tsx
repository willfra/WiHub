"use client";

import React from "react";

export type AdminRangeKey = "24h" | "7d" | "30d";
export type NocTabId = "overview" | "player" | "sources" | "stability" | "business" | "ops";
export type PollIntervalSec = 0 | 5 | 15 | 30;
export type LedStatus = "ok" | "warn" | "crit" | "info" | "lime" | "off";

export interface AdminAlert {
  id: string;
  severity: "critical" | "warn";
  area: "sources" | "stability" | "payments" | "auth";
  title: string;
  detail: string;
}

export interface TrendPoint {
  day: string;
  activeDevices: number;
  sessions: number;
  ttffP50Ms: number | null;
  errored: number;
  crashes: number;
}

export interface OverviewData {
  range: AdminRangeKey;
  generatedAt?: string;
  users: { total: number; newInRange: number; exempt: number };
  devices: {
    activeTotal: number;
    onlineNow: number;
    dauDevices: number;
    wauDevices: number;
    mauDevices: number;
    dauAccounts: number;
    wauAccounts: number;
    mauAccounts: number;
  };
  entitlements: {
    exempt: number;
    activePaid: number;
    trial: number;
    gracePeriod: number;
    paused: number;
    mrrCents: number;
    recurringActiveCount: number;
  };
  revenue: {
    revenueCents: number;
    approvedCount: number;
    avgTicketCents: number;
    sandboxRevenueCents: number;
    sandboxApprovedCount: number;
  };
  quality: {
    totalSessions: number;
    playSuccessPct: number | null;
    ttffP50Ms: number | null;
    watchedHours: number;
    totalCrashes: number;
    impactedCrashDevices: number;
    crashFreeDevicesPct: number;
    missingSourceAttempts: number;
    coldStartP50Ms: number | null;
    coldStartBoots: number;
    coldStartHitCap6s: number;
  };
  versions: Array<{ appVersion: string; devices: number; active7d: number }>;
  trends: TrendPoint[];
  alerts: AdminAlert[];
}

export interface LiveFeedItem {
  id: string;
  ts: string;
  source: "playback" | "source_health" | "missing" | "telemetry" | "search" | "crash";
  kind: string;
  severity: "ok" | "info" | "warn" | "crit";
  host: string;
  summary: string;
  meta: string;
}

export interface LiveFeedData {
  serverTimeIso: string;
  items: LiveFeedItem[];
}

export interface RemoteRulesConfig {
  version: number;
  demotedStreamHosts: string[];
  blockedStreamHosts: string[];
  deadIptvHosts: string[];
  notes: string;
  updatedAt: string;
}

export interface SourcesData {
  range: AdminRangeKey;
  missingRanking: Array<{
    contentId: string;
    title: string;
    mediaType: string;
    reason: string;
    attempts: number;
    uniqueDevices: number;
    lastSeenAt: string | null;
  }>;
  missingByReason: Array<{ reason: string; attempts: number; titles: number }>;
  addonHealth: Array<{
    host: string;
    kind: string;
    requests: number;
    successPct: number;
    timeouts: number;
    p50Ms: number | null;
    p95Ms: number | null;
    maxMs: number | null;
    avgItems: number | null;
    errorKinds: string[];
    zeroYield: boolean;
  }>;
  mirrorHealth: Array<{
    host: string;
    requests: number;
    successPct: number;
    nonMediaErrors: number;
    timeouts: number;
    p50Ms: number | null;
    p95Ms: number | null;
    errorKinds: string[];
  }>;
  catalogTranslation: {
    refreshes: number;
    ptNegativeTotal: number;
    degradedSavedTotal: number;
  };
  remoteRules: RemoteRulesConfig;
}

export interface RecentPlaybackSession {
  id: number;
  mode: string;
  deviceName: string;
  appVersion: string;
  isLowRam: boolean | null;
  contentId: string;
  title: string;
  mediaType: string;
  originSurface: string;
  addonId: string;
  sourceHost: string;
  ttffMs: number | null;
  sourceResolveMs: number | null;
  probeMs: number | null;
  playerBufferMs: number | null;
  subtitleMode: string;
  watchedMs: number;
  durationMs: number;
  rebufferCount: number;
  stallTimeoutCount: number;
  failoverCount: number;
  abandonedBeforePlay: boolean;
  completed: boolean;
  errorCode: string | null;
  decoderError: boolean;
  videoResolution: string;
  audioProfile: string;
  occurredAt: string | null;
}

export interface PlayerData {
  range: AdminRangeKey;
  vod: {
    sessions: number;
    abandonmentPct: number;
    errorPct: number;
    decoderErrors: number;
    completionPct: number;
    ttffP50Ms: number | null;
    ttffP95Ms: number | null;
    resolveP50Ms: number | null;
    probeP50Ms: number | null;
    bufferP50Ms: number | null;
    totalRebuffers: number;
    rebufferRatioPct: number;
    stallTimeouts: number;
    avgFailovers: number;
  };
  live: {
    sessions: number;
    abandonmentPct: number;
    errorPct: number;
    ttffP50Ms: number | null;
    totalRebuffers: number;
    stallTimeouts: number;
    watchedHours: number;
  };
  errorBreakdown: Array<{ errorCode: string; mode: string; count: number; devices: number }>;
  subtitleDist: Array<{ mode: string; sessions: number }>;
  iptvPlaylists: Array<{
    host: string;
    syncs: number;
    successPct: number;
    avgChannels: number | null;
    p50Ms: number | null;
  }>;
  failingLiveChannels: Array<{
    channelName: string;
    sourceHost: string;
    attempts: number;
    failures: number;
  }>;
  byVersion: Array<{ appVersion: string; sessions: number; errored: number; ttffP50Ms: number | null }>;
  recentSessions: RecentPlaybackSession[];
}

export interface FleetDevice {
  id: string;
  deviceName: string;
  appVersion: string;
  ramMb: number | null;
  isLowRam: boolean | null;
  androidApi: number | null;
  supports4k: boolean | null;
  codecCaps: Record<string, unknown> | null;
  diagnosticsEnabled: boolean;
  status: "online" | "idle" | "stale";
  lastSeenAt: string | null;
}

export interface StabilityData {
  range: AdminRangeKey;
  kindCounts: Array<{ kind: string; total: number; devices: number }>;
  crashGroups: Array<{
    fingerprint: string;
    kind: string;
    exceptionClass: string;
    message: string;
    activityName: string;
    appVersion: string;
    versionCode: number | null;
    hasMapping: boolean;
    sampleStacktrace: string;
    occurrences: number;
    impactedDevices: number;
    lowRamOccurrences: number;
    lastSeenAt: string | null;
  }>;
  coldStart: {
    boots: number;
    totalP50Ms: number | null;
    totalP95Ms: number | null;
    hitCap6s: number;
    flagsP50: {
      wallpaperMs: number | null;
      appsMs: number | null;
      continueMs: number | null;
      weatherMs: number | null;
      catalogMs: number | null;
    };
  };
  hardware: {
    totalActive: number;
    reportedHwCount: number;
    lowRamCount: number;
    supports4kCount: number;
    optOutCount: number;
    lowMemoryEvents: number;
    trimBgEvents: number;
  };
  mappings: Array<{
    versionCode: number;
    appVersion: string;
    filtered: boolean;
    sizeBytes: number;
    uploadedAt: string | null;
  }>;
  fleet: FleetDevice[];
}

export interface BusinessData {
  range: AdminRangeKey;
  pairingFunnel: {
    started: number;
    approved: number;
    consumed: number;
    expired: number;
    trialGranted: number;
    deniedDeviceUsed: number;
    deniedAccountUsed: number;
  };
  tvFunnel: {
    onboardingDeferred: number;
    graceBannerShown: number;
    paywallOpened: number;
    licenseOfflineExpired: number;
  };
  revenueSplit: {
    prodApprovedCount: number;
    prodRevenueCents: number;
    sandboxApprovedCount: number;
    sandboxRevenueCents: number;
  };
  paymentMix: Array<{
    method: string;
    approvedCount: number;
    pendingCount: number;
    rejectedCount: number;
    revenueCents: number;
    avgCents: number;
  }>;
  economyElasticity: Array<{
    economyBand: string;
    paymentsCount: number;
    avgCents: number;
    recurringCount: number;
  }>;
  subscriptionEvents: Array<{ eventType: string; count: number; totalAmountCents: number }>;
  originAttribution: Array<{
    surface: string;
    sessions: number;
    successPct: number;
    completionPct: number;
    watchedHours: number;
    ttffP50Ms: number | null;
  }>;
  topWatchedCloud: Array<{
    contentId: string;
    title: string;
    mediaType: string;
    uniqueAccounts: number;
    completions: number;
  }>;
  search: {
    zeroResults: Array<{ query: string; searches: number; devices: number }>;
    topQueries: Array<{ query: string; searches: number; avgResults: number; clicks: number }>;
    modes: Array<{
      inputMode: string;
      searches: number;
      zeroResults: number;
      asrErrors: number;
      p50Ms: number | null;
    }>;
  };
  recentWebhooks: Array<{
    id: number;
    provider: string;
    eventType: string;
    externalId: string;
    signatureValid: boolean;
    httpStatus: number;
    outcome: string;
    errorMessage: string | null;
    createdAt: string;
  }>;
  recentOperational: Array<{
    id: number;
    category: string;
    severity: string;
    code: string;
    message: string;
    createdAt: string;
  }>;
  recentAuditLogs: Array<{
    id: number;
    action: string;
    targetType: string;
    targetId: string;
    details: Record<string, unknown>;
    createdAt: string;
  }>;
}

export interface OpsData {
  generatedAt: string;
  database: {
    totalBytes: number;
    tables: Array<{
      tableName: string;
      estRows: number;
      deadRows: number;
      totalBytes: number;
      indexBytes: number;
      lastAutovacuum: string | null;
    }>;
  };
  retention: {
    rawDays: number;
    crashDays: number;
    expiredTokensHours: number;
    cronScheduleUtc: string;
    lastRollupAt: string | null;
    recentRollups: Array<{
      day: string;
      metricGroup: string;
      metricKey: string;
      metrics: Record<string, unknown>;
      updatedAt: string | null;
    }>;
  };
  recentWebhooks: BusinessData["recentWebhooks"];
  recentOperational: BusinessData["recentOperational"];
  recentAuditLogs: BusinessData["recentAuditLogs"];
}

export interface ExemptAccount {
  id: string;
  email: string;
  name: string;
  isExempt: boolean;
  isAdmin: boolean;
  activeDevices: number;
  createdAt: string;
}

// ================= FORMATTERS & EXPORT HELPERS =================

export function fmtBrl(cents: number): string {
  return (cents / 100).toLocaleString("pt-BR", { style: "currency", currency: "BRL" });
}

export function fmtMs(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) return "—";
  if (ms >= 1000) return `${(ms / 1000).toFixed(2)}s`;
  return `${Math.round(ms)}ms`;
}

export function fmtDurationSec(ms: number): string {
  const s = Math.max(0, Math.round(ms / 1000));
  const m = Math.floor(s / 60);
  const rem = s % 60;
  if (m >= 60) {
    const h = Math.floor(m / 60);
    return `${h}h${String(m % 60).padStart(2, "0")}m`;
  }
  if (m > 0) return `${m}m${String(rem).padStart(2, "0")}s`;
  return `${s}s`;
}

export function fmtBytes(bytes: number): string {
  if (bytes >= 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${bytes} B`;
}

export function fmtDateTime(iso: string | null | undefined): string {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return "—";
  return d.toLocaleString("pt-BR", {
    day: "2-digit",
    month: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
}

export function fmtTimeOnly(iso: string | null | undefined): string {
  if (!iso) return "--:--:--";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return "--:--:--";
  return d.toLocaleTimeString("pt-BR", {
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
}

export function fmtRelativeAge(iso: string | null | undefined, nowMs: number = Date.now()): string {
  if (!iso) return "—";
  const t = new Date(iso).getTime();
  if (!Number.isFinite(t)) return "—";
  const diffSec = Math.max(0, Math.floor((nowMs - t) / 1000));
  if (diffSec < 60) return `${diffSec}s ago`;
  const min = Math.floor(diffSec / 60);
  if (min < 60) return `${min}m ago`;
  const hr = Math.floor(min / 60);
  if (hr < 48) return `${hr}h ago`;
  return `${Math.floor(hr / 24)}d ago`;
}

export function healthColorHex(pct: number): string {
  if (pct >= 90) return "text-[#00ff88]";
  if (pct >= 65) return "text-[#ffb000]";
  return "text-[#ff3355]";
}

export function downloadJsonFile(filename: string, data: unknown): void {
  const blob = new Blob([JSON.stringify(data, null, 2)], { type: "application/json;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

export function downloadCsvFile(filename: string, rows: Array<Record<string, unknown>>): void {
  if (rows.length === 0) return;
  const headers = Array.from(new Set(rows.flatMap((r) => Object.keys(r))));
  const escapeCell = (v: unknown) => {
    const raw =
      v === null || v === undefined
        ? ""
        : typeof v === "object"
        ? JSON.stringify(v)
        : String(v);
    if (/[",\n\r]/.test(raw)) return `"${raw.replace(/"/g, '""')}"`;
    return raw;
  };
  const lines = [
    headers.join(","),
    ...rows.map((row) => headers.map((h) => escapeCell(row[h])).join(",")),
  ];
  const blob = new Blob([lines.join("\n")], { type: "text/csv;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

// ================= NOC VISUAL PRIMITIVES (FLAT #000, 0px RADIUS, 1px GRID) =================

const LED_BG: Record<LedStatus, string> = {
  ok: "bg-[#00ff88]",
  warn: "bg-[#ffb000]",
  crit: "bg-[#ff3355]",
  info: "bg-[#00d4ff]",
  lime: "bg-[#ddf477]",
  off: "bg-[#333333]",
};

export function NocLed({
  status,
  blink = false,
  className = "",
}: {
  status: LedStatus;
  blink?: boolean;
  className?: string;
}) {
  const anim = blink ? (status === "crit" ? "noc-led-crit" : "noc-led-blink") : "";
  return <span className={`inline-block h-2 w-2 shrink-0 ${LED_BG[status]} ${anim} ${className}`} />;
}

export function NocPanel({
  code,
  title,
  subtitle,
  status,
  action,
  noPadding = false,
  children,
}: {
  code: string;
  title: string;
  subtitle?: string;
  status?: LedStatus;
  action?: React.ReactNode;
  noPadding?: boolean;
  children: React.ReactNode;
}) {
  return (
    <section className="border border-[#1c1c1c] bg-[#050505]">
      <header className="flex flex-wrap items-center justify-between gap-2 border-b border-[#1c1c1c] bg-[#090909] px-3.5 py-2">
        <div className="flex items-center gap-2 min-w-0">
          {status && <NocLed status={status} blink={status === "crit"} />}
          <span className="text-[10px] font-bold uppercase tracking-[0.14em] text-[#666666]">
            {code}
          </span>
          <h2 className="text-[11.5px] font-bold uppercase tracking-[0.1em] text-[#f0f0f0] truncate">
            {title}
          </h2>
          {subtitle && (
            <span className="hidden md:inline text-[10.5px] text-[#666666] truncate">
              // {subtitle}
            </span>
          )}
        </div>
        {action && <div className="flex items-center gap-1.5">{action}</div>}
      </header>
      <div className={noPadding ? "" : "p-3.5"}>{children}</div>
    </section>
  );
}

export function NocSparkline({
  values,
  color = "#00ff88",
  width = 88,
  height = 24,
}: {
  values: number[];
  color?: string;
  width?: number;
  height?: number;
}) {
  if (values.length < 2) {
    return (
      <svg width={width} height={height} className="block shrink-0 opacity-40" aria-hidden="true">
        <line x1={0} y1={height / 2} x2={width} y2={height / 2} stroke="#2a2a2a" strokeWidth={1} strokeDasharray="2 2" />
      </svg>
    );
  }
  const min = Math.min(...values);
  const max = Math.max(...values);
  const span = max - min || 1;
  const padY = 3;
  const pts = values.map((v, i) => {
    const x = (i / (values.length - 1)) * (width - 4) + 2;
    const y = height - padY - ((v - min) / span) * (height - padY * 2);
    return { x, y };
  });
  const polyline = pts.map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(" ");
  const last = pts[pts.length - 1];
  return (
    <svg width={width} height={height} className="block shrink-0" aria-hidden="true">
      <polyline fill="none" stroke={color} strokeWidth={1.25} points={polyline} />
      <rect x={last.x - 1.5} y={last.y - 1.5} width={3} height={3} fill={color} />
    </svg>
  );
}

export function NocKpiCell({
  code,
  label,
  value,
  sub,
  tone = "default",
  led,
  sparkline,
  sparkColor,
}: {
  code?: string;
  label: string;
  value: string | number;
  sub?: string;
  tone?: "default" | "ok" | "lime" | "info" | "warn" | "crit";
  led?: LedStatus;
  sparkline?: number[];
  sparkColor?: string;
}) {
  const valColor =
    tone === "ok"
      ? "text-[#00ff88]"
      : tone === "lime"
      ? "text-[#ddf477]"
      : tone === "info"
      ? "text-[#00d4ff]"
      : tone === "warn"
      ? "text-[#ffb000]"
      : tone === "crit"
      ? "text-[#ff3355]"
      : "text-[#f2f2f2]";

  return (
    <div className="border border-[#1c1c1c] bg-[#050505] p-3 hover:border-[#333333] transition-colors">
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-1.5 min-w-0">
          {led && <NocLed status={led} blink={led === "crit"} />}
          {code && <span className="text-[9.5px] text-[#555555]">{code}</span>}
          <span className="text-[10px] font-semibold uppercase tracking-[0.12em] text-[#888888] truncate">
            {label}
          </span>
        </div>
        {sparkline && (
          <NocSparkline values={sparkline} color={sparkColor ?? "#00ff88"} width={64} height={18} />
        )}
      </div>
      <div className={`mt-1.5 text-[22px] font-bold leading-none tracking-tight ${valColor}`}>
        {value}
      </div>
      {sub && <div className="mt-1.5 text-[10.5px] leading-snug text-[#707070] truncate">{sub}</div>}
    </div>
  );
}

export function NocPercentBar({
  pct,
  warnBelow = 90,
  critBelow = 65,
}: {
  pct: number;
  warnBelow?: number;
  critBelow?: number;
}) {
  const clamped = Math.max(0, Math.min(100, pct));
  const barColor =
    clamped < critBelow ? "bg-[#ff3355]" : clamped < warnBelow ? "bg-[#ffb000]" : "bg-[#00ff88]";
  return (
    <div className="flex items-center gap-2">
      <div className="h-2 w-16 border border-[#222222] bg-[#0a0a0a]">
        <div className={`h-full ${barColor}`} style={{ width: `${clamped}%` }} />
      </div>
      <span className={`text-[11px] font-bold ${healthColorHex(clamped)}`}>{clamped.toFixed(1)}%</span>
    </div>
  );
}

export function NocTtffWaterfall({
  resolveMs,
  probeMs,
  bufferMs,
  totalMs,
  maxScaleMs = 15000,
}: {
  resolveMs: number | null;
  probeMs: number | null;
  bufferMs: number | null;
  totalMs: number | null;
  maxScaleMs?: number;
}) {
  const r = Math.max(0, resolveMs ?? 0);
  const p = Math.max(0, probeMs ?? 0);
  const b = Math.max(0, bufferMs ?? 0);
  const sum = r + p + b;
  const denom = Math.max(maxScaleMs, totalMs ?? 0, sum, 1);
  const rPct = (r / denom) * 100;
  const pPct = (p / denom) * 100;
  const bPct = (b / denom) * 100;

  if (totalMs == null && sum === 0) {
    return <span className="text-[10.5px] text-[#555555]">—</span>;
  }

  return (
    <div className="min-w-[140px] space-y-1">
      <div className="flex h-2.5 w-full border border-[#242424] bg-[#0b0b0b] overflow-hidden">
        {r > 0 && <div className="h-full bg-[#00d4ff]" style={{ width: `${rPct}%` }} title={`Resolve: ${r}ms`} />}
        {p > 0 && <div className="h-full bg-[#ffb000]" style={{ width: `${pPct}%` }} title={`Probe: ${p}ms`} />}
        {b > 0 && <div className="h-full bg-[#ddf477]" style={{ width: `${bPct}%` }} title={`Buffer: ${b}ms`} />}
      </div>
      <div className="flex items-center justify-between text-[9.5px] text-[#777777]">
        <span>
          <span className="text-[#00d4ff]">R:{fmtMs(resolveMs)}</span>{" "}
          <span className="text-[#ffb000]">P:{fmtMs(probeMs)}</span>{" "}
          <span className="text-[#ddf477]">B:{fmtMs(bufferMs)}</span>
        </span>
        <span
          className={`font-bold ${
            (totalMs ?? 0) >= 8000
              ? "text-[#ff3355]"
              : (totalMs ?? 0) >= 4000
              ? "text-[#ffb000]"
              : "text-[#00ff88]"
          }`}
        >
          {fmtMs(totalMs)}
        </span>
      </div>
    </div>
  );
}

export function NocColdStartBar({
  label,
  ms,
  capMs = 6000,
  scaleMaxMs = 10000,
}: {
  label: string;
  ms: number | null;
  capMs?: number;
  scaleMaxMs?: number;
}) {
  const effectiveMax = Math.max(scaleMaxMs, capMs * 1.4, (ms ?? 0) * 1.1);
  const capPct = (capMs / effectiveMax) * 100;
  const valPct = ms != null ? Math.min(100, (ms / effectiveMax) * 100) : 0;
  const overCap = ms != null && ms >= capMs;
  const warn = ms != null && ms >= capMs * 0.65 && !overCap;
  const barBg = overCap ? "bg-[#ff3355]" : warn ? "bg-[#ffb000]" : "bg-[#00ff88]";

  return (
    <div className="grid grid-cols-[150px_1fr_76px] items-center gap-3 text-[11px]">
      <span className="uppercase tracking-[0.08em] text-[#a0a0a0] truncate">{label}</span>
      <div className="relative h-4 border border-[#1f1f1f] bg-[#0a0a0a]">
        {ms != null && <div className={`h-full ${barBg}`} style={{ width: `${valPct}%` }} />}
        <div
          className="absolute top-0 bottom-0 w-px border-l border-dashed border-[#ff3355]"
          style={{ left: `${capPct}%` }}
          title={`Safety Cap: ${capMs}ms`}
        />
      </div>
      <span
        className={`text-right font-bold ${
          ms == null ? "text-[#555555]" : overCap ? "text-[#ff3355]" : warn ? "text-[#ffb000]" : "text-[#00ff88]"
        }`}
      >
        {ms == null ? "TIMEOUT" : fmtMs(ms)}
      </span>
    </div>
  );
}
