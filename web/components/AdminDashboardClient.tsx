"use client";

import { useCallback, useEffect, useState } from "react";
import type { AdminAlert, AdminRangeKey } from "@/lib/adminMetrics";
import type { RemoteRulesConfig } from "@/lib/remoteRules";

type TabId = "overview" | "sources" | "player" | "stability" | "business";

interface OverviewData {
  range: AdminRangeKey;
  users: { total: number; newInRange: number; exempt: number };
  devices: {
    activeTotal: number;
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
  revenue: { revenueCents: number; approvedCount: number; avgTicketCents: number };
  quality: {
    totalSessions: number;
    playSuccessPct: number | null;
    ttffP50Ms: number | null;
    watchedHours: number;
    totalCrashes: number;
    impactedCrashDevices: number;
    crashFreeDevicesPct: number;
    missingSourceAttempts: number;
  };
  versions: Array<{ appVersion: string; devices: number; active7d: number }>;
  alerts: AdminAlert[];
}

interface SourcesData {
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
  }>;
  mirrorHealth: Array<{
    host: string;
    requests: number;
    successPct: number;
    nonMediaErrors: number;
    timeouts: number;
    p50Ms: number | null;
  }>;
  catalogTranslation: { refreshes: number; ptNegativeTotal: number; degradedSavedTotal: number };
  remoteRules: RemoteRulesConfig;
}

interface PlayerData {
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
}

interface StabilityData {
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
}

interface BusinessData {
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

interface ExemptAccount {
  id: string;
  email: string;
  name: string;
  isExempt: boolean;
  isAdmin: boolean;
  activeDevices: number;
  createdAt: string;
}

const TABS: Array<{ id: TabId; label: string }> = [
  { id: "overview", label: "Saúde Agora" },
  { id: "sources", label: "Fontes & Sem Fonte" },
  { id: "player", label: "Player (QoE) & IPTV" },
  { id: "stability", label: "Crashes & 1 GB RAM" },
  { id: "business", label: "Negócio, Busca & Operação" },
];

const REASON_LABELS: Record<string, string> = {
  all: "Todos os motivos",
  zero_sources: "0 fontes encontradas",
  torrent_only: "Apenas torrent (P2P)",
  cam_only: "Apenas CAM",
  no_digital_yet: "Ainda nos cinemas",
  addon_timeout: "Timeout no add-on (18s)",
  all_sources_failed: "Todas as fontes falharam",
  live_all_failed: "Canal ao vivo fora do ar",
};

function fmtBrl(cents: number): string {
  return (cents / 100).toLocaleString("pt-BR", { style: "currency", currency: "BRL" });
}

function fmtMs(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) return "—";
  if (ms >= 1000) return `${(ms / 1000).toFixed(2)}s`;
  return `${ms}ms`;
}

function fmtDateTime(iso: string | null | undefined): string {
  if (!iso) return "—";
  return new Date(iso).toLocaleString("pt-BR", {
    day: "2-digit",
    month: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  });
}

function healthColor(pct: number): string {
  if (pct >= 90) return "text-[#ddf477]";
  if (pct >= 70) return "text-amber-300";
  return "text-rose-400";
}

function MetricCard({
  label,
  value,
  sub,
  accent,
}: {
  label: string;
  value: string | number;
  sub?: string;
  accent?: boolean;
}) {
  return (
    <div className="rounded-2xl border border-[#f7f5ea]/10 bg-[#f7f5ea]/[0.03] p-4 sm:p-5">
      <div className="text-[11.5px] uppercase tracking-[0.08em] text-[#f7f5ea]/52">{label}</div>
      <div
        className={`wihub-tabular mt-1.5 text-[24px] sm:text-[26px] font-bold ${
          accent ? "text-[#ddf477]" : "text-[#f7f5ea]"
        }`}
      >
        {value}
      </div>
      {sub && <div className="mt-1 text-[12px] text-[#f7f5ea]/55">{sub}</div>}
    </div>
  );
}

function SectionPanel({
  title,
  subtitle,
  action,
  children,
}: {
  title: string;
  subtitle?: string;
  action?: React.ReactNode;
  children: React.ReactNode;
}) {
  return (
    <section className="rounded-2xl border border-[#f7f5ea]/10 bg-[#f7f5ea]/[0.025] p-5 sm:p-6 space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="text-[16px] font-bold text-[#f7f5ea]">{title}</h2>
          {subtitle && <p className="mt-0.5 text-[12.5px] text-[#f7f5ea]/55">{subtitle}</p>}
        </div>
        {action}
      </div>
      {children}
    </section>
  );
}

async function compressTextToGzipBase64(text: string): Promise<string | null> {
  if (typeof CompressionStream === "undefined") return null;
  const stream = new Blob([text]).stream().pipeThrough(new CompressionStream("gzip"));
  const buf = await new Response(stream).arrayBuffer();
  const bytes = new Uint8Array(buf);
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunkSize));
  }
  return btoa(binary);
}

export function AdminDashboardClient({
  adminEmail,
  initialOverview,
}: {
  adminEmail: string;
  initialOverview: OverviewData;
}) {
  const [activeTab, setActiveTab] = useState<TabId>("overview");
  const [range, setRange] = useState<AdminRangeKey>(initialOverview.range);
  const [loading, setLoading] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  const [overview, setOverview] = useState<OverviewData>(initialOverview);
  const [sources, setSources] = useState<SourcesData | null>(null);
  const [reasonFilter, setReasonFilter] = useState<string>("all");
  const [player, setPlayer] = useState<PlayerData | null>(null);
  const [stability, setStability] = useState<StabilityData | null>(null);
  const [business, setBusiness] = useState<BusinessData | null>(null);

  // Remote rules editor state
  const [demotedInput, setDemotedInput] = useState("");
  const [blockedInput, setBlockedInput] = useState("");
  const [deadIptvInput, setDeadIptvInput] = useState("");
  const [rulesNotes, setRulesNotes] = useState("");
  const [savingRules, setSavingRules] = useState(false);
  const [rulesFeedback, setRulesFeedback] = useState<string | null>(null);

  // R8 Mapping & Retrace state
  const [mappingVersionCode, setMappingVersionCode] = useState("34");
  const [mappingAppVersion, setMappingAppVersion] = useState("1.20.0");
  const [mappingFile, setMappingFile] = useState<File | null>(null);
  const [uploadingMapping, setUploadingMapping] = useState(false);
  const [mappingFeedback, setMappingFeedback] = useState<string | null>(null);
  const [retracedMap, setRetracedMap] = useState<Record<string, string>>({});

  // Audited is_exempt account management state
  const [exemptQuery, setExemptQuery] = useState("");
  const [exemptUsers, setExemptUsers] = useState<ExemptAccount[]>([]);
  const [exemptReason, setExemptReason] = useState("");
  const [exemptFeedback, setExemptFeedback] = useState<string | null>(null);

  // Manual rollup & 60d/90d retention maintenance state
  const [runningMaintenance, setRunningMaintenance] = useState(false);
  const [maintenanceFeedback, setMaintenanceFeedback] = useState<string | null>(null);

  const syncRulesEditor = (rules: RemoteRulesConfig) => {
    setDemotedInput(rules.demotedStreamHosts.join("\n"));
    setBlockedInput(rules.blockedStreamHosts.join("\n"));
    setDeadIptvInput(rules.deadIptvHosts.join("\n"));
    setRulesNotes(rules.notes);
  };

  const loadExemptUsers = useCallback(async (q: string) => {
    const res = await fetch(`/api/admin/users/exempt?q=${encodeURIComponent(q)}`, { cache: "no-store" });
    if (res.ok) {
      const json = (await res.json()) as { users: ExemptAccount[] };
      setExemptUsers(json.users ?? []);
    }
  }, []);

  const fetchTab = useCallback(
    async (tab: TabId, r: AdminRangeKey, reason = reasonFilter) => {
      setLoading(true);
      setErrorMsg(null);
      try {
        if (tab === "overview") {
          const res = await fetch(`/api/admin/overview?range=${r}`, { cache: "no-store" });
          if (!res.ok) throw new Error("Falha ao carregar visão geral.");
          setOverview((await res.json()) as OverviewData);
        } else if (tab === "sources") {
          const res = await fetch(
            `/api/admin/sources?range=${r}&reason=${encodeURIComponent(reason)}`,
            { cache: "no-store" }
          );
          if (!res.ok) throw new Error("Falha ao carregar fontes e add-ons.");
          const json = (await res.json()) as SourcesData;
          setSources(json);
          syncRulesEditor(json.remoteRules);
        } else if (tab === "player") {
          const res = await fetch(`/api/admin/player?range=${r}`, { cache: "no-store" });
          if (!res.ok) throw new Error("Falha ao carregar métricas de player e IPTV.");
          setPlayer((await res.json()) as PlayerData);
        } else if (tab === "stability") {
          const res = await fetch(`/api/admin/stability?range=${r}`, { cache: "no-store" });
          if (!res.ok) throw new Error("Falha ao carregar métricas de estabilidade.");
          setStability((await res.json()) as StabilityData);
        } else if (tab === "business") {
          const res = await fetch(`/api/admin/business?range=${r}`, { cache: "no-store" });
          if (!res.ok) throw new Error("Falha ao carregar métricas de negócio.");
          setBusiness((await res.json()) as BusinessData);
          await loadExemptUsers(exemptQuery);
        }
      } catch (err) {
        setErrorMsg(err instanceof Error ? err.message : "Erro ao carregar dados.");
      } finally {
        setLoading(false);
      }
    },
    [exemptQuery, loadExemptUsers, reasonFilter]
  );

  useEffect(() => {
    void fetchTab(activeTab, range, reasonFilter);
  }, [activeTab, range, reasonFilter, fetchTab]);

  const handleSaveRemoteRules = async (override?: {
    demotedStreamHosts?: string[];
    blockedStreamHosts?: string[];
    deadIptvHosts?: string[];
  }) => {
    setSavingRules(true);
    setRulesFeedback(null);
    try {
      const payload = {
        demotedStreamHosts: override?.demotedStreamHosts ?? demotedInput,
        blockedStreamHosts: override?.blockedStreamHosts ?? blockedInput,
        deadIptvHosts: override?.deadIptvHosts ?? deadIptvInput,
        notes: rulesNotes,
      };
      const res = await fetch("/api/admin/remote-rules", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      const json = (await res.json()) as { ok?: boolean; rules?: RemoteRulesConfig; error?: string };
      if (!res.ok || !json.rules) throw new Error(json.error || "Erro ao salvar regras.");
      syncRulesEditor(json.rules);
      setSources((prev) => (prev ? { ...prev, remoteRules: json.rules! } : prev));
      setRulesFeedback(`Regras v${json.rules.version} salvas e publicadas para /api/tv/config.`);
    } catch (err) {
      setRulesFeedback(err instanceof Error ? err.message : "Erro ao salvar regras.");
    } finally {
      setSavingRules(false);
    }
  };

  const quickMitigateHost = async (host: string, target: "demote" | "block") => {
    if (!sources) return;
    const demoted = new Set(sources.remoteRules.demotedStreamHosts);
    const blocked = new Set(sources.remoteRules.blockedStreamHosts);
    if (target === "block") {
      blocked.add(host);
      demoted.delete(host);
    } else {
      demoted.add(host);
    }
    await handleSaveRemoteRules({
      demotedStreamHosts: Array.from(demoted),
      blockedStreamHosts: Array.from(blocked),
      deadIptvHosts: sources.remoteRules.deadIptvHosts,
    });
  };

  const handleUploadMapping = async () => {
    if (!mappingFile) {
      setMappingFeedback("Selecione um arquivo mapping.txt gerado pelo R8.");
      return;
    }
    setUploadingMapping(true);
    setMappingFeedback(null);
    try {
      const rawText = await mappingFile.text();
      const gzipBase64 = await compressTextToGzipBase64(rawText);
      const body = gzipBase64
        ? {
            versionCode: Number(mappingVersionCode),
            appVersion: mappingAppVersion,
            mappingGzipBase64: gzipBase64,
            filterCritical: true,
          }
        : {
            versionCode: Number(mappingVersionCode),
            appVersion: mappingAppVersion,
            mappingText: rawText,
            filterCritical: true,
          };

      const res = await fetch("/api/admin/mappings", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body),
      });
      const json = (await res.json()) as {
        ok?: boolean;
        keptClasses?: number;
        totalClasses?: number;
        sizeBytes?: number;
        error?: string;
      };
      if (!res.ok) throw new Error(json.error || "Erro ao enviar mapping.");
      setMappingFeedback(
        `Mapping salvo (${json.keptClasses ?? 0}/${json.totalClasses ?? 0} classes críticas, ${Math.round(
          (json.sizeBytes ?? 0) / 1024
        )} KB).`
      );
      setMappingFile(null);
      await fetchTab("stability", range);
    } catch (err) {
      setMappingFeedback(err instanceof Error ? err.message : "Erro ao enviar mapping.");
    } finally {
      setUploadingMapping(false);
    }
  };

  const handleRetrace = async (fingerprint: string, versionCode: number | null, stacktrace: string) => {
    if (!versionCode) return;
    const res = await fetch("/api/admin/mappings", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ versionCode, stacktrace }),
    });
    const json = (await res.json()) as { retraced?: string; error?: string };
    if (res.ok && json.retraced) {
      setRetracedMap((prev) => ({ ...prev, [fingerprint]: json.retraced! }));
    } else {
      setRetracedMap((prev) => ({
        ...prev,
        [fingerprint]: `Erro: ${json.error || "mapping não encontrado"}`,
      }));
    }
  };

  const handleToggleExempt = async (userId: string, nextValue: boolean) => {
    setExemptFeedback(null);
    const res = await fetch("/api/admin/users/exempt", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ userId, isExempt: nextValue, reason: exemptReason }),
    });
    const json = (await res.json()) as { ok?: boolean; error?: string };
    if (res.ok) {
      setExemptFeedback(
        nextValue ? "Isenção concedida e registrada em admin_audit_logs." : "Isenção revogada e registrada."
      );
      setExemptReason("");
      await loadExemptUsers(exemptQuery);
      await fetchTab("business", range);
    } else {
      setExemptFeedback(json.error || "Erro ao atualizar isenção.");
    }
  };

  const handleRunMaintenance = async () => {
    setRunningMaintenance(true);
    setMaintenanceFeedback(null);
    try {
      const res = await fetch("/api/admin/maintenance", { method: "POST" });
      const json = (await res.json()) as {
        ok?: boolean;
        rollupRowsUpserted?: number;
        purged?: Record<string, number>;
        error?: string;
      };
      if (!res.ok || !json.ok) {
        setMaintenanceFeedback(json.error || "Erro ao executar manutenção.");
      } else {
        const totalPurged = Object.values(json.purged ?? {}).reduce((acc, n) => acc + Number(n || 0), 0);
        setMaintenanceFeedback(
          `Concluído: ${json.rollupRowsUpserted ?? 0} rollup(s) diário(s) atualizados e ${totalPurged} registro(s) expirado(s) removido(s) (>60d bruto / >90d crashes).`
        );
        await fetchTab("business", range);
      }
    } catch {
      setMaintenanceFeedback("Falha de rede ao executar manutenção.");
    } finally {
      setRunningMaintenance(false);
    }
  };

  return (
    <div className="mx-auto max-w-[1220px] px-5 py-8 sm:px-8 space-y-6">
      {/* Top Bar */}
      <div className="flex flex-wrap items-end justify-between gap-4 border-b border-[#f7f5ea]/10 pb-5">
        <div>
          <div className="wihub-kicker">
            <span className="wihub-dot" />
            <span>Admin · Auditoria First-Party</span>
          </div>
          <h1 className="wihub-heading mt-1.5 text-[28px] sm:text-[32px] font-bold text-[#f7f5ea]">
            Centro de Controle WiHub
          </h1>
          <p className="mt-1 text-[12.5px] text-[#f7f5ea]/55">
            Operando como <span className="text-[#f7f5ea]/85">{adminEmail}</span> · Telemetria técnica isolada de PII · Retenção bruta 60d
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {(["24h", "7d", "30d"] as AdminRangeKey[]).map((r) => (
            <button
              key={r}
              type="button"
              onClick={() => setRange(r)}
              className={`rounded-full px-3.5 py-1.5 text-[12.5px] font-semibold transition ${
                range === r
                  ? "bg-[#ddf477] text-[#081413]"
                  : "border border-[#f7f5ea]/15 text-[#f7f5ea]/75 hover:border-[#f7f5ea]/35"
              }`}
            >
              {r}
            </button>
          ))}
          <button
            type="button"
            onClick={() => void fetchTab(activeTab, range)}
            className="rounded-full border border-[#f7f5ea]/18 px-4 py-1.5 text-[12.5px] font-medium text-[#f7f5ea] hover:bg-[#f7f5ea]/10 transition"
          >
            {loading ? "Atualizando..." : "Atualizar"}
          </button>
        </div>
      </div>

      {/* Active Alerts Banner */}
      {overview.alerts.length > 0 && (
        <div className="rounded-2xl border border-amber-400/30 bg-amber-500/[0.08] p-4 space-y-2">
          <div className="text-[12px] font-bold uppercase tracking-[0.08em] text-amber-300">
            Alertas ativos ({overview.alerts.length})
          </div>
          <div className="grid gap-2 sm:grid-cols-2">
            {overview.alerts.map((al) => (
              <div
                key={al.id}
                className={`rounded-xl border px-3.5 py-2.5 text-[13px] ${
                  al.severity === "critical"
                    ? "border-rose-400/35 bg-rose-500/10 text-rose-100"
                    : "border-amber-300/25 bg-black/20 text-[#f7f5ea]/90"
                }`}
              >
                <div className="font-semibold">{al.title}</div>
                <div className="text-[12px] opacity-75">{al.detail}</div>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* Navigation Tabs */}
      <div className="flex flex-wrap gap-2">
        {TABS.map((t) => (
          <button
            key={t.id}
            type="button"
            onClick={() => setActiveTab(t.id)}
            className={`rounded-xl px-4 py-2 text-[13.5px] font-semibold transition ${
              activeTab === t.id
                ? "bg-[#f7f5ea] text-[#081413]"
                : "border border-[#f7f5ea]/12 bg-[#f7f5ea]/[0.03] text-[#f7f5ea]/75 hover:text-[#f7f5ea]"
            }`}
          >
            {t.label}
          </button>
        ))}
      </div>

      {errorMsg && (
        <div className="rounded-xl border border-rose-400/35 bg-rose-500/10 px-4 py-3 text-[13px] text-rose-200">
          {errorMsg}
        </div>
      )}

      {/* TAB 1: OVERVIEW */}
      {activeTab === "overview" && (
        <div className="space-y-6">
          <div className="grid gap-3.5 sm:grid-cols-2 lg:grid-cols-4">
            <MetricCard
              label="TVs Ativas (DAU / WAU / MAU)"
              value={`${overview.devices.dauDevices} / ${overview.devices.wauDevices} / ${overview.devices.mauDevices}`}
              sub={`${overview.devices.activeTotal} TVs vinculadas · ${overview.devices.dauAccounts} contas DAU`}
              accent
            />
            <MetricCard
              label={`Receita confirmada (${range})`}
              value={fmtBrl(overview.revenue.revenueCents)}
              sub={`${overview.revenue.approvedCount} apoios · ticket médio ${fmtBrl(overview.revenue.avgTicketCents)}`}
            />
            <MetricCard
              label="MRR Recorrente Ativo"
              value={fmtBrl(overview.entitlements.mrrCents)}
              sub={`${overview.entitlements.recurringActiveCount} assinatura(s) recorrente(s)`}
              accent
            />
            <MetricCard
              label="Base de Contas"
              value={overview.users.total}
              sub={`+${overview.users.newInRange} novas em ${range} · ${overview.users.exempt} isentas`}
            />
          </div>

          <div className="grid gap-3.5 sm:grid-cols-2 lg:grid-cols-4">
            <MetricCard
              label="TVs Crash-Free"
              value={`${overview.quality.crashFreeDevicesPct}%`}
              sub={`${overview.quality.totalCrashes} crash/ANR/LMK em ${overview.quality.impactedCrashDevices} TV(s)`}
            />
            <MetricCard
              label="Taxa de Sucesso no Play"
              value={overview.quality.playSuccessPct != null ? `${overview.quality.playSuccessPct}%` : "—"}
              sub={`${overview.quality.totalSessions} sessões · ${overview.quality.watchedHours}h assistidas`}
            />
            <MetricCard
              label="TTFF Mediano (p50)"
              value={fmtMs(overview.quality.ttffP50Ms)}
              sub="Tempo até o 1º frame no player"
            />
            <MetricCard
              label={`Tentativas Sem Fonte (${range})`}
              value={overview.quality.missingSourceAttempts}
              sub="Títulos/canais que falharam ou vieram sem fonte"
            />
          </div>

          <div className="grid gap-5 lg:grid-cols-2">
            <SectionPanel title="Distribuição de Licenças" subtitle="Estado atual das contas no Neon Postgres">
              <div className="grid grid-cols-2 sm:grid-cols-5 gap-3">
                <div className="rounded-xl bg-black/25 p-3">
                  <div className="text-[11px] text-[#f7f5ea]/50">TRIAL</div>
                  <div className="wihub-tabular text-[20px] font-bold text-[#f7f5ea]">{overview.entitlements.trial}</div>
                </div>
                <div className="rounded-xl bg-black/25 p-3">
                  <div className="text-[11px] text-[#f7f5ea]/50">ATIVO PAGO</div>
                  <div className="wihub-tabular text-[20px] font-bold text-[#ddf477]">{overview.entitlements.activePaid}</div>
                </div>
                <div className="rounded-xl bg-black/25 p-3">
                  <div className="text-[11px] text-[#f7f5ea]/50">CARÊNCIA 7D</div>
                  <div className="wihub-tabular text-[20px] font-bold text-amber-300">{overview.entitlements.gracePeriod}</div>
                </div>
                <div className="rounded-xl bg-black/25 p-3">
                  <div className="text-[11px] text-[#f7f5ea]/50">PAUSADO</div>
                  <div className="wihub-tabular text-[20px] font-bold text-[#f7f5ea]/70">{overview.entitlements.paused}</div>
                </div>
                <div className="rounded-xl bg-black/25 p-3">
                  <div className="text-[11px] text-[#f7f5ea]/50">ISENTO</div>
                  <div className="wihub-tabular text-[20px] font-bold text-[#f7f5ea]">{overview.entitlements.exempt}</div>
                </div>
              </div>
            </SectionPanel>

            <SectionPanel title="Versões do APK no Parque" subtitle="Dispositivos ativos por app_version">
              {overview.versions.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Nenhum dispositivo registrado ainda.</p>
              ) : (
                <div className="overflow-x-auto">
                  <table className="w-full text-left text-[13px]">
                    <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                      <tr>
                        <th className="py-2 pr-3">Versão</th>
                        <th className="py-2 px-3">TVs totais</th>
                        <th className="py-2 pl-3">Ativas (7d)</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                      {overview.versions.map((v) => (
                        <tr key={v.appVersion}>
                          <td className="py-2 pr-3 font-medium text-[#f7f5ea]">{v.appVersion}</td>
                          <td className="py-2 px-3 text-[#f7f5ea]/75">{v.devices}</td>
                          <td className="py-2 pl-3 text-[#ddf477]">{v.active7d}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </SectionPanel>
          </div>
        </div>
      )}

      {/* TAB 2: SOURCES & MISSING TITLES */}
      {activeTab === "sources" && (
        <div className="space-y-6">
          <SectionPanel
            title="Top Filmes e Séries Sem Fonte (Demanda Frustrada)"
            subtitle="Títulos que os usuários tentaram assistir e não conseguiram reproduzir — sem PII"
            action={
              <select
                value={reasonFilter}
                onChange={(e) => setReasonFilter(e.target.value)}
                className="rounded-xl border border-[#f7f5ea]/18 bg-[#0b1214] px-3 py-1.5 text-[12.5px] text-[#f7f5ea]"
              >
                {Object.entries(REASON_LABELS).map(([k, label]) => (
                  <option key={k} value={k}>
                    {label}
                  </option>
                ))}
              </select>
            }
          >
            {!sources || sources.missingRanking.length === 0 ? (
              <p className="text-[13px] text-[#f7f5ea]/50">
                Nenhum registro de título sem fonte neste período (os dados da TV começam a chegar na Etapa 2).
              </p>
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full text-left text-[13px]">
                  <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                    <tr>
                      <th className="py-2 pr-3">Título</th>
                      <th className="py-2 px-3">ID / Tipo</th>
                      <th className="py-2 px-3">Motivo</th>
                      <th className="py-2 px-3">Tentativas</th>
                      <th className="py-2 px-3">TVs</th>
                      <th className="py-2 pl-3">Última vez</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                    {sources.missingRanking.map((m) => (
                      <tr key={`${m.contentId}-${m.reason}`}>
                        <td className="py-2 pr-3 font-medium text-[#f7f5ea]">{m.title}</td>
                        <td className="py-2 px-3 text-[#f7f5ea]/65">
                          {m.contentId} · {m.mediaType}
                        </td>
                        <td className="py-2 px-3 text-amber-300">{REASON_LABELS[m.reason] ?? m.reason}</td>
                        <td className="py-2 px-3 font-semibold text-[#ddf477]">{m.attempts}</td>
                        <td className="py-2 px-3 text-[#f7f5ea]/75">{m.uniqueDevices}</td>
                        <td className="py-2 pl-3 text-[#f7f5ea]/55">{fmtDateTime(m.lastSeenAt)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </SectionPanel>

          <div className="grid gap-5 lg:grid-cols-2">
            <SectionPanel title="Semáforo de Add-ons & APIs Externas" subtitle="FenixFlix, Mico-Leão, Cinemeta, IMDb, OpenSubtitles, TheIntroDB">
              {!sources || sources.addonHealth.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Sem medições de add-ons no período.</p>
              ) : (
                <div className="overflow-x-auto">
                  <table className="w-full text-left text-[12.5px]">
                    <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                      <tr>
                        <th className="py-2 pr-2">Host</th>
                        <th className="py-2 px-2">Tipo</th>
                        <th className="py-2 px-2">Reqs</th>
                        <th className="py-2 px-2">Sucesso</th>
                        <th className="py-2 px-2">Timeouts</th>
                        <th className="py-2 pl-2">p50 / p95</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                      {sources.addonHealth.map((a) => (
                        <tr key={`${a.host}-${a.kind}`}>
                          <td className="py-2 pr-2 font-medium text-[#f7f5ea]">{a.host}</td>
                          <td className="py-2 px-2 text-[#f7f5ea]/60">{a.kind}</td>
                          <td className="py-2 px-2">{a.requests}</td>
                          <td className={`py-2 px-2 font-semibold ${healthColor(a.successPct)}`}>{a.successPct}%</td>
                          <td className="py-2 px-2 text-amber-300">{a.timeouts}</td>
                          <td className="py-2 pl-2 text-[#f7f5ea]/70">
                            {fmtMs(a.p50Ms)} / {fmtMs(a.p95Ms)}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </SectionPanel>

            <SectionPanel
              title="Saúde por Mirror / Host de Stream"
              subtitle="Ação rápida de 1 clique publica mitigação remota via /api/tv/config"
            >
              {!sources || sources.mirrorHealth.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Sem medições de mirrors no período.</p>
              ) : (
                <div className="overflow-x-auto">
                  <table className="w-full text-left text-[12.5px]">
                    <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                      <tr>
                        <th className="py-2 pr-2">Mirror / Host</th>
                        <th className="py-2 px-2">Sucesso</th>
                        <th className="py-2 px-2">Não-mídia</th>
                        <th className="py-2 pl-2 text-right">Ação remota</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                      {sources.mirrorHealth.map((m) => (
                        <tr key={m.host}>
                          <td className="py-2 pr-2 font-medium text-[#f7f5ea]">{m.host}</td>
                          <td className={`py-2 px-2 font-semibold ${healthColor(m.successPct)}`}>
                            {m.successPct}% ({m.requests})
                          </td>
                          <td className="py-2 px-2 text-rose-300">{m.nonMediaErrors}</td>
                          <td className="py-2 pl-2 text-right space-x-1.5">
                            {m.host !== "custom_host" && (
                              <>
                                <button
                                  type="button"
                                  onClick={() => void quickMitigateHost(m.host, "demote")}
                                  className="rounded-lg border border-amber-300/35 px-2 py-0.5 text-[11px] text-amber-200 hover:bg-amber-400/15"
                                >
                                  Rebaixar
                                </button>
                                <button
                                  type="button"
                                  onClick={() => void quickMitigateHost(m.host, "block")}
                                  className="rounded-lg border border-rose-400/35 px-2 py-0.5 text-[11px] text-rose-200 hover:bg-rose-400/15"
                                >
                                  Bloquear
                                </button>
                              </>
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </SectionPanel>
          </div>

          <SectionPanel
            title={`Regras Remotas Ativas (Loop Fechado · v${sources?.remoteRules.version ?? 1})`}
            subtitle="Entregues automaticamente às TVs em GET /api/tv/config — sem precisar atualizar o APK (1 host por linha)"
          >
            <div className="grid gap-4 md:grid-cols-3">
              <label className="space-y-1.5 text-[12.5px]">
                <span className="font-semibold text-amber-200">Mirrors Rebaixados (demotedStreamHosts)</span>
                <textarea
                  rows={4}
                  value={demotedInput}
                  onChange={(e) => setDemotedInput(e.target.value)}
                  placeholder="ex: badger&#10;cdn-lento.example.com"
                  className="w-full rounded-xl border border-[#f7f5ea]/15 bg-black/30 p-3 font-mono text-[12px] text-[#f7f5ea]"
                />
              </label>
              <label className="space-y-1.5 text-[12.5px]">
                <span className="font-semibold text-rose-300">Mirrors Bloqueados (blockedStreamHosts)</span>
                <textarea
                  rows={4}
                  value={blockedInput}
                  onChange={(e) => setBlockedInput(e.target.value)}
                  placeholder="ex: host-quebrado.example.com"
                  className="w-full rounded-xl border border-[#f7f5ea]/15 bg-black/30 p-3 font-mono text-[12px] text-[#f7f5ea]"
                />
              </label>
              <label className="space-y-1.5 text-[12.5px]">
                <span className="font-semibold text-[#ddf477]">Hosts IPTV Mortos (deadIptvHosts)</span>
                <textarea
                  rows={4}
                  value={deadIptvInput}
                  onChange={(e) => setDeadIptvInput(e.target.value)}
                  placeholder="otteravision.com"
                  className="w-full rounded-xl border border-[#f7f5ea]/15 bg-black/30 p-3 font-mono text-[12px] text-[#f7f5ea]"
                />
              </label>
            </div>
            <div className="flex flex-wrap items-center gap-3">
              <input
                type="text"
                value={rulesNotes}
                onChange={(e) => setRulesNotes(e.target.value)}
                placeholder="Motivo / nota operacional desta alteração..."
                className="flex-1 min-w-[220px] rounded-xl border border-[#f7f5ea]/15 bg-black/30 px-3.5 py-2 text-[13px] text-[#f7f5ea]"
              />
              <button
                type="button"
                disabled={savingRules}
                onClick={() => void handleSaveRemoteRules()}
                className="rounded-xl bg-[#ddf477] px-5 py-2 text-[13px] font-bold text-[#081413] hover:opacity-90 disabled:opacity-50"
              >
                {savingRules ? "Publicando..." : "Salvar e Publicar Regras"}
              </button>
            </div>
            {rulesFeedback && <p className="text-[12.5px] text-[#ddf477]">{rulesFeedback}</p>}
          </SectionPanel>
        </div>
      )}

      {/* TAB 3: PLAYER (QoE) & IPTV */}
      {activeTab === "player" && player && (
        <div className="space-y-6">
          <div className="grid gap-3.5 sm:grid-cols-2 lg:grid-cols-4">
            <MetricCard
              label="VOD TTFF (p50 / p95)"
              value={`${fmtMs(player.vod.ttffP50Ms)} / ${fmtMs(player.vod.ttffP95Ms)}`}
              sub={`Resolve ${fmtMs(player.vod.resolveP50Ms)} · Probe ${fmtMs(player.vod.probeP50Ms)} · Buffer ${fmtMs(player.vod.bufferP50Ms)}`}
              accent
            />
            <MetricCard
              label="Rebuffer Ratio & Stalls"
              value={`${player.vod.rebufferRatioPct}%`}
              sub={`${player.vod.totalRebuffers} rebuffers · ${player.vod.stallTimeouts} watchdog timeouts`}
            />
            <MetricCard
              label="Abandono no Loading (VOD)"
              value={`${player.vod.abandonmentPct}%`}
              sub={`Erro ${player.vod.errorPct}% · Conclusão ${player.vod.completionPct}% · Failovers méd. ${player.vod.avgFailovers}`}
            />
            <MetricCard
              label="TV ao Vivo (Live QoE)"
              value={fmtMs(player.live.ttffP50Ms)}
              sub={`${player.live.sessions} sessões · ${player.live.watchedHours}h · erro ${player.live.errorPct}%`}
            />
          </div>

          <div className="grid gap-5 lg:grid-cols-2">
            <SectionPanel title="Erros do ExoPlayer por Código" subtitle="Distribuição de falhas de rede, container e decoder HW">
              {player.errorBreakdown.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Nenhum erro de player reportado neste período.</p>
              ) : (
                <div className="overflow-x-auto">
                  <table className="w-full text-left text-[12.5px]">
                    <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                      <tr>
                        <th className="py-2 pr-2">Código</th>
                        <th className="py-2 px-2">Modo</th>
                        <th className="py-2 px-2">Ocorrências</th>
                        <th className="py-2 pl-2">TVs</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                      {player.errorBreakdown.map((e) => (
                        <tr key={`${e.errorCode}-${e.mode}`}>
                          <td className="py-2 pr-2 font-mono text-rose-300">{e.errorCode}</td>
                          <td className="py-2 px-2 text-[#f7f5ea]/70">{e.mode}</td>
                          <td className="py-2 px-2 font-semibold">{e.count}</td>
                          <td className="py-2 pl-2">{e.devices}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </SectionPanel>

            <SectionPanel title="Uso de Legendas & Desempenho por Versão" subtitle="Modos none / embedded / external (OpenSubtitles)">
              <div className="flex flex-wrap gap-3">
                {player.subtitleDist.map((s) => (
                  <div key={s.mode} className="rounded-xl bg-black/25 px-4 py-2.5">
                    <div className="text-[11px] uppercase text-[#f7f5ea]/50">{s.mode}</div>
                    <div className="wihub-tabular text-[18px] font-bold text-[#f7f5ea]">{s.sessions}</div>
                  </div>
                ))}
                {player.subtitleDist.length === 0 && (
                  <p className="text-[13px] text-[#f7f5ea]/50">Sem sessões VOD no período.</p>
                )}
              </div>
              {player.byVersion.length > 0 && (
                <div className="pt-2 overflow-x-auto">
                  <table className="w-full text-left text-[12.5px]">
                    <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                      <tr>
                        <th className="py-1.5 pr-2">Versão APK</th>
                        <th className="py-1.5 px-2">Sessões</th>
                        <th className="py-1.5 px-2">Erros</th>
                        <th className="py-1.5 pl-2">TTFF p50</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                      {player.byVersion.map((v) => (
                        <tr key={v.appVersion}>
                          <td className="py-1.5 pr-2">{v.appVersion}</td>
                          <td className="py-1.5 px-2">{v.sessions}</td>
                          <td className="py-1.5 px-2 text-rose-300">{v.errored}</td>
                          <td className="py-1.5 pl-2">{fmtMs(v.ttffP50Ms)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </SectionPanel>
          </div>

          <div className="grid gap-5 lg:grid-cols-2">
            <SectionPanel title="Saúde das Playlists IPTV (M3U)" subtitle="Pluto, Samsung, Free-TV, IPTV-com, IPTV-org e listas custom_host">
              {player.iptvPlaylists.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Sem syncs de IPTV reportados ainda.</p>
              ) : (
                <table className="w-full text-left text-[12.5px]">
                  <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                    <tr>
                      <th className="py-2 pr-2">Host</th>
                      <th className="py-2 px-2">Sucesso</th>
                      <th className="py-2 px-2">Canais méd.</th>
                      <th className="py-2 pl-2">p50</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                    {player.iptvPlaylists.map((pl) => (
                      <tr key={pl.host}>
                        <td className="py-2 pr-2 font-medium">{pl.host}</td>
                        <td className={`py-2 px-2 font-semibold ${healthColor(pl.successPct)}`}>
                          {pl.successPct}% ({pl.syncs})
                        </td>
                        <td className="py-2 px-2">{pl.avgChannels ?? "—"}</td>
                        <td className="py-2 pl-2">{fmtMs(pl.p50Ms)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </SectionPanel>

            <SectionPanel title="Canais Ao Vivo Que Mais Falham" subtitle="Falhas ou stalls reportados no player Live">
              {player.failingLiveChannels.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Nenhuma falha de canal ao vivo reportada.</p>
              ) : (
                <table className="w-full text-left text-[12.5px]">
                  <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                    <tr>
                      <th className="py-2 pr-2">Canal</th>
                      <th className="py-2 px-2">Host</th>
                      <th className="py-2 pl-2">Falhas / Tentativas</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                    {player.failingLiveChannels.map((ch) => (
                      <tr key={`${ch.channelName}-${ch.sourceHost}`}>
                        <td className="py-2 pr-2 font-medium">{ch.channelName}</td>
                        <td className="py-2 px-2 text-[#f7f5ea]/65">{ch.sourceHost}</td>
                        <td className="py-2 pl-2 text-rose-300">
                          {ch.failures} / {ch.attempts}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </SectionPanel>
          </div>
        </div>
      )}

      {/* TAB 4: STABILITY, CRASHES & 1 GB RAM */}
      {activeTab === "stability" && stability && (
        <div className="space-y-6">
          <div className="grid gap-3.5 sm:grid-cols-2 lg:grid-cols-4">
            <MetricCard
              label="Cold Start (p50 / p95)"
              value={`${fmtMs(stability.coldStart.totalP50Ms)} / ${fmtMs(stability.coldStart.totalP95Ms)}`}
              sub={`${stability.coldStart.boots} boots · ${stability.coldStart.hitCap6s} bateram no cap de 6s`}
              accent
            />
            <MetricCard
              label="Parque Low-RAM (≤1,4 GB)"
              value={`${stability.hardware.lowRamCount} / ${stability.hardware.reportedHwCount}`}
              sub={`${stability.hardware.totalActive} TVs ativas · ${stability.hardware.supports4kCount} com HW 4K`}
            />
            <MetricCard
              label="Pressão de Memória"
              value={stability.hardware.lowMemoryEvents}
              sub={`onLowMemory · ${stability.hardware.trimBgEvents} trimBackground`}
            />
            <MetricCard
              label="Opt-out de Diagnósticos"
              value={stability.hardware.optOutCount}
              sub="TVs que desativaram telemetria nos Ajustes"
            />
          </div>

          <SectionPanel title="Cold Start Breakdown — As 5 Flags do Splash (p50)" subtitle="Identifica exatamente qual etapa trava a abertura da MainActivity">
            <div className="grid grid-cols-2 sm:grid-cols-5 gap-3">
              {[
                { label: "Wallpaper", val: stability.coldStart.flagsP50.wallpaperMs },
                { label: "Apps Instalados", val: stability.coldStart.flagsP50.appsMs },
                { label: "Continuar Assistindo", val: stability.coldStart.flagsP50.continueMs },
                { label: "Clima", val: stability.coldStart.flagsP50.weatherMs },
                { label: "Catálogo", val: stability.coldStart.flagsP50.catalogMs },
              ].map((item) => (
                <div key={item.label} className="rounded-xl bg-black/25 p-3.5">
                  <div className="text-[11.5px] text-[#f7f5ea]/55">{item.label}</div>
                  <div className="wihub-tabular mt-1 text-[19px] font-bold text-[#ddf477]">{fmtMs(item.val)}</div>
                </div>
              ))}
            </div>
          </SectionPanel>

          <SectionPanel
            title="Crashes, ANRs e Mortes por RAM (LMK)"
            subtitle="Agrupados por fingerprint — clique em Desofuscar R8 para aplicar o mapping.txt da versão"
          >
            {stability.crashGroups.length === 0 ? (
              <p className="text-[13px] text-[#f7f5ea]/50">Nenhum crash, ANR ou LMK registrado neste período.</p>
            ) : (
              <div className="space-y-3">
                {stability.crashGroups.map((cg) => (
                  <div key={cg.fingerprint} className="rounded-xl border border-[#f7f5ea]/10 bg-black/25 p-4 space-y-2">
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div>
                        <span className="mr-2 rounded-md bg-rose-500/20 px-2 py-0.5 text-[11px] font-bold uppercase text-rose-200">
                          {cg.kind}
                        </span>
                        <span className="font-semibold text-[#f7f5ea]">{cg.exceptionClass}</span>
                        {cg.activityName && (
                          <span className="ml-2 text-[12px] text-[#f7f5ea]/55">em {cg.activityName}</span>
                        )}
                      </div>
                      <div className="flex items-center gap-3 text-[12px] wihub-tabular">
                        <span className="text-[#ddf477] font-semibold">{cg.occurrences}x</span>
                        <span className="text-[#f7f5ea]/65">{cg.impactedDevices} TV(s)</span>
                        <span className="text-[#f7f5ea]/55">
                          v{cg.appVersion || "?"} ({cg.versionCode ?? "?"})
                        </span>
                        {cg.hasMapping && cg.versionCode && (
                          <button
                            type="button"
                            onClick={() => void handleRetrace(cg.fingerprint, cg.versionCode, cg.sampleStacktrace)}
                            className="rounded-lg bg-[#ddf477] px-2.5 py-1 text-[11.5px] font-bold text-[#081413]"
                          >
                            Desofuscar R8
                          </button>
                        )}
                      </div>
                    </div>
                    {cg.message && <p className="text-[12.5px] text-[#f7f5ea]/75">{cg.message}</p>}
                    <pre className="max-h-52 overflow-auto rounded-lg bg-black/50 p-3 font-mono text-[11px] text-[#f7f5ea]/80 whitespace-pre-wrap">
                      {retracedMap[cg.fingerprint] ?? cg.sampleStacktrace}
                    </pre>
                  </div>
                ))}
              </div>
            )}
          </SectionPanel>

          <SectionPanel
            title="Upload de mapping.txt (ProGuard / R8)"
            subtitle="Compactado em gzip no navegador e filtrado para com.wihub.* + Media3/OkHttp/Coil para caber com folga na Vercel"
          >
            <div className="flex flex-wrap items-end gap-3">
              <label className="space-y-1 text-[12px]">
                <span className="text-[#f7f5ea]/60">versionCode</span>
                <input
                  type="number"
                  value={mappingVersionCode}
                  onChange={(e) => setMappingVersionCode(e.target.value)}
                  className="block w-28 rounded-xl border border-[#f7f5ea]/15 bg-black/30 px-3 py-2 text-[13px]"
                />
              </label>
              <label className="space-y-1 text-[12px]">
                <span className="text-[#f7f5ea]/60">appVersion</span>
                <input
                  type="text"
                  value={mappingAppVersion}
                  onChange={(e) => setMappingAppVersion(e.target.value)}
                  className="block w-32 rounded-xl border border-[#f7f5ea]/15 bg-black/30 px-3 py-2 text-[13px]"
                />
              </label>
              <label className="space-y-1 text-[12px] flex-1 min-w-[200px]">
                <span className="text-[#f7f5ea]/60">Arquivo mapping.txt</span>
                <input
                  type="file"
                  accept=".txt,.map"
                  onChange={(e) => setMappingFile(e.target.files?.[0] ?? null)}
                  className="block w-full rounded-xl border border-[#f7f5ea]/15 bg-black/30 px-3 py-1.5 text-[12.5px]"
                />
              </label>
              <button
                type="button"
                disabled={uploadingMapping}
                onClick={() => void handleUploadMapping()}
                className="rounded-xl bg-[#ddf477] px-5 py-2 text-[13px] font-bold text-[#081413] disabled:opacity-50"
              >
                {uploadingMapping ? "Enviando gzip..." : "Enviar Mapping"}
              </button>
            </div>
            {mappingFeedback && <p className="text-[12.5px] text-[#ddf477]">{mappingFeedback}</p>}
            {stability.mappings.length > 0 && (
              <div className="pt-2 flex flex-wrap gap-2">
                {stability.mappings.map((m) => (
                  <span
                    key={m.versionCode}
                    className="rounded-lg border border-[#f7f5ea]/12 bg-black/25 px-3 py-1 text-[12px] wihub-tabular"
                  >
                    code {m.versionCode} ({m.appVersion || "?"}) · {Math.round(m.sizeBytes / 1024)} KB
                  </span>
                ))}
              </div>
            )}
          </SectionPanel>
        </div>
      )}

      {/* TAB 5: BUSINESS, SEARCH & OPERATIONS */}
      {activeTab === "business" && business && (
        <div className="space-y-6">
          <div className="grid gap-3.5 sm:grid-cols-2 lg:grid-cols-4">
            <MetricCard
              label="Funil Pareamento QR"
              value={`${business.pairingFunnel.consumed} / ${business.pairingFunnel.started}`}
              sub={`${business.pairingFunnel.approved} aprovados · ${business.pairingFunnel.expired} expirados`}
              accent
            />
            <MetricCard
              label="Trials Concedidos"
              value={business.pairingFunnel.trialGranted}
              sub={`Bloqueios anti-abuso: ${business.pairingFunnel.deniedDeviceUsed} TV já usada · ${business.pairingFunnel.deniedAccountUsed} conta usada`}
            />
            <MetricCard
              label="Eventos de Assinatura"
              value={business.subscriptionEvents.reduce((acc, s) => acc + s.count, 0)}
              sub={
                business.subscriptionEvents
                  .map((s) => `${s.eventType}: ${s.count}`)
                  .slice(0, 3)
                  .join(" · ") || "Sem eventos no período"
              }
            />
            <MetricCard
              label="Saúde Backend (Webhooks / Ops)"
              value={`${business.recentWebhooks.length} wh · ${business.recentOperational.length} ops`}
              sub="Últimos registros de Mercado Pago, Resend e OAuth"
            />
          </div>

          <div className="grid gap-5 lg:grid-cols-2">
            <SectionPanel title="Mix de Pagamentos & Elasticidade Pay-What-You-Want" subtitle="Comparação PIX vs Cartão Avulso vs Recorrente e correlação com economyBand">
              {business.paymentMix.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Sem pagamentos no período selecionado.</p>
              ) : (
                <table className="w-full text-left text-[12.5px]">
                  <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                    <tr>
                      <th className="py-2 pr-2">Método</th>
                      <th className="py-2 px-2">Aprov. / Pend. / Rej.</th>
                      <th className="py-2 px-2">Receita</th>
                      <th className="py-2 pl-2">Ticket Médio</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                    {business.paymentMix.map((p) => (
                      <tr key={p.method}>
                        <td className="py-2 pr-2 font-medium">{p.method}</td>
                        <td className="py-2 px-2">
                          <span className="text-[#ddf477]">{p.approvedCount}</span> / {p.pendingCount} /{" "}
                          <span className="text-rose-300">{p.rejectedCount}</span>
                        </td>
                        <td className="py-2 px-2 font-semibold">{fmtBrl(p.revenueCents)}</td>
                        <td className="py-2 pl-2">{fmtBrl(p.avgCents)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
              {business.economyElasticity.length > 0 && (
                <div className="pt-3 border-t border-[#f7f5ea]/10">
                  <div className="text-[12px] font-semibold text-[#f7f5ea]/75 mb-2">
                    Ticket médio por faixa de economia exibida
                  </div>
                  <div className="flex flex-wrap gap-2">
                    {business.economyElasticity.map((e) => (
                      <div key={e.economyBand} className="rounded-xl bg-black/25 px-3.5 py-2 text-[12px]">
                        <div className="text-[#f7f5ea]/60">{e.economyBand}</div>
                        <div className="wihub-tabular font-bold text-[#ddf477]">
                          {fmtBrl(e.avgCents)} ({e.paymentsCount}x · {e.recurringCount} rec.)
                        </div>
                      </div>
                    ))}
                  </div>
                </div>
              )}
            </SectionPanel>

            <SectionPanel title="Top Assistidos (Cloud Sync)" subtitle="Contas distintas e conclusões no período — sem exposição de e-mail">
              {business.topWatchedCloud.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Sem progresso sincronizado no período.</p>
              ) : (
                <table className="w-full text-left text-[12.5px]">
                  <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                    <tr>
                      <th className="py-2 pr-2">Título</th>
                      <th className="py-2 px-2">Tipo</th>
                      <th className="py-2 px-2">Contas</th>
                      <th className="py-2 pl-2">Concluídos</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                    {business.topWatchedCloud.map((t) => (
                      <tr key={t.contentId}>
                        <td className="py-2 pr-2 font-medium">{t.title}</td>
                        <td className="py-2 px-2 text-[#f7f5ea]/65">{t.mediaType}</td>
                        <td className="py-2 px-2 font-semibold text-[#ddf477]">{t.uniqueAccounts}</td>
                        <td className="py-2 pl-2">{t.completions}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </SectionPanel>
          </div>

          <div className="grid gap-5 lg:grid-cols-2">
            <SectionPanel title="Top Buscas Sem Resultado (Zero-Results)" subtitle="Buracos de catálogo ou falhas de ASR em PT-BR">
              {business.search.zeroResults.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Sem buscas sem resultado no período.</p>
              ) : (
                <div className="flex flex-wrap gap-2">
                  {business.search.zeroResults.map((z) => (
                    <span
                      key={z.query}
                      className="rounded-xl border border-amber-300/25 bg-amber-500/10 px-3 py-1.5 text-[12.5px]"
                    >
                      <span className="font-medium text-[#f7f5ea]">{z.query}</span>{" "}
                      <span className="wihub-tabular text-amber-200">({z.searches}x)</span>
                    </span>
                  ))}
                </div>
              )}
            </SectionPanel>

            <SectionPanel title="Busca: Texto vs Voz (ASR)" subtitle="Volume, taxa de zero-results e latência p50">
              {business.search.modes.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Sem eventos de busca registrados ainda.</p>
              ) : (
                <table className="w-full text-left text-[12.5px]">
                  <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                    <tr>
                      <th className="py-2 pr-2">Entrada</th>
                      <th className="py-2 px-2">Buscas</th>
                      <th className="py-2 px-2">Zero-res</th>
                      <th className="py-2 px-2">Erros ASR</th>
                      <th className="py-2 pl-2">p50</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                    {business.search.modes.map((m) => (
                      <tr key={m.inputMode}>
                        <td className="py-2 pr-2 font-medium">{m.inputMode}</td>
                        <td className="py-2 px-2">{m.searches}</td>
                        <td className="py-2 px-2 text-amber-300">{m.zeroResults}</td>
                        <td className="py-2 px-2 text-rose-300">{m.asrErrors}</td>
                        <td className="py-2 pl-2">{fmtMs(m.p50Ms)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </SectionPanel>
          </div>

          {/* Audited is_exempt Management */}
          <SectionPanel
            title="Gestão Auditada de Contas Isentas (is_exempt)"
            subtitle="Qualquer concessão ou revogação grava log permanente em admin_audit_logs"
          >
            <div className="flex flex-wrap gap-2.5">
              <input
                type="text"
                value={exemptQuery}
                onChange={(e) => setExemptQuery(e.target.value)}
                placeholder="Buscar conta por e-mail..."
                className="flex-1 min-w-[200px] rounded-xl border border-[#f7f5ea]/15 bg-black/30 px-3.5 py-2 text-[13px]"
              />
              <input
                type="text"
                value={exemptReason}
                onChange={(e) => setExemptReason(e.target.value)}
                placeholder="Motivo para auditoria (ex.: família, beta tester)..."
                className="flex-1 min-w-[220px] rounded-xl border border-[#f7f5ea]/15 bg-black/30 px-3.5 py-2 text-[13px]"
              />
              <button
                type="button"
                onClick={() => void loadExemptUsers(exemptQuery)}
                className="rounded-xl border border-[#f7f5ea]/20 px-4 py-2 text-[13px] font-semibold hover:bg-[#f7f5ea]/10"
              >
                Buscar
              </button>
            </div>
            {exemptFeedback && <p className="text-[12.5px] text-[#ddf477]">{exemptFeedback}</p>}
            {exemptUsers.length > 0 && (
              <div className="overflow-x-auto">
                <table className="w-full text-left text-[12.5px]">
                  <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                    <tr>
                      <th className="py-2 pr-2">Conta</th>
                      <th className="py-2 px-2">TVs</th>
                      <th className="py-2 px-2">Status</th>
                      <th className="py-2 pl-2 text-right">Ação</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#f7f5ea]/8">
                    {exemptUsers.map((u) => (
                      <tr key={u.id}>
                        <td className="py-2 pr-2">
                          <span className="font-medium text-[#f7f5ea]">{u.email}</span>
                          {u.isAdmin && (
                            <span className="ml-2 rounded bg-[#ddf477]/20 px-1.5 py-0.5 text-[10.5px] text-[#ddf477]">
                              ADMIN
                            </span>
                          )}
                        </td>
                        <td className="py-2 px-2 wihub-tabular">{u.activeDevices}</td>
                        <td className="py-2 px-2">
                          {u.isExempt ? (
                            <span className="text-[#ddf477] font-semibold">Isenta</span>
                          ) : (
                            <span className="text-[#f7f5ea]/55">Padrão</span>
                          )}
                        </td>
                        <td className="py-2 pl-2 text-right">
                          <button
                            type="button"
                            onClick={() => void handleToggleExempt(u.id, !u.isExempt)}
                            className={`rounded-lg px-3 py-1 text-[11.5px] font-semibold ${
                              u.isExempt
                                ? "border border-rose-400/35 text-rose-200 hover:bg-rose-500/15"
                                : "bg-[#ddf477] text-[#081413]"
                            }`}
                          >
                            {u.isExempt ? "Revogar isenção" : "Conceder isenção"}
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </SectionPanel>

          {/* Manual Rollup & 60d/90d Retention Maintenance */}
          <SectionPanel
            title="Retenção LGPD & Rollups Diários (60d / 90d)"
            subtitle="Cron automático diário às 04:00 UTC (vercel.json + CRON_SECRET). Consolida daily_audit_rollups antes de expurgar tabelas brutas >60d e crashes >90d; subscription_events e admin_audit_logs são permanentes."
            action={
              <button
                type="button"
                disabled={runningMaintenance}
                onClick={() => void handleRunMaintenance()}
                className="rounded-xl bg-[#ddf477] px-4 py-2 text-[12.5px] font-bold text-[#081413] hover:brightness-95 disabled:opacity-50"
              >
                {runningMaintenance ? "Executando..." : "Executar Rollup & Expurgo (60d)"}
              </button>
            }
          >
            {maintenanceFeedback ? (
              <p className="text-[12.5px] text-[#ddf477]">{maintenanceFeedback}</p>
            ) : (
              <p className="text-[12.5px] text-[#f7f5ea]/60">
                Use o botão acima para rodar imediatamente o rollup idempotente e a limpeza sob demanda (ação registrada em{" "}
                <code className="text-[#f7f5ea]/80">admin_audit_logs</code>).
              </p>
            )}
          </SectionPanel>

          {/* Webhooks & Operational Health */}
          <div className="grid gap-5 lg:grid-cols-2">
            <SectionPanel title="Últimos Webhooks (Mercado Pago)" subtitle="Assinatura HMAC, status HTTP e resultado">
              {business.recentWebhooks.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Nenhum webhook registrado ainda.</p>
              ) : (
                <div className="overflow-x-auto">
                  <table className="w-full text-left text-[12px]">
                    <thead className="text-[#f7f5ea]/50 border-b border-[#f7f5ea]/10">
                      <tr>
                        <th className="py-1.5 pr-2">Quando</th>
                        <th className="py-1.5 px-2">Status</th>
                        <th className="py-1.5 px-2">Resultado</th>
                        <th className="py-1.5 pl-2">ID</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#f7f5ea]/8 wihub-tabular">
                      {business.recentWebhooks.map((w) => (
                        <tr key={w.id}>
                          <td className="py-1.5 pr-2 text-[#f7f5ea]/65">{fmtDateTime(w.createdAt)}</td>
                          <td className={`py-1.5 px-2 font-semibold ${w.httpStatus >= 400 ? "text-rose-300" : "text-[#ddf477]"}`}>
                            {w.httpStatus} {!w.signatureValid && "(sig!)"}
                          </td>
                          <td className="py-1.5 px-2">{w.outcome}</td>
                          <td className="py-1.5 pl-2 font-mono text-[#f7f5ea]/55">{w.externalId || "—"}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </SectionPanel>

            <SectionPanel title="Saúde Operacional & Trilha Admin" subtitle="Erros de Resend OTP, Google OAuth, API MP, Rate-Limit e admin_audit_logs">
              {business.recentOperational.length === 0 && business.recentAuditLogs.length === 0 ? (
                <p className="text-[13px] text-[#f7f5ea]/50">Nenhum evento operacional ou log administrativo ainda.</p>
              ) : (
                <div className="space-y-2 max-h-72 overflow-auto">
                  {business.recentOperational.map((o) => (
                    <div key={`op-${o.id}`} className="rounded-xl bg-black/25 px-3 py-2 text-[12px]">
                      <div className="flex justify-between gap-2">
                        <span className={o.severity === "error" ? "font-semibold text-rose-300" : "font-semibold text-amber-200"}>
                          {o.category} · {o.code}
                        </span>
                        <span className="text-[#f7f5ea]/45 wihub-tabular">{fmtDateTime(o.createdAt)}</span>
                      </div>
                      {o.message && <div className="mt-0.5 text-[#f7f5ea]/70">{o.message}</div>}
                    </div>
                  ))}
                  {business.recentAuditLogs.map((a) => (
                    <div key={`aud-${a.id}`} className="rounded-xl border border-[#ddf477]/20 bg-[#ddf477]/[0.04] px-3 py-2 text-[12px]">
                      <div className="flex justify-between gap-2">
                        <span className="font-semibold text-[#ddf477]">AUDIT · {a.action}</span>
                        <span className="text-[#f7f5ea]/45 wihub-tabular">{fmtDateTime(a.createdAt)}</span>
                      </div>
                      <div className="mt-0.5 text-[#f7f5ea]/65 font-mono text-[11px]">
                        {a.targetType}:{a.targetId} {JSON.stringify(a.details)}
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </SectionPanel>
          </div>
        </div>
      )}
    </div>
  );
}
