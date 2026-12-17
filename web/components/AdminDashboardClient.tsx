"use client";

import Link from "next/link";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  type AdminAlert,
  type AdminRangeKey,
  type BusinessData,
  type ExemptAccount,
  type LiveFeedData,
  type LiveFeedItem,
  type NocTabId,
  type OpsData,
  type OverviewData,
  type PlayerData,
  type PollIntervalSec,
  type RemoteRulesConfig,
  type SourcesData,
  type StabilityData,
  NocColdStartBar,
  NocKpiCell,
  NocLed,
  NocPanel,
  NocPercentBar,
  NocTtffWaterfall,
  downloadCsvFile,
  downloadJsonFile,
  fmtBrl,
  fmtBytes,
  fmtDateTime,
  fmtDurationSec,
  fmtMs,
  fmtRelativeAge,
  fmtTimeOnly,
  healthColorHex,
} from "./admin/nocPrimitives";

const TABS: Array<{ id: NocTabId; num: string; label: string }> = [
  { id: "overview", num: "01", label: "NOC OVERVIEW" },
  { id: "player", num: "02", label: "PLAYBACK & QOE" },
  { id: "sources", num: "03", label: "SOURCES & RULES" },
  { id: "stability", num: "04", label: "FLEET & STABILITY" },
  { id: "business", num: "05", label: "BUSINESS & BI" },
  { id: "ops", num: "06", label: "OPS & DATABASE" },
];

const REASON_LABELS: Record<string, string> = {
  all: "TODOS OS MOTIVOS",
  zero_sources: "ZERO_SOURCES",
  all_sources_failed: "ALL_SOURCES_FAILED",
  no_digital_yet: "NO_DIGITAL_YET",
  addon_timeout: "ADDON_TIMEOUT",
  torrent_only: "TORRENT_ONLY",
  cam_only: "CAM_ONLY",
  live_all_failed: "LIVE_ALL_FAILED",
};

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
  initialLiveFeed,
}: {
  adminEmail: string;
  initialOverview: OverviewData;
  initialLiveFeed: LiveFeedData;
}) {
  const [activeTab, setActiveTab] = useState<NocTabId>("overview");
  const [range, setRange] = useState<AdminRangeKey>(initialOverview.range);
  const [loading, setLoading] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  // Live polling & cost-control visibility guard
  const [pollSec, setPollSec] = useState<PollIntervalSec>(15);
  const [countdownSec, setCountdownSec] = useState<number>(15);
  const [isTabHidden, setIsTabHidden] = useState<boolean>(false);
  const [clockLabel, setClockLabel] = useState<string>("--:--:--");
  const [lastSyncIso, setLastSyncIso] = useState<string>(
    initialOverview.generatedAt ?? initialLiveFeed.serverTimeIso
  );

  // Data per module
  const [overview, setOverview] = useState<OverviewData>(initialOverview);
  const [liveFeed, setLiveFeed] = useState<LiveFeedData>(initialLiveFeed);
  const [sources, setSources] = useState<SourcesData | null>(null);
  const [reasonFilter, setReasonFilter] = useState<string>("all");
  const [player, setPlayer] = useState<PlayerData | null>(null);
  const [sessionFilter, setSessionFilter] = useState<"all" | "vod" | "live" | "errors">("all");
  const [stability, setStability] = useState<StabilityData | null>(null);
  const [business, setBusiness] = useState<BusinessData | null>(null);
  const [ops, setOps] = useState<OpsData | null>(null);

  // Live Feed Terminal filters
  const [feedSourceFilter, setFeedSourceFilter] = useState<string>("all");
  const [feedQuery, setFeedQuery] = useState<string>("");

  // Remote rules editor state
  const [demotedInput, setDemotedInput] = useState("");
  const [blockedInput, setBlockedInput] = useState("");
  const [deadIptvInput, setDeadIptvInput] = useState("");
  const [rulesNotes, setRulesNotes] = useState("");
  const [savingRules, setSavingRules] = useState(false);
  const [rulesFeedback, setRulesFeedback] = useState<string | null>(null);

  // R8 Mapping & Retrace state
  const [mappingVersionCode, setMappingVersionCode] = useState("35");
  const [mappingAppVersion, setMappingAppVersion] = useState("1.20.1");
  const [mappingFile, setMappingFile] = useState<File | null>(null);
  const [uploadingMapping, setUploadingMapping] = useState(false);
  const [mappingFeedback, setMappingFeedback] = useState<string | null>(null);
  const [retracedMap, setRetracedMap] = useState<Record<string, string>>({});

  // Audited is_exempt account management state
  const [exemptQuery, setExemptQuery] = useState("");
  const [exemptUsers, setExemptUsers] = useState<ExemptAccount[]>([]);
  const [exemptReason, setExemptReason] = useState("");
  const [exemptFeedback, setExemptFeedback] = useState<string | null>(null);

  // Manual rollup & 60d/90d/24h retention maintenance state
  const [runningMaintenance, setRunningMaintenance] = useState(false);
  const [maintenanceOutput, setMaintenanceOutput] = useState<string | null>(null);

  const inFlightRef = useRef(false);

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

  const fetchLiveFeedOnly = useCallback(async () => {
    if (inFlightRef.current) return;
    inFlightRef.current = true;
    try {
      const res = await fetch("/api/admin/live-feed?limit=45", { cache: "no-store" });
      if (res.ok) {
        const json = (await res.json()) as LiveFeedData;
        setLiveFeed(json);
        setLastSyncIso(json.serverTimeIso);
      }
    } catch {
      // Keep previous live feed on transient hiccup
    } finally {
      inFlightRef.current = false;
    }
  }, []);

  const fetchTab = useCallback(
    async (tab: NocTabId, r: AdminRangeKey, reason = reasonFilter, silent = false) => {
      if (inFlightRef.current && silent) return;
      inFlightRef.current = true;
      if (!silent) setLoading(true);
      setErrorMsg(null);
      try {
        if (tab === "overview") {
          const [ovRes, feedRes] = await Promise.all([
            fetch(`/api/admin/overview?range=${r}`, { cache: "no-store" }),
            fetch("/api/admin/live-feed?limit=45", { cache: "no-store" }),
          ]);
          if (!ovRes.ok) throw new Error("HTTP_ERR: /api/admin/overview");
          setOverview((await ovRes.json()) as OverviewData);
          if (feedRes.ok) {
            setLiveFeed((await feedRes.json()) as LiveFeedData);
          }
        } else if (tab === "player") {
          const res = await fetch(`/api/admin/player?range=${r}`, { cache: "no-store" });
          if (!res.ok) throw new Error("HTTP_ERR: /api/admin/player");
          setPlayer((await res.json()) as PlayerData);
        } else if (tab === "sources") {
          const res = await fetch(
            `/api/admin/sources?range=${r}&reason=${encodeURIComponent(reason)}`,
            { cache: "no-store" }
          );
          if (!res.ok) throw new Error("HTTP_ERR: /api/admin/sources");
          const json = (await res.json()) as SourcesData;
          setSources(json);
          syncRulesEditor(json.remoteRules);
        } else if (tab === "stability") {
          const res = await fetch(`/api/admin/stability?range=${r}`, { cache: "no-store" });
          if (!res.ok) throw new Error("HTTP_ERR: /api/admin/stability");
          setStability((await res.json()) as StabilityData);
        } else if (tab === "business") {
          const res = await fetch(`/api/admin/business?range=${r}`, { cache: "no-store" });
          if (!res.ok) throw new Error("HTTP_ERR: /api/admin/business");
          setBusiness((await res.json()) as BusinessData);
        } else if (tab === "ops") {
          const res = await fetch("/api/admin/ops", { cache: "no-store" });
          if (!res.ok) throw new Error("HTTP_ERR: /api/admin/ops");
          setOps((await res.json()) as OpsData);
          await loadExemptUsers(exemptQuery);
        }
        setLastSyncIso(new Date().toISOString());
      } catch (err) {
        if (!silent) {
          setErrorMsg(err instanceof Error ? err.message : "Erro ao consultar telemetria.");
        }
      } finally {
        inFlightRef.current = false;
        if (!silent) setLoading(false);
      }
    },
    [exemptQuery, loadExemptUsers, reasonFilter]
  );

  // Fetch when tab, range or reasonFilter changes
  useEffect(() => {
    void fetchTab(activeTab, range, reasonFilter, false);
  }, [activeTab, range, reasonFilter, fetchTab]);

  // Live clock (1s tick) + visibility-aware cost-controlled polling
  useEffect(() => {
    const updateClock = () => {
      setClockLabel(
        new Date().toLocaleTimeString("pt-BR", {
          hour: "2-digit",
          minute: "2-digit",
          second: "2-digit",
        })
      );
    };
    updateClock();
    const handleVisibility = () => {
      const hidden = document.visibilityState === "hidden";
      setIsTabHidden(hidden);
      if (!hidden && pollSec > 0) {
        setCountdownSec(pollSec);
      }
    };
    document.addEventListener("visibilitychange", handleVisibility);
    const id = window.setInterval(() => {
      updateClock();
      if (document.visibilityState === "hidden" || pollSec === 0) return;
      setCountdownSec((prev) => {
        if (prev <= 1) {
          // Cost guardrail: 5s mode ONLY hits the ultra-light /api/admin/live-feed endpoint.
          // Tab 06 (ops/database) is NEVER queried in automatic polling loops.
          if (pollSec === 5) {
            void fetchLiveFeedOnly();
          } else if (activeTab !== "ops") {
            void fetchTab(activeTab, range, reasonFilter, true);
          } else {
            void fetchLiveFeedOnly();
          }
          return pollSec;
        }
        return prev - 1;
      });
    }, 1000);
    return () => {
      window.clearInterval(id);
      document.removeEventListener("visibilitychange", handleVisibility);
    };
  }, [activeTab, fetchLiveFeedOnly, fetchTab, pollSec, range, reasonFilter]);

  useEffect(() => {
    setCountdownSec(pollSec);
  }, [pollSec]);

  // Keyboard shortcuts: 1-6 switch tabs, R refresh, L toggle live polling
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement | null)?.tagName ?? "";
      if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || e.metaKey || e.ctrlKey || e.altKey) {
        return;
      }
      if (e.key >= "1" && e.key <= "6") {
        const idx = Number(e.key) - 1;
        if (TABS[idx]) {
          e.preventDefault();
          setActiveTab(TABS[idx].id);
        }
      } else if (e.key === "r" || e.key === "R") {
        e.preventDefault();
        void fetchTab(activeTab, range, reasonFilter, false);
      } else if (e.key === "l" || e.key === "L") {
        e.preventDefault();
        setPollSec((prev) => (prev === 0 ? 15 : 0));
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [activeTab, fetchTab, range, reasonFilter]);

  // Handlers
  const handleSaveRemoteRules = async () => {
    setSavingRules(true);
    setRulesFeedback(null);
    try {
      const splitLines = (v: string) =>
        v
          .split(/[\r\n,;]+/)
          .map((s) => s.trim())
          .filter(Boolean);
      const res = await fetch("/api/admin/remote-rules", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          demotedStreamHosts: splitLines(demotedInput),
          blockedStreamHosts: splitLines(blockedInput),
          deadIptvHosts: splitLines(deadIptvInput),
          notes: rulesNotes,
        }),
      });
      const json = (await res.json()) as { ok?: boolean; rules?: RemoteRulesConfig; error?: string };
      if (!res.ok || !json.ok || !json.rules) {
        setRulesFeedback(`ERR: ${json.error || "Falha ao salvar regras remotas."}`);
      } else {
        syncRulesEditor(json.rules);
        setSources((prev) => (prev ? { ...prev, remoteRules: json.rules! } : prev));
        setRulesFeedback(`OK :: RULES v${json.rules.version} PUBLICADAS EM /api/tv/config`);
      }
    } catch {
      setRulesFeedback("ERR :: FALHA DE REDE AO SALVAR REGRAS");
    } finally {
      setSavingRules(false);
    }
  };

  const quickMitigateHost = async (host: string, action: "demote" | "block") => {
    if (!sources) return;
    const current = sources.remoteRules;
    const nextDemoted =
      action === "demote"
        ? Array.from(new Set([...current.demotedStreamHosts, host]))
        : current.demotedStreamHosts.filter((h) => h !== host);
    const nextBlocked =
      action === "block"
        ? Array.from(new Set([...current.blockedStreamHosts, host]))
        : current.blockedStreamHosts;

    setDemotedInput(nextDemoted.join("\n"));
    setBlockedInput(nextBlocked.join("\n"));
    setSavingRules(true);
    setRulesFeedback(null);
    try {
      const res = await fetch("/api/admin/remote-rules", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          demotedStreamHosts: nextDemoted,
          blockedStreamHosts: nextBlocked,
          deadIptvHosts: current.deadIptvHosts,
          notes: `NOC 1-click ${action}: ${host}`,
        }),
      });
      const json = (await res.json()) as { ok?: boolean; rules?: RemoteRulesConfig; error?: string };
      if (res.ok && json.rules) {
        syncRulesEditor(json.rules);
        setSources((prev) => (prev ? { ...prev, remoteRules: json.rules! } : prev));
        setRulesFeedback(`OK :: HOST "${host}" ${action.toUpperCase()} -> RULES v${json.rules.version}`);
      }
    } finally {
      setSavingRules(false);
    }
  };

  const handleUploadMapping = async () => {
    if (!mappingFile) {
      setMappingFeedback("ERR :: SELECIONE O ARQUIVO mapping.txt ANTES DE ENVIAR");
      return;
    }
    setUploadingMapping(true);
    setMappingFeedback(null);
    try {
      const rawText = await mappingFile.text();
      const gzipB64 = await compressTextToGzipBase64(rawText);
      const bodyPayload = gzipB64
        ? {
            versionCode: Number(mappingVersionCode),
            appVersion: mappingAppVersion.trim(),
            mappingGzipBase64: gzipB64,
            filterCriticalOnly: true,
          }
        : {
            versionCode: Number(mappingVersionCode),
            appVersion: mappingAppVersion.trim(),
            mappingText: rawText,
            filterCriticalOnly: true,
          };

      const res = await fetch("/api/admin/mappings", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(bodyPayload),
      });
      const json = (await res.json()) as {
        ok?: boolean;
        keptClasses?: number;
        totalClasses?: number;
        storedBytes?: number;
        error?: string;
      };
      if (!res.ok || !json.ok) {
        setMappingFeedback(`ERR :: ${json.error || "Falha ao enviar mapping.txt"}`);
      } else {
        setMappingFeedback(
          `OK :: MAPPING SALVO (${json.keptClasses}/${json.totalClasses} classes · ${Math.round(
            (json.storedBytes ?? 0) / 1024
          )} KB)`
        );
        setMappingFile(null);
        await fetchTab("stability", range, reasonFilter, false);
      }
    } catch {
      setMappingFeedback("ERR :: FALHA AO PROCESSAR/ENVIAR mapping.txt");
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
        [fingerprint]: `ERR: ${json.error || "mapping não encontrado"}`,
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
        nextValue ? "OK :: IS_EXEMPT=TRUE GRAVADO EM admin_audit_logs" : "OK :: IS_EXEMPT=FALSE REVOGADO"
      );
      setExemptReason("");
      await loadExemptUsers(exemptQuery);
      await fetchTab("ops", range, reasonFilter, false);
    } else {
      setExemptFeedback(`ERR :: ${json.error || "Falha ao atualizar isenção."}`);
    }
  };

  const handleRunMaintenance = async () => {
    setRunningMaintenance(true);
    setMaintenanceOutput(null);
    try {
      const res = await fetch("/api/admin/maintenance", { method: "POST" });
      const json = (await res.json()) as Record<string, unknown>;
      setMaintenanceOutput(JSON.stringify(json, null, 2));
      if (res.ok && json.ok) {
        await fetchTab("ops", range, reasonFilter, false);
      }
    } catch {
      setMaintenanceOutput('{"ok": false, "error": "NETWORK_ERROR"}');
    } finally {
      setRunningMaintenance(false);
    }
  };

  const handleExportCurrent = (format: "json" | "csv") => {
    const stamp = new Date().toISOString().slice(0, 19).replace(/[:T]/g, "-");
    const baseName = `wihub-noc-${activeTab}-${range}-${stamp}`;
    const payload =
      activeTab === "overview"
        ? { overview, liveFeed }
        : activeTab === "player"
        ? player
        : activeTab === "sources"
        ? sources
        : activeTab === "stability"
        ? stability
        : activeTab === "business"
        ? business
        : ops;

    if (!payload) return;
    if (format === "json") {
      downloadJsonFile(`${baseName}.json`, payload);
      return;
    }

    // Pick primary tabular array for CSV export based on active module
    let rows: Array<Record<string, unknown>> = [];
    if (activeTab === "overview") {
      rows = liveFeed.items as unknown as Array<Record<string, unknown>>;
    } else if (activeTab === "player" && player) {
      rows = player.recentSessions as unknown as Array<Record<string, unknown>>;
    } else if (activeTab === "sources" && sources) {
      rows = sources.addonHealth as unknown as Array<Record<string, unknown>>;
    } else if (activeTab === "stability" && stability) {
      rows = stability.fleet as unknown as Array<Record<string, unknown>>;
    } else if (activeTab === "business" && business) {
      rows = business.originAttribution as unknown as Array<Record<string, unknown>>;
    } else if (activeTab === "ops" && ops) {
      rows = ops.database.tables as unknown as Array<Record<string, unknown>>;
    }
    if (rows.length > 0) {
      downloadCsvFile(`${baseName}.csv`, rows);
    } else {
      downloadJsonFile(`${baseName}.json`, payload);
    }
  };

  const jumpFromAlert = (alert: AdminAlert) => {
    if (alert.area === "sources") setActiveTab("sources");
    else if (alert.area === "stability") setActiveTab("stability");
    else setActiveTab("ops");
  };

  // Filtered Live Feed
  const filteredFeedItems = useMemo(() => {
    const q = feedQuery.trim().toLowerCase();
    return liveFeed.items.filter((item) => {
      if (feedSourceFilter !== "all" && item.source !== feedSourceFilter) return false;
      if (q) {
        const hay = `${item.kind} ${item.host} ${item.summary} ${item.meta}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
  }, [feedQuery, feedSourceFilter, liveFeed.items]);

  // Filtered Playback Sessions
  const filteredSessions = useMemo(() => {
    if (!player) return [];
    return player.recentSessions.filter((s) => {
      if (sessionFilter === "vod") return s.mode === "vod";
      if (sessionFilter === "live") return s.mode === "live";
      if (sessionFilter === "errors") return Boolean(s.errorCode || s.abandonedBeforePlay || s.stallTimeoutCount > 0);
      return true;
    });
  }, [player, sessionFilter]);

  const hasCriticalAlert = overview.alerts.some((a) => a.severity === "critical");
  const hasAnyAlert = overview.alerts.length > 0;
  const masterLedStatus = isTabHidden
    ? "warn"
    : hasCriticalAlert
    ? "crit"
    : pollSec === 0
    ? "off"
    : "ok";

  const stickinessPct =
    overview.devices.mauDevices > 0
      ? Math.round((overview.devices.dauDevices / overview.devices.mauDevices) * 100)
      : 0;
  const arrProjectedCents = overview.entitlements.mrrCents * 12;

  // Trend arrays for Overview sparklines
  const sparkDevices = overview.trends.map((t) => t.activeDevices);
  const sparkSessions = overview.trends.map((t) => t.sessions);
  const sparkTtff = overview.trends.map((t) => t.ttffP50Ms ?? 0).filter((v) => v > 0);
  const sparkCrashes = overview.trends.map((t) => t.crashes);

  return (
    <div className="noc-shell min-h-dvh w-full bg-[#000000] text-[#e6e6e6] flex flex-col">
      {/* ================= TOP TELEMETRY COMMAND BAR (STICKY) ================= */}
      <header className="sticky top-0 z-40 border-b border-[#222222] bg-[#050505]">
        <div className="flex flex-wrap items-center justify-between gap-2 px-3 py-2">
          {/* Left: System identity & live status LED */}
          <div className="flex items-center gap-3 min-w-0">
            <div className="flex items-center gap-2 border border-[#222222] bg-[#000000] px-2.5 py-1">
              <NocLed status={masterLedStatus} blink={pollSec > 0 || hasCriticalAlert} />
              <span className="text-[11px] font-bold tracking-[0.14em] text-[#ffffff]">
                {isTabHidden
                  ? "PAUSED [BG]"
                  : hasCriticalAlert
                  ? "ALERTA CRIT"
                  : pollSec > 0
                  ? "LIVE"
                  : "MANUAL"}
              </span>
            </div>

            <div className="flex items-center gap-2 text-[11px] truncate">
              <span className="font-bold tracking-[0.14em] text-[#ddf477]">WIHUB::NOC</span>
              <span className="text-[#333333]">|</span>
              <span className="hidden sm:inline text-[#808080]">PROD·NEON·IAD1</span>
              <span className="hidden lg:inline text-[#333333]">|</span>
              <span className="hidden lg:inline text-[#707070]">{adminEmail}</span>
            </div>
          </div>

          {/* Right: Live clock, polling, range, export & portal exit */}
          <div className="flex flex-wrap items-center gap-1.5 text-[10.5px]">
            <div className="hidden md:flex items-center gap-2 border border-[#1c1c1c] bg-[#000000] px-2 py-1 text-[#999999]">
              <span className="text-[#00d4ff]">{clockLabel} BRT</span>
              <span className="text-[#333333]">/</span>
              <span>
                {pollSec === 0
                  ? "POLL OFF"
                  : isTabHidden
                  ? "BG HOLD"
                  : `NEXT ${String(countdownSec).padStart(2, "0")}s`}
              </span>
            </div>

            {/* Poll selector */}
            <div className="flex border border-[#222222] bg-[#000000]" title="Auto-refresh (pausa automaticamente em aba oculta; 5s consulta apenas /api/admin/live-feed)">
              {([0, 5, 15, 30] as PollIntervalSec[]).map((sec) => (
                <button
                  key={sec}
                  type="button"
                  onClick={() => setPollSec(sec)}
                  className={`px-2 py-1 font-bold uppercase tracking-[0.08em] border-r last:border-r-0 border-[#1c1c1c] ${
                    pollSec === sec
                      ? sec === 0
                        ? "bg-[#222222] text-[#ffffff]"
                        : "bg-[#00ff88] text-[#000000]"
                      : "text-[#777777] hover:text-[#e6e6e6]"
                  }`}
                >
                  {sec === 0 ? "OFF" : sec === 5 ? "5S·FEED" : `${sec}S`}
                </button>
              ))}
            </div>

            {/* Time window selector */}
            <div className="flex border border-[#222222] bg-[#000000]">
              {(["24h", "7d", "30d"] as AdminRangeKey[]).map((r) => (
                <button
                  key={r}
                  type="button"
                  onClick={() => setRange(r)}
                  className={`px-2 py-1 font-bold uppercase tracking-[0.08em] border-r last:border-r-0 border-[#1c1c1c] ${
                    range === r
                      ? "bg-[#ddf477] text-[#000000]"
                      : "text-[#808080] hover:text-[#ffffff]"
                  }`}
                >
                  {r}
                </button>
              ))}
            </div>

            <button
              type="button"
              onClick={() => void fetchTab(activeTab, range, reasonFilter, false)}
              className="border border-[#2a2a2a] bg-[#0a0a0a] px-2.5 py-1 font-bold uppercase tracking-[0.08em] text-[#e6e6e6] hover:border-[#ddf477] hover:text-[#ddf477]"
              title="Atualizar módulo atual (Tecla R)"
            >
              {loading ? "SYNC..." : "SYNC"}
            </button>

            <button
              type="button"
              onClick={() => handleExportCurrent("json")}
              className="hidden sm:inline-block border border-[#222222] bg-[#000000] px-2 py-1 font-semibold uppercase text-[#888888] hover:border-[#00d4ff] hover:text-[#00d4ff]"
            >
              JSON
            </button>
            <button
              type="button"
              onClick={() => handleExportCurrent("csv")}
              className="hidden sm:inline-block border border-[#222222] bg-[#000000] px-2 py-1 font-semibold uppercase text-[#888888] hover:border-[#00d4ff] hover:text-[#00d4ff]"
            >
              CSV
            </button>
            <Link
              href="/conta"
              className="border border-[#222222] bg-[#000000] px-2 py-1 font-semibold uppercase text-[#888888] hover:border-[#ffffff] hover:text-[#ffffff]"
            >
              ← PORTAL
            </Link>
          </div>
        </div>

        {/* ================= 6-MODULE NAVIGATION BAR ================= */}
        <nav className="flex overflow-x-auto border-t border-[#1c1c1c] bg-[#000000]">
          {TABS.map((t) => {
            const active = activeTab === t.id;
            return (
              <button
                key={t.id}
                type="button"
                onClick={() => setActiveTab(t.id)}
                className={`flex items-center gap-2 whitespace-nowrap border-r border-[#1c1c1c] px-3.5 py-2 text-[11px] font-bold uppercase tracking-[0.1em] transition-colors ${
                  active
                    ? "bg-[#ddf477] text-[#000000]"
                    : "bg-[#000000] text-[#888888] hover:bg-[#0c0c0c] hover:text-[#ffffff]"
                }`}
              >
                <span className={active ? "text-[#000000]/70" : "text-[#555555]"}>[{t.num}]</span>
                <span>{t.label}</span>
              </button>
            );
          })}
          <div className="ml-auto hidden xl:flex items-center gap-3 px-3 text-[10px] text-[#555555] whitespace-nowrap">
            <span>KEYS: [1-6] MOD · [R] SYNC · [L] LIVE</span>
            <span>|</span>
            <span>LAST SYNC {fmtTimeOnly(lastSyncIso)}</span>
          </div>
        </nav>
      </header>

      {/* ================= ACTIVE INCIDENT TICKER STRIP ================= */}
      {hasAnyAlert && (
        <div
          className={`border-b px-3 py-2 ${
            hasCriticalAlert
              ? "border-[#ff3355] bg-[#160307]"
              : "border-[#ffb000]/60 bg-[#140d00]"
          }`}
        >
          <div className="flex flex-wrap items-center gap-2">
            <div className="flex items-center gap-2 pr-2 border-r border-[#333333]">
              <NocLed status={hasCriticalAlert ? "crit" : "warn"} blink />
              <span
                className={`text-[10.5px] font-bold uppercase tracking-[0.14em] ${
                  hasCriticalAlert ? "text-[#ff3355]" : "text-[#ffb000]"
                }`}
              >
                INCIDENTS ({overview.alerts.length})
              </span>
            </div>
            {overview.alerts.map((al) => (
              <button
                key={al.id}
                type="button"
                onClick={() => jumpFromAlert(al)}
                className={`flex items-center gap-2 border px-2 py-0.5 text-left text-[11px] hover:brightness-125 ${
                  al.severity === "critical"
                    ? "border-[#ff3355]/60 bg-[#000000] text-[#ff8a9b]"
                    : "border-[#ffb000]/50 bg-[#000000] text-[#ffd166]"
                }`}
              >
                <span className="font-bold uppercase">[{al.severity === "critical" ? "CRIT" : "WARN"}]</span>
                <span className="text-[#f0f0f0]">{al.title}</span>
                <span className="hidden lg:inline text-[#888888]">— {al.detail}</span>
              </button>
            ))}
          </div>
        </div>
      )}

      {errorMsg && (
        <div className="border-b border-[#ff3355] bg-[#1a0508] px-4 py-2 text-[11.5px] text-[#ff6b81]">
          [ERROR] {errorMsg}
        </div>
      )}

      {/* ================= MAIN WORKSPACE ================= */}
      <main className="flex-1 w-full max-w-[1600px] mx-auto p-3 space-y-3">
        {/* ================================================================ */}
        {/* MODULE 01: NOC OVERVIEW                                          */}
        {/* ================================================================ */}
        {activeTab === "overview" && (
          <div className="space-y-3">
            {/* 8-Cell Executive + SRE Strip */}
            <div className="grid grid-cols-2 md:grid-cols-4 gap-2">
              <NocKpiCell
                code="SYS.01"
                label="ONLINE / DAU / WAU / MAU"
                value={`${overview.devices.onlineNow} · ${overview.devices.dauDevices}/${overview.devices.wauDevices}/${overview.devices.mauDevices}`}
                sub={`${overview.devices.activeTotal} TVs · Stickiness DAU/MAU ${stickinessPct}%`}
                tone="ok"
                led={overview.devices.onlineNow > 0 ? "ok" : "off"}
                sparkline={sparkDevices}
                sparkColor="#00ff88"
              />
              <NocKpiCell
                code="QOE.01"
                label="PLAY SUCCESS SLA"
                value={overview.quality.playSuccessPct != null ? `${overview.quality.playSuccessPct}%` : "—"}
                sub={`${overview.quality.totalSessions} sessões · ${overview.quality.watchedHours}h assistidas`}
                tone={
                  overview.quality.playSuccessPct == null
                    ? "default"
                    : overview.quality.playSuccessPct >= 90
                    ? "ok"
                    : overview.quality.playSuccessPct >= 70
                    ? "warn"
                    : "crit"
                }
                sparkline={sparkSessions}
                sparkColor="#ddf477"
              />
              <NocKpiCell
                code="QOE.02"
                label="TTFF MEDIANO (P50)"
                value={fmtMs(overview.quality.ttffP50Ms)}
                sub="Intenção Play → 1º frame no ExoPlayer"
                tone={
                  overview.quality.ttffP50Ms == null
                    ? "default"
                    : overview.quality.ttffP50Ms >= 8000
                    ? "crit"
                    : overview.quality.ttffP50Ms >= 4000
                    ? "warn"
                    : "ok"
                }
                sparkline={sparkTtff}
                sparkColor="#00d4ff"
              />
              <NocKpiCell
                code="TV.01"
                label="COLD START (P50)"
                value={fmtMs(overview.quality.coldStartP50Ms)}
                sub={`${overview.quality.coldStartBoots} boots · ${overview.quality.coldStartHitCap6s} bateram cap 6s`}
                tone={
                  overview.quality.coldStartHitCap6s > 0
                    ? "warn"
                    : overview.quality.coldStartP50Ms != null
                    ? "ok"
                    : "default"
                }
                led={overview.quality.coldStartHitCap6s > 0 ? "warn" : "ok"}
              />
              <NocKpiCell
                code="STB.01"
                label="CRASH-FREE DEVICES"
                value={`${overview.quality.crashFreeDevicesPct}%`}
                sub={`${overview.quality.totalCrashes} crash/ANR/LMK em ${overview.quality.impactedCrashDevices} TV(s)`}
                tone={overview.quality.totalCrashes === 0 ? "ok" : "crit"}
                led={overview.quality.totalCrashes === 0 ? "ok" : "crit"}
                sparkline={sparkCrashes}
                sparkColor="#ff3355"
              />
              <NocKpiCell
                code="BIZ.01"
                label={`RECEITA PROD (${range})`}
                value={fmtBrl(overview.revenue.revenueCents)}
                sub={`${overview.revenue.approvedCount} prod · ticket ${fmtBrl(overview.revenue.avgTicketCents)} · sandbox: ${overview.revenue.sandboxApprovedCount} (${fmtBrl(overview.revenue.sandboxRevenueCents)})`}
                tone="lime"
              />
              <NocKpiCell
                code="BIZ.02"
                label="MRR / ARR PROJETADO"
                value={fmtBrl(overview.entitlements.mrrCents)}
                sub={`ARR ${fmtBrl(arrProjectedCents)} · ${overview.entitlements.recurringActiveCount} recorrente(s)`}
                tone="info"
              />
              <NocKpiCell
                code="SRC.01"
                label={`SEM FONTE (${range})`}
                value={overview.quality.missingSourceAttempts}
                sub={`${overview.users.total} contas (+${overview.users.newInRange} novas · ${overview.users.exempt} isentas)`}
                tone={overview.quality.missingSourceAttempts > 0 ? "warn" : "default"}
              />
            </div>

            {/* Live Telemetry Terminal */}
            <NocPanel
              code="// 01.1"
              title="LIVE TELEMETRY STREAM"
              subtitle={`${filteredFeedItems.length} eventos · zero-PII · auto-pausa em background`}
              status={pollSec > 0 && !isTabHidden ? "ok" : "off"}
              noPadding
              action={
                <>
                  <div className="flex border border-[#222222] bg-[#000000] text-[10px]">
                    {[
                      { k: "all", l: "ALL" },
                      { k: "playback", l: "PLAY" },
                      { k: "source_health", l: "SRC" },
                      { k: "missing", l: "MISS" },
                      { k: "telemetry", l: "TV" },
                      { k: "search", l: "SRCH" },
                      { k: "crash", l: "CRASH" },
                    ].map((f) => (
                      <button
                        key={f.k}
                        type="button"
                        onClick={() => setFeedSourceFilter(f.k)}
                        className={`px-2 py-0.5 font-bold border-r last:border-r-0 border-[#1c1c1c] ${
                          feedSourceFilter === f.k
                            ? "bg-[#ddf477] text-[#000000]"
                            : "text-[#777777] hover:text-[#ffffff]"
                        }`}
                      >
                        {f.l}
                      </button>
                    ))}
                  </div>
                  <input
                    type="text"
                    value={feedQuery}
                    onChange={(e) => setFeedQuery(e.target.value)}
                    placeholder="grep host / erro / título..."
                    className="w-40 sm:w-52 border border-[#222222] bg-[#000000] px-2 py-0.5 text-[11px] text-[#e6e6e6] placeholder:text-[#555555] focus:border-[#ddf477] focus:outline-none"
                  />
                </>
              }
            >
              <div className="max-h-[340px] overflow-auto bg-[#000000] divide-y divide-[#121212] text-[11px]">
                {filteredFeedItems.length === 0 ? (
                  <div className="px-4 py-6 text-[#555555]">
                    $ tail -f telemetry.stream :: nenhum evento corresponde ao filtro atual.
                  </div>
                ) : (
                  filteredFeedItems.map((ev: LiveFeedItem) => {
                    const sevColor =
                      ev.severity === "crit"
                        ? "text-[#ff3355]"
                        : ev.severity === "warn"
                        ? "text-[#ffb000]"
                        : ev.severity === "ok"
                        ? "text-[#00ff88]"
                        : "text-[#00d4ff]";
                    return (
                      <div
                        key={ev.id}
                        className="grid grid-cols-[68px_12px_138px_190px_1fr] items-center gap-2 px-3 py-1.5 hover:bg-[#0b0b0b]"
                      >
                        <span className="text-[#555555]">{fmtTimeOnly(ev.ts)}</span>
                        <NocLed status={ev.severity} blink={ev.severity === "crit"} />
                        <span className={`font-bold truncate ${sevColor}`}>{ev.kind}</span>
                        <span className="text-[#a0a0a0] truncate" title={ev.host}>
                          {ev.host}
                        </span>
                        <span className="truncate text-[#e0e0e0]" title={`${ev.summary} · ${ev.meta}`}>
                          {ev.summary}{" "}
                          <span className="text-[#707070]">{ev.meta}</span>
                        </span>
                      </div>
                    );
                  })
                )}
              </div>
            </NocPanel>

            {/* Bottom Grid: Entitlements + APK Versions */}
            <div className="grid gap-3 lg:grid-cols-2">
              <NocPanel code="// 01.2" title="DISTRIBUIÇÃO DE LICENÇAS" subtitle="estado em tempo real no Neon">
                <div className="grid grid-cols-5 gap-2">
                  {[
                    { k: "TRIAL", v: overview.entitlements.trial, c: "text-[#00d4ff]" },
                    { k: "ATIVO", v: overview.entitlements.activePaid, c: "text-[#00ff88]" },
                    { k: "CARÊNCIA", v: overview.entitlements.gracePeriod, c: "text-[#ffb000]" },
                    { k: "PAUSADO", v: overview.entitlements.paused, c: "text-[#777777]" },
                    { k: "ISENTO", v: overview.entitlements.exempt, c: "text-[#ddf477]" },
                  ].map((s) => (
                    <div key={s.k} className="border border-[#1c1c1c] bg-[#000000] p-2.5">
                      <div className="text-[9.5px] uppercase tracking-[0.12em] text-[#666666]">{s.k}</div>
                      <div className={`mt-1 text-[20px] font-bold ${s.c}`}>{s.v}</div>
                    </div>
                  ))}
                </div>
              </NocPanel>

              <NocPanel code="// 01.3" title="VERSÕES APK NO PARQUE" subtitle="dispositivos ativos por app_version" noPadding>
                <div className="overflow-x-auto">
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase tracking-[0.1em] text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Versão</th>
                        <th className="px-3 py-2 text-right">TVs Totais</th>
                        <th className="px-3 py-2 text-right">Ativas 7D</th>
                        <th className="px-3 py-2">Participação</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {overview.versions.map((v) => {
                        const pct =
                          overview.devices.activeTotal > 0
                            ? (v.devices / overview.devices.activeTotal) * 100
                            : 0;
                        return (
                          <tr key={v.appVersion} className="hover:bg-[#0a0a0a]">
                            <td className="px-3 py-1.5 font-bold text-[#f0f0f0]">v{v.appVersion}</td>
                            <td className="px-3 py-1.5 text-right text-[#a0a0a0]">{v.devices}</td>
                            <td className="px-3 py-1.5 text-right font-bold text-[#ddf477]">{v.active7d}</td>
                            <td className="px-3 py-1.5">
                              <NocPercentBar pct={pct} warnBelow={0} critBelow={0} />
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </NocPanel>
            </div>
          </div>
        )}

        {/* ================================================================ */}
        {/* MODULE 02: PLAYBACK & QOE                                        */}
        {/* ================================================================ */}
        {activeTab === "player" && player && (
          <div className="space-y-3">
            <div className="grid grid-cols-2 lg:grid-cols-4 gap-2">
              <NocKpiCell
                code="VOD.01"
                label="VOD TTFF (P50 / P95)"
                value={`${fmtMs(player.vod.ttffP50Ms)} / ${fmtMs(player.vod.ttffP95Ms)}`}
                sub={`Resolve ${fmtMs(player.vod.resolveP50Ms)} · Probe ${fmtMs(player.vod.probeP50Ms)} · Buffer ${fmtMs(player.vod.bufferP50Ms)}`}
                tone={(player.vod.ttffP50Ms ?? 0) >= 8000 ? "crit" : (player.vod.ttffP50Ms ?? 0) >= 4000 ? "warn" : "ok"}
              />
              <NocKpiCell
                code="VOD.02"
                label="REBUFFER RATIO & STALLS"
                value={`${player.vod.rebufferRatioPct}%`}
                sub={`${player.vod.totalRebuffers} rebuffers · ${player.vod.stallTimeouts} watchdog timeouts`}
                tone={player.vod.stallTimeouts > 0 ? "crit" : player.vod.totalRebuffers > 0 ? "warn" : "ok"}
              />
              <NocKpiCell
                code="VOD.03"
                label="ERRO / ABANDONO / CONCLUSÃO"
                value={`${player.vod.errorPct}% ERR`}
                sub={`Abandono ${player.vod.abandonmentPct}% · Decoder ${player.vod.decoderErrors} · Concl. ${player.vod.completionPct}%`}
                tone={player.vod.errorPct >= 20 ? "crit" : player.vod.errorPct > 0 ? "warn" : "ok"}
              />
              <NocKpiCell
                code="LIVE.01"
                label="TV AO VIVO (TTFF P50)"
                value={fmtMs(player.live.ttffP50Ms)}
                sub={`${player.live.sessions} sessões · ${player.live.watchedHours}h · erro ${player.live.errorPct}% · stalls ${player.live.stallTimeouts}`}
                tone="info"
              />
            </div>

            {/* Aggregate TTFF Waterfall Breakdown */}
            <NocPanel
              code="// 02.1"
              title="TTFF MEDIANO WATERFALL (VOD)"
              subtitle="quebra exata entre resolução do add-on, probe HTTP e buffer inicial do ExoPlayer"
            >
              <div className="space-y-2">
                <NocTtffWaterfall
                  resolveMs={player.vod.resolveP50Ms}
                  probeMs={player.vod.probeP50Ms}
                  bufferMs={player.vod.bufferP50Ms}
                  totalMs={player.vod.ttffP50Ms}
                  maxScaleMs={Math.max(10000, player.vod.ttffP95Ms ?? 10000)}
                />
                <div className="flex flex-wrap gap-4 text-[10px] text-[#777777] pt-1">
                  <span className="flex items-center gap-1.5">
                    <span className="inline-block h-2 w-2 bg-[#00d4ff]" /> SOURCE RESOLVE ({fmtMs(player.vod.resolveP50Ms)})
                  </span>
                  <span className="flex items-center gap-1.5">
                    <span className="inline-block h-2 w-2 bg-[#ffb000]" /> HTTP PROBE ({fmtMs(player.vod.probeP50Ms)})
                  </span>
                  <span className="flex items-center gap-1.5">
                    <span className="inline-block h-2 w-2 bg-[#ddf477]" /> EXOPLAYER BUFFER ({fmtMs(player.vod.bufferP50Ms)})
                  </span>
                </div>
              </div>
            </NocPanel>

            {/* Playback Session Inspector */}
            <NocPanel
              code="// 02.2"
              title="PLAYBACK SESSION INSPECTOR"
              subtitle={`últimas ${filteredSessions.length} sessões com waterfall TTFF inline (zero-PII)`}
              noPadding
              action={
                <div className="flex border border-[#222222] bg-[#000000] text-[10px]">
                  {(["all", "vod", "live", "errors"] as const).map((f) => (
                    <button
                      key={f}
                      type="button"
                      onClick={() => setSessionFilter(f)}
                      className={`px-2 py-0.5 font-bold uppercase border-r last:border-r-0 border-[#1c1c1c] ${
                        sessionFilter === f ? "bg-[#ddf477] text-[#000000]" : "text-[#777777] hover:text-[#ffffff]"
                      }`}
                    >
                      {f}
                    </button>
                  ))}
                </div>
              }
            >
              {filteredSessions.length === 0 ? (
                <div className="p-4 text-[11px] text-[#555555]">Nenhuma sessão corresponde ao filtro no período.</div>
              ) : (
                <div className="overflow-x-auto">
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase tracking-[0.09em] text-[#666666]">
                      <tr>
                        <th className="px-2.5 py-2">Hora</th>
                        <th className="px-2.5 py-2">Título / Modo</th>
                        <th className="px-2.5 py-2">TV / Origem</th>
                        <th className="px-2.5 py-2">Mirror</th>
                        <th className="px-2.5 py-2">TTFF Waterfall</th>
                        <th className="px-2.5 py-2">Vídeo / Sub</th>
                        <th className="px-2.5 py-2 text-right">Assistido</th>
                        <th className="px-2.5 py-2">Status / Erro</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {filteredSessions.map((s) => (
                        <tr key={s.id} className="hover:bg-[#0a0a0a]">
                          <td className="px-2.5 py-2 text-[#666666] whitespace-nowrap">
                            {fmtTimeOnly(s.occurredAt)}
                          </td>
                          <td className="px-2.5 py-2">
                            <div className="font-bold text-[#f0f0f0] max-w-[210px] truncate" title={s.title}>
                              {s.title}
                            </div>
                            <div className="text-[10px] text-[#666666]">
                              {s.mode.toUpperCase()} · {s.contentId}
                            </div>
                          </td>
                          <td className="px-2.5 py-2">
                            <div className="text-[#cccccc]">
                              {s.deviceName}{" "}
                              {s.isLowRam && (
                                <span className="border border-[#ffb000]/50 px-1 text-[9px] text-[#ffb000]">
                                  LOW-RAM
                                </span>
                              )}
                            </div>
                            <div className="text-[10px] text-[#666666]">
                              {s.originSurface || "direct"} · v{s.appVersion}
                            </div>
                          </td>
                          <td className="px-2.5 py-2 font-semibold text-[#00d4ff]">{s.sourceHost || "—"}</td>
                          <td className="px-2.5 py-2">
                            <NocTtffWaterfall
                              resolveMs={s.sourceResolveMs}
                              probeMs={s.probeMs}
                              bufferMs={s.playerBufferMs}
                              totalMs={s.ttffMs}
                            />
                          </td>
                          <td className="px-2.5 py-2 text-[10.5px] text-[#a0a0a0] whitespace-nowrap">
                            <div>
                              {s.videoResolution || "—"} {s.audioProfile && `· ${s.audioProfile}`}
                            </div>
                            <div className="text-[#666666]">sub: {s.subtitleMode}</div>
                          </td>
                          <td className="px-2.5 py-2 text-right whitespace-nowrap">
                            <div className="text-[#e6e6e6]">{fmtDurationSec(s.watchedMs)}</div>
                            <div className="text-[10px] text-[#666666]">
                              rb:{s.rebufferCount} fo:{s.failoverCount}
                            </div>
                          </td>
                          <td className="px-2.5 py-2 whitespace-nowrap">
                            {s.errorCode ? (
                              <span className="inline-flex items-center gap-1.5 border border-[#ff3355]/60 bg-[#180307] px-1.5 py-0.5 text-[10px] font-bold text-[#ff5c77]">
                                <NocLed status="crit" />
                                {s.errorCode}
                              </span>
                            ) : s.abandonedBeforePlay ? (
                              <span className="border border-[#ffb000]/50 px-1.5 py-0.5 text-[10px] text-[#ffb000]">
                                ABANDONED
                              </span>
                            ) : (
                              <span className="inline-flex items-center gap-1.5 border border-[#00ff88]/40 bg-[#02140b] px-1.5 py-0.5 text-[10px] font-bold text-[#00ff88]">
                                <NocLed status="ok" />
                                {s.completed ? "COMPLETED" : "OK"}
                              </span>
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </NocPanel>

            <div className="grid gap-3 lg:grid-cols-2">
              <NocPanel code="// 02.3" title="ERROS EXOPLAYER POR CÓDIGO" noPadding>
                {player.errorBreakdown.length === 0 ? (
                  <div className="p-4 text-[11px] text-[#555555]">0 erros de player neste período.</div>
                ) : (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Código</th>
                        <th className="px-3 py-2">Modo</th>
                        <th className="px-3 py-2 text-right">Qtd</th>
                        <th className="px-3 py-2 text-right">TVs</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {player.errorBreakdown.map((e) => (
                        <tr key={`${e.errorCode}-${e.mode}`}>
                          <td className="px-3 py-1.5 font-bold text-[#ff3355]">{e.errorCode}</td>
                          <td className="px-3 py-1.5 uppercase text-[#888888]">{e.mode}</td>
                          <td className="px-3 py-1.5 text-right font-bold">{e.count}</td>
                          <td className="px-3 py-1.5 text-right text-[#888888]">{e.devices}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>

              <NocPanel code="// 02.4" title="LEGENDAS & QOE POR VERSÃO">
                <div className="grid grid-cols-3 gap-2 mb-3">
                  {player.subtitleDist.map((s) => (
                    <div key={s.mode} className="border border-[#1c1c1c] bg-[#000000] p-2">
                      <div className="text-[9.5px] uppercase text-[#666666]">SUB::{s.mode}</div>
                      <div className="text-[18px] font-bold text-[#f0f0f0]">{s.sessions}</div>
                    </div>
                  ))}
                </div>
                {player.byVersion.length > 0 && (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="py-1.5">APK</th>
                        <th className="py-1.5 text-right">Sessões</th>
                        <th className="py-1.5 text-right">Erros</th>
                        <th className="py-1.5 text-right">TTFF P50</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {player.byVersion.map((v) => (
                        <tr key={v.appVersion}>
                          <td className="py-1.5 font-bold">v{v.appVersion}</td>
                          <td className="py-1.5 text-right">{v.sessions}</td>
                          <td className="py-1.5 text-right text-[#ff3355]">{v.errored}</td>
                          <td className="py-1.5 text-right text-[#00d4ff]">{fmtMs(v.ttffP50Ms)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>
            </div>

            <div className="grid gap-3 lg:grid-cols-2">
              <NocPanel code="// 02.5" title="PLAYLISTS IPTV (M3U)" subtitle="saúde de sync" noPadding>
                {player.iptvPlaylists.length === 0 ? (
                  <div className="p-4 text-[11px] text-[#555555]">Nenhum sync de playlist M3U no período.</div>
                ) : (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Host</th>
                        <th className="px-3 py-2">Sucesso</th>
                        <th className="px-3 py-2 text-right">Canais</th>
                        <th className="px-3 py-2 text-right">P50</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {player.iptvPlaylists.map((pl) => (
                        <tr key={pl.host}>
                          <td className="px-3 py-1.5 font-bold">{pl.host}</td>
                          <td className="px-3 py-1.5">
                            <NocPercentBar pct={pl.successPct} />
                          </td>
                          <td className="px-3 py-1.5 text-right">{pl.avgChannels ?? "—"}</td>
                          <td className="px-3 py-1.5 text-right text-[#888888]">{fmtMs(pl.p50Ms)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>

              <NocPanel code="// 02.6" title="CANAIS AO VIVO COM FALHA" noPadding>
                {player.failingLiveChannels.length === 0 ? (
                  <div className="p-4 text-[11px] text-[#555555]">0 falhas de canal ao vivo reportadas.</div>
                ) : (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Canal</th>
                        <th className="px-3 py-2">Host</th>
                        <th className="px-3 py-2 text-right">Falhas / Tent.</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {player.failingLiveChannels.map((ch) => (
                        <tr key={`${ch.channelName}-${ch.sourceHost}`}>
                          <td className="px-3 py-1.5 font-bold">{ch.channelName}</td>
                          <td className="px-3 py-1.5 text-[#888888]">{ch.sourceHost}</td>
                          <td className="px-3 py-1.5 text-right font-bold text-[#ff3355]">
                            {ch.failures} / {ch.attempts}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>
            </div>
          </div>
        )}

        {/* ================================================================ */}
        {/* MODULE 03: SOURCES & REMOTE RULES                                */}
        {/* ================================================================ */}
        {activeTab === "sources" && sources && (
          <div className="space-y-3">
            {/* Add-ons & APIs Semaphore (with avgItems, ZERO-YIELD & errorKinds!) */}
            <NocPanel
              code="// 03.1"
              title="SEMÁFORO DE ADD-ONS & APIS EXTERNAS"
              subtitle="detecta degradação HTTP, exceções e falsos positivos ZERO-YIELD (200 OK com 0 itens)"
              status={
                sources.addonHealth.some((a) => a.successPct < 65)
                  ? "crit"
                  : sources.addonHealth.some((a) => a.zeroYield || a.successPct < 90)
                  ? "warn"
                  : "ok"
              }
              noPadding
            >
              {sources.addonHealth.length === 0 ? (
                <div className="p-4 text-[11px] text-[#555555]">Sem medições de add-ons no período.</div>
              ) : (
                <div className="overflow-x-auto">
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase tracking-[0.09em] text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Host</th>
                        <th className="px-3 py-2">Tipo</th>
                        <th className="px-3 py-2 text-right">Reqs</th>
                        <th className="px-3 py-2">Saúde</th>
                        <th className="px-3 py-2 text-right">Itens Méd.</th>
                        <th className="px-3 py-2 text-right">P50 / P95 / MAX</th>
                        <th className="px-3 py-2">Erros / Flags</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {sources.addonHealth.map((a) => (
                        <tr key={`${a.host}-${a.kind}`} className="hover:bg-[#0a0a0a]">
                          <td className="px-3 py-2 font-bold text-[#f0f0f0]">{a.host}</td>
                          <td className="px-3 py-2 uppercase text-[#888888]">{a.kind}</td>
                          <td className="px-3 py-2 text-right">{a.requests}</td>
                          <td className="px-3 py-2">
                            <NocPercentBar pct={a.successPct} />
                          </td>
                          <td className="px-3 py-2 text-right">
                            {a.zeroYield ? (
                              <span className="border border-[#ffb000] bg-[#1a1100] px-1.5 py-0.5 text-[10px] font-bold text-[#ffb000]">
                                0 · ZERO-YIELD
                              </span>
                            ) : (
                              <span className="text-[#cccccc]">{a.avgItems ?? "—"}</span>
                            )}
                          </td>
                          <td className="px-3 py-2 text-right text-[#a0a0a0] whitespace-nowrap">
                            {fmtMs(a.p50Ms)} / {fmtMs(a.p95Ms)} / <span className="text-[#666666]">{fmtMs(a.maxMs)}</span>
                          </td>
                          <td className="px-3 py-2">
                            <div className="flex flex-wrap gap-1">
                              {a.timeouts > 0 && (
                                <span className="border border-[#ffb000]/60 px-1.5 py-0.5 text-[9.5px] text-[#ffb000]">
                                  TIMEOUT:{a.timeouts}
                                </span>
                              )}
                              {a.errorKinds.map((ek) => (
                                <span
                                  key={ek}
                                  className="border border-[#ff3355]/70 bg-[#1a0408] px-1.5 py-0.5 text-[9.5px] font-bold text-[#ff5c77]"
                                >
                                  {ek}
                                </span>
                              ))}
                              {a.timeouts === 0 && a.errorKinds.length === 0 && !a.zeroYield && (
                                <span className="text-[#00ff88] text-[10px]">NOMINAL</span>
                              )}
                            </div>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </NocPanel>

            <div className="grid gap-3 lg:grid-cols-2">
              {/* Mirrors + 1-Click Mitigation */}
              <NocPanel
                code="// 03.2"
                title="SAÚDE POR MIRROR / HOST DE STREAM"
                subtitle="mitigação remota 1-clique via /api/tv/config"
                noPadding
              >
                {sources.mirrorHealth.length === 0 ? (
                  <div className="p-4 text-[11px] text-[#555555]">Sem medições de mirrors no período.</div>
                ) : (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Mirror</th>
                        <th className="px-3 py-2">Sucesso</th>
                        <th className="px-3 py-2 text-right">P50 / P95</th>
                        <th className="px-3 py-2 text-right">Ação Remota</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {sources.mirrorHealth.map((m) => (
                        <tr key={m.host} className="hover:bg-[#0a0a0a]">
                          <td className="px-3 py-2">
                            <div className="font-bold text-[#00d4ff]">{m.host}</div>
                            {m.errorKinds.length > 0 && (
                              <div className="text-[9.5px] text-[#ff5c77]">{m.errorKinds.join(", ")}</div>
                            )}
                          </td>
                          <td className="px-3 py-2">
                            <NocPercentBar pct={m.successPct} />
                            <div className="text-[9.5px] text-[#666666]">
                              reqs:{m.requests} non_media:{m.nonMediaErrors}
                            </div>
                          </td>
                          <td className="px-3 py-2 text-right text-[#888888]">
                            {fmtMs(m.p50Ms)} / {fmtMs(m.p95Ms)}
                          </td>
                          <td className="px-3 py-2 text-right space-x-1 whitespace-nowrap">
                            {m.host !== "custom_host" && (
                              <>
                                <button
                                  type="button"
                                  onClick={() => void quickMitigateHost(m.host, "demote")}
                                  className="border border-[#ffb000]/60 px-2 py-0.5 text-[10px] font-bold uppercase text-[#ffb000] hover:bg-[#ffb000] hover:text-[#000000]"
                                >
                                  DEMOTE
                                </button>
                                <button
                                  type="button"
                                  onClick={() => void quickMitigateHost(m.host, "block")}
                                  className="border border-[#ff3355]/60 px-2 py-0.5 text-[10px] font-bold uppercase text-[#ff3355] hover:bg-[#ff3355] hover:text-[#000000]"
                                >
                                  BLOCK
                                </button>
                              </>
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>

              {/* Missing Source Ranking + Catalog Refresh Health */}
              <NocPanel
                code="// 03.3"
                title="FILMES & SÉRIES SEM FONTE (DEMANDA FRUSTRADA)"
                subtitle={`catalog_refresh: ${sources.catalogTranslation.refreshes} · degraded_saved: ${sources.catalogTranslation.degradedSavedTotal}`}
                noPadding
                action={
                  <select
                    value={reasonFilter}
                    onChange={(e) => setReasonFilter(e.target.value)}
                    className="border border-[#222222] bg-[#000000] px-2 py-0.5 text-[10px] font-bold uppercase text-[#e6e6e6]"
                  >
                    {Object.entries(REASON_LABELS).map(([k, l]) => (
                      <option key={k} value={k}>
                        {l}
                      </option>
                    ))}
                  </select>
                }
              >
                {sources.missingRanking.length === 0 ? (
                  <div className="p-4 text-[11px] text-[#555555]">0 títulos sem fonte neste período.</div>
                ) : (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Título / ID</th>
                        <th className="px-3 py-2">Motivo</th>
                        <th className="px-3 py-2 text-right">Tent.</th>
                        <th className="px-3 py-2 text-right">TVs</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {sources.missingRanking.map((m) => (
                        <tr key={`${m.contentId}-${m.reason}`}>
                          <td className="px-3 py-1.5">
                            <div className="font-bold text-[#f0f0f0]">{m.title}</div>
                            <div className="text-[10px] text-[#666666]">
                              {m.contentId} · {m.mediaType}
                            </div>
                          </td>
                          <td className="px-3 py-1.5 font-bold uppercase text-[#ffb000]">{m.reason}</td>
                          <td className="px-3 py-1.5 text-right font-bold text-[#ddf477]">{m.attempts}</td>
                          <td className="px-3 py-1.5 text-right text-[#888888]">{m.uniqueDevices}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>
            </div>

            {/* Remote Rules Editor */}
            <NocPanel
              code="// 03.4"
              title={`REGRAS REMOTAS ATIVAS (REMOTE_RULES v${sources.remoteRules.version})`}
              subtitle="entregues em GET /api/tv/config e persistidas em disco na TV — 1 host por linha"
              status="lime"
            >
              <div className="grid gap-3 md:grid-cols-3">
                <label className="space-y-1 text-[10.5px]">
                  <span className="font-bold uppercase tracking-[0.1em] text-[#ffb000]">
                    DEMOTED_STREAM_HOSTS
                  </span>
                  <textarea
                    rows={4}
                    value={demotedInput}
                    onChange={(e) => setDemotedInput(e.target.value)}
                    placeholder="badger"
                    className="w-full border border-[#222222] bg-[#000000] p-2.5 text-[11.5px] text-[#e6e6e6] focus:border-[#ffb000] focus:outline-none"
                  />
                </label>
                <label className="space-y-1 text-[10.5px]">
                  <span className="font-bold uppercase tracking-[0.1em] text-[#ff3355]">
                    BLOCKED_STREAM_HOSTS
                  </span>
                  <textarea
                    rows={4}
                    value={blockedInput}
                    onChange={(e) => setBlockedInput(e.target.value)}
                    placeholder="broken.mirror.example"
                    className="w-full border border-[#222222] bg-[#000000] p-2.5 text-[11.5px] text-[#e6e6e6] focus:border-[#ff3355] focus:outline-none"
                  />
                </label>
                <label className="space-y-1 text-[10.5px]">
                  <span className="font-bold uppercase tracking-[0.1em] text-[#ddf477]">
                    DEAD_IPTV_HOSTS
                  </span>
                  <textarea
                    rows={4}
                    value={deadIptvInput}
                    onChange={(e) => setDeadIptvInput(e.target.value)}
                    placeholder="otteravision.com"
                    className="w-full border border-[#222222] bg-[#000000] p-2.5 text-[11.5px] text-[#e6e6e6] focus:border-[#ddf477] focus:outline-none"
                  />
                </label>
              </div>
              <div className="mt-3 flex flex-wrap items-center gap-2">
                <input
                  type="text"
                  value={rulesNotes}
                  onChange={(e) => setRulesNotes(e.target.value)}
                  placeholder="Nota operacional / motivo da alteração..."
                  className="flex-1 min-w-[240px] border border-[#222222] bg-[#000000] px-3 py-1.5 text-[11.5px] text-[#e6e6e6] focus:border-[#ddf477] focus:outline-none"
                />
                <button
                  type="button"
                  disabled={savingRules}
                  onClick={() => void handleSaveRemoteRules()}
                  className="bg-[#ddf477] px-4 py-1.5 text-[11px] font-bold uppercase tracking-[0.1em] text-[#000000] hover:brightness-95 disabled:opacity-50"
                >
                  {savingRules ? "PUBLICANDO..." : "PUBLICAR REGRAS"}
                </button>
              </div>
              {rulesFeedback && <div className="mt-2 text-[11px] text-[#00ff88]">{rulesFeedback}</div>}
            </NocPanel>
          </div>
        )}

        {/* ================================================================ */}
        {/* MODULE 04: FLEET & STABILITY                                     */}
        {/* ================================================================ */}
        {activeTab === "stability" && stability && (
          <div className="space-y-3">
            <div className="grid grid-cols-2 lg:grid-cols-4 gap-2">
              <NocKpiCell
                code="BOOT.01"
                label="COLD START (P50 / P95)"
                value={`${fmtMs(stability.coldStart.totalP50Ms)} / ${fmtMs(stability.coldStart.totalP95Ms)}`}
                sub={`${stability.coldStart.boots} boots · ${stability.coldStart.hitCap6s} estouraram 6s cap`}
                tone={stability.coldStart.hitCap6s > 0 ? "crit" : "ok"}
                led={stability.coldStart.hitCap6s > 0 ? "crit" : "ok"}
              />
              <NocKpiCell
                code="HW.01"
                label="PARQUE LOW-RAM (≤1,4 GB)"
                value={`${stability.hardware.lowRamCount} / ${stability.hardware.reportedHwCount}`}
                sub={`${stability.hardware.totalActive} ativas · ${stability.hardware.supports4kCount} com HW 4K`}
                tone="warn"
              />
              <NocKpiCell
                code="MEM.01"
                label="PRESSÃO DE MEMÓRIA"
                value={stability.hardware.lowMemoryEvents}
                sub={`onLowMemory · ${stability.hardware.trimBgEvents} trimBackground`}
                tone={stability.hardware.lowMemoryEvents > 0 ? "warn" : "ok"}
              />
              <NocKpiCell
                code="LGPD.01"
                label="OPT-OUT DIAGNÓSTICOS"
                value={stability.hardware.optOutCount}
                sub="TVs com diagnostics_enabled = FALSE"
                tone="info"
              />
            </div>

            {/* Cold Start 5-Flag Waterfall vs 6000ms Cap */}
            <NocPanel
              code="// 04.1"
              title="COLD START WATERFALL — 5 FLAGS DO SPLASH VS CAP 6.000MS"
              subtitle="linha vermelha vertical = limite de 6.000ms do safety cap"
              status={stability.coldStart.hitCap6s > 0 ? "warn" : "ok"}
            >
              <div className="space-y-2.5">
                <NocColdStartBar label="01 · WALLPAPER" ms={stability.coldStart.flagsP50.wallpaperMs} />
                <NocColdStartBar label="02 · APPS INSTALADOS" ms={stability.coldStart.flagsP50.appsMs} />
                <NocColdStartBar label="03 · CONTINUAR ASSIST." ms={stability.coldStart.flagsP50.continueMs} />
                <NocColdStartBar label="04 · CLIMA (WEATHER)" ms={stability.coldStart.flagsP50.weatherMs} />
                <NocColdStartBar label="05 · CATÁLOGO" ms={stability.coldStart.flagsP50.catalogMs} />
              </div>
            </NocPanel>

            {/* Device Fleet & Hardware Matrix (Zero PII) */}
            <NocPanel
              code="// 04.2"
              title="DEVICE FLEET & HARDWARE MATRIX"
              subtitle={`${stability.fleet.length} dispositivos ativos · inventário de RAM, API e codecs HW (zero-PII)`}
              noPadding
            >
              <div className="overflow-x-auto">
                <table className="w-full text-left text-[11px]">
                  <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase tracking-[0.09em] text-[#666666]">
                    <tr>
                      <th className="px-3 py-2">Status</th>
                      <th className="px-3 py-2">Device / ID</th>
                      <th className="px-3 py-2">APK</th>
                      <th className="px-3 py-2 text-right">RAM / API</th>
                      <th className="px-3 py-2">Res / Codecs HW</th>
                      <th className="px-3 py-2">Diag.</th>
                      <th className="px-3 py-2 text-right">Último Sinal</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#141414]">
                    {stability.fleet.map((dev) => {
                      const cc = dev.codecCaps ?? {};
                      const maxW = cc.maxVideoWidth ? Number(cc.maxVideoWidth) : null;
                      const maxH = cc.maxVideoHeight ? Number(cc.maxVideoHeight) : null;
                      const chips: Array<{ label: string; on: boolean }> = [
                        { label: "4K", on: Boolean(dev.supports4k) },
                        { label: "HEVC10", on: Boolean(cc.supportsHevcMain10_4k) },
                        { label: "AC3", on: Boolean(cc.supportsAc3) },
                        { label: "EAC3", on: Boolean(cc.supportsEac3) },
                        { label: "DTS", on: Boolean(cc.supportsDts) },
                        { label: "THD", on: Boolean(cc.supportsTrueHd) },
                      ];
                      return (
                        <tr key={dev.id} className="hover:bg-[#0a0a0a]">
                          <td className="px-3 py-2 whitespace-nowrap">
                            <span className="inline-flex items-center gap-1.5 text-[10px] font-bold uppercase">
                              <NocLed
                                status={
                                  dev.status === "online" ? "ok" : dev.status === "idle" ? "warn" : "off"
                                }
                                blink={dev.status === "online"}
                              />
                              <span
                                className={
                                  dev.status === "online"
                                    ? "text-[#00ff88]"
                                    : dev.status === "idle"
                                    ? "text-[#ffb000]"
                                    : "text-[#666666]"
                                }
                              >
                                {dev.status}
                              </span>
                            </span>
                          </td>
                          <td className="px-3 py-2">
                            <div className="font-bold text-[#f0f0f0]">{dev.deviceName}</div>
                            <div className="text-[10px] text-[#555555]">id:{dev.id}</div>
                          </td>
                          <td className="px-3 py-2 font-bold text-[#ddf477]">v{dev.appVersion}</td>
                          <td className="px-3 py-2 text-right whitespace-nowrap">
                            <div>
                              {dev.ramMb != null ? `${dev.ramMb} MB` : "—"}{" "}
                              {dev.isLowRam && (
                                <span className="border border-[#ffb000] px-1 text-[9px] text-[#ffb000]">
                                  LOW
                                </span>
                              )}
                            </div>
                            <div className="text-[10px] text-[#666666]">
                              {dev.androidApi != null ? `API ${dev.androidApi}` : "API —"}
                            </div>
                          </td>
                          <td className="px-3 py-2">
                            <div className="flex flex-wrap items-center gap-1">
                              {maxW && maxH && (
                                <span className="border border-[#2a2a2a] bg-[#0a0a0a] px-1.5 py-0.5 text-[9.5px] text-[#00d4ff]">
                                  {maxW}×{maxH}
                                </span>
                              )}
                              {dev.codecCaps ? (
                                chips.map((c) => (
                                  <span
                                    key={c.label}
                                    className={`border px-1 py-0.5 text-[9px] font-bold ${
                                      c.on
                                        ? "border-[#00ff88]/50 text-[#00ff88]"
                                        : "border-[#1c1c1c] text-[#444444]"
                                    }`}
                                  >
                                    {c.label}
                                  </span>
                                ))
                              ) : (
                                <span className="text-[10px] text-[#555555]">aguardando v1.20+</span>
                              )}
                            </div>
                          </td>
                          <td className="px-3 py-2">
                            <span
                              className={`text-[10px] font-bold ${
                                dev.diagnosticsEnabled ? "text-[#00ff88]" : "text-[#ffb000]"
                              }`}
                            >
                              {dev.diagnosticsEnabled ? "ON" : "OPT-OUT"}
                            </span>
                          </td>
                          <td className="px-3 py-2 text-right text-[#888888] whitespace-nowrap">
                            {fmtRelativeAge(dev.lastSeenAt)}
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            </NocPanel>

            {/* Crashes, ANRs & LMK + R8 Retrace */}
            <NocPanel
              code="// 04.3"
              title="CRASHES, ANRS & LMK (FINGERPRINTED)"
              subtitle="retrace R8 server-side em 1 clique"
              status={stability.crashGroups.length > 0 ? "crit" : "ok"}
            >
              {stability.crashGroups.length === 0 ? (
                <div className="text-[11px] text-[#00ff88]">
                  $ status: 0 crashes, 0 ANRs, 0 LMK kills no período selecionado.
                </div>
              ) : (
                <div className="space-y-2.5">
                  {stability.crashGroups.map((cg) => (
                    <div key={cg.fingerprint} className="border border-[#2a1015] bg-[#070204] p-3 space-y-2">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <div className="flex items-center gap-2">
                          <span className="bg-[#ff3355] px-1.5 py-0.5 text-[10px] font-bold uppercase text-[#000000]">
                            {cg.kind}
                          </span>
                          <span className="font-bold text-[#ffffff]">{cg.exceptionClass}</span>
                          {cg.activityName && (
                            <span className="text-[11px] text-[#888888]">@ {cg.activityName}</span>
                          )}
                        </div>
                        <div className="flex items-center gap-2.5 text-[11px]">
                          <span className="font-bold text-[#ddf477]">{cg.occurrences}x</span>
                          <span className="text-[#a0a0a0]">{cg.impactedDevices} TV(s)</span>
                          <span className="text-[#666666]">
                            v{cg.appVersion || "?"} ({cg.versionCode ?? "?"})
                          </span>
                          {cg.hasMapping && cg.versionCode && (
                            <button
                              type="button"
                              onClick={() => void handleRetrace(cg.fingerprint, cg.versionCode, cg.sampleStacktrace)}
                              className="bg-[#ddf477] px-2.5 py-0.5 text-[10px] font-bold uppercase text-[#000000]"
                            >
                              DESOFUSCAR R8
                            </button>
                          )}
                        </div>
                      </div>
                      {cg.message && <div className="text-[11.5px] text-[#ffb3c0]">{cg.message}</div>}
                      <pre className="max-h-52 overflow-auto border border-[#1c1c1c] bg-[#000000] p-2.5 text-[10.5px] text-[#cccccc] whitespace-pre-wrap">
                        {retracedMap[cg.fingerprint] ?? cg.sampleStacktrace}
                      </pre>
                    </div>
                  ))}
                </div>
              )}
            </NocPanel>

            {/* R8 Mapping Uploader */}
            <NocPanel
              code="// 04.4"
              title="R8 / PROGUARD MAPPING REGISTRY"
              subtitle="compactação gzip automática no navegador + filtro com.wihub.* (<4,5 MB Vercel)"
            >
              <div className="flex flex-wrap items-end gap-2">
                <label className="space-y-1 text-[10px] uppercase text-[#777777]">
                  <span>versionCode</span>
                  <input
                    type="number"
                    value={mappingVersionCode}
                    onChange={(e) => setMappingVersionCode(e.target.value)}
                    className="block w-24 border border-[#222222] bg-[#000000] px-2.5 py-1.5 text-[11.5px] text-[#f0f0f0]"
                  />
                </label>
                <label className="space-y-1 text-[10px] uppercase text-[#777777]">
                  <span>appVersion</span>
                  <input
                    type="text"
                    value={mappingAppVersion}
                    onChange={(e) => setMappingAppVersion(e.target.value)}
                    className="block w-28 border border-[#222222] bg-[#000000] px-2.5 py-1.5 text-[11.5px] text-[#f0f0f0]"
                  />
                </label>
                <label className="space-y-1 text-[10px] uppercase text-[#777777] flex-1 min-w-[200px]">
                  <span>mapping.txt</span>
                  <input
                    type="file"
                    accept=".txt,.map"
                    onChange={(e) => setMappingFile(e.target.files?.[0] ?? null)}
                    className="block w-full border border-[#222222] bg-[#000000] px-2.5 py-1 text-[11px] text-[#cccccc]"
                  />
                </label>
                <button
                  type="button"
                  disabled={uploadingMapping}
                  onClick={() => void handleUploadMapping()}
                  className="bg-[#ddf477] px-4 py-1.5 text-[11px] font-bold uppercase text-[#000000] disabled:opacity-50"
                >
                  {uploadingMapping ? "GZIP..." : "UPLOAD MAPPING"}
                </button>
              </div>
              {mappingFeedback && <div className="mt-2 text-[11px] text-[#00ff88]">{mappingFeedback}</div>}
              {stability.mappings.length > 0 && (
                <div className="mt-3 flex flex-wrap gap-1.5">
                  {stability.mappings.map((m) => (
                    <span
                      key={m.versionCode}
                      className="border border-[#242424] bg-[#000000] px-2.5 py-1 text-[10.5px] text-[#cccccc]"
                    >
                      <span className="text-[#00ff88]">●</span> code:{m.versionCode} v{m.appVersion || "?"} ·{" "}
                      {fmtBytes(m.sizeBytes)}
                    </span>
                  ))}
                </div>
              )}
            </NocPanel>
          </div>
        )}

        {/* ================================================================ */}
        {/* MODULE 05: BUSINESS & BI                                         */}
        {/* ================================================================ */}
        {activeTab === "business" && business && (
          <div className="space-y-3">
            <div className="grid grid-cols-2 lg:grid-cols-4 gap-2">
              <NocKpiCell
                code="REV.01"
                label="RECEITA PRODUÇÃO (REAL)"
                value={fmtBrl(business.revenueSplit.prodRevenueCents)}
                sub={`${business.revenueSplit.prodApprovedCount} pagamento(s) reais aprovados`}
                tone="ok"
              />
              <NocKpiCell
                code="REV.02"
                label="VOLUME SANDBOX (TESTE)"
                value={fmtBrl(business.revenueSplit.sandboxRevenueCents)}
                sub={`${business.revenueSplit.sandboxApprovedCount} teste(s) isolados da receita real`}
                tone="info"
              />
              <NocKpiCell
                code="FUN.01"
                label="PAREAMENTO QR (CONSUMED/START)"
                value={`${business.pairingFunnel.consumed} / ${business.pairingFunnel.started}`}
                sub={`Aprov: ${business.pairingFunnel.approved} · Expir: ${business.pairingFunnel.expired}`}
                tone="lime"
              />
              <NocKpiCell
                code="FUN.02"
                label="TRIALS & ANTI-ABUSO"
                value={business.pairingFunnel.trialGranted}
                sub={`Negados: ${business.pairingFunnel.deniedDeviceUsed} TV usada · ${business.pairingFunnel.deniedAccountUsed} conta usada`}
                tone="default"
              />
            </div>

            {/* End-to-End Conversion Funnel Visual */}
            <NocPanel
              code="// 05.1"
              title="FUNIL END-TO-END (TV ONBOARDING → QR → TRIAL → PAYWALL → PAGO)"
              subtitle={`onboarding_deferred: ${business.tvFunnel.onboardingDeferred} · offline_expired: ${business.tvFunnel.licenseOfflineExpired}`}
            >
              {(() => {
                const steps = [
                  { label: "01 · QR GERADO (TV)", val: business.pairingFunnel.started, color: "bg-[#00d4ff]" },
                  { label: "02 · APROVADO CELULAR", val: business.pairingFunnel.approved, color: "bg-[#00d4ff]" },
                  { label: "03 · CONSUMIDO TV", val: business.pairingFunnel.consumed, color: "bg-[#ddf477]" },
                  { label: "04 · TRIAL CONCEDIDO", val: business.pairingFunnel.trialGranted, color: "bg-[#ddf477]" },
                  { label: "05 · GRACE BANNER VISTO", val: business.tvFunnel.graceBannerShown, color: "bg-[#ffb000]" },
                  { label: "06 · PAYWALL ABERTO", val: business.tvFunnel.paywallOpened, color: "bg-[#ffb000]" },
                  { label: "07 · APOIO PAGO (PROD)", val: business.revenueSplit.prodApprovedCount, color: "bg-[#00ff88]" },
                ];
                const maxVal = Math.max(1, ...steps.map((s) => s.val));
                return (
                  <div className="space-y-2">
                    {steps.map((st, i) => {
                      const prev = i > 0 ? steps[i - 1].val : st.val;
                      const convPct = i > 0 && prev > 0 ? Math.round((st.val / prev) * 100) : null;
                      const barPct = Math.min(100, (st.val / maxVal) * 100);
                      return (
                        <div key={st.label} className="grid grid-cols-[195px_1fr_95px] items-center gap-3 text-[11px]">
                          <span className="text-[#a0a0a0] truncate">{st.label}</span>
                          <div className="h-3.5 border border-[#1c1c1c] bg-[#0a0a0a]">
                            <div className={`h-full ${st.color}`} style={{ width: `${barPct}%` }} />
                          </div>
                          <span className="text-right font-bold text-[#f0f0f0]">
                            {st.val}{" "}
                            {convPct !== null && (
                              <span className="text-[10px] font-normal text-[#777777]">({convPct}%)</span>
                            )}
                          </span>
                        </div>
                      );
                    })}
                  </div>
                );
              })()}
            </NocPanel>

            {/* Surface Attribution + Top Watched */}
            <div className="grid gap-3 lg:grid-cols-2">
              <NocPanel
                code="// 05.2"
                title="ATRIBUIÇÃO POR SUPERFÍCIE (ORIGIN_SURFACE)"
                subtitle="qual área da TV gera mais horas e melhor conversão de Play"
                noPadding
              >
                {business.originAttribution.length === 0 ? (
                  <div className="p-4 text-[11px] text-[#555555]">Sem sessões atribuídas no período.</div>
                ) : (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Superfície</th>
                        <th className="px-3 py-2 text-right">Sessões</th>
                        <th className="px-3 py-2 text-right">Sucesso</th>
                        <th className="px-3 py-2 text-right">Horas</th>
                        <th className="px-3 py-2 text-right">TTFF P50</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {business.originAttribution.map((o) => (
                        <tr key={o.surface}>
                          <td className="px-3 py-1.5 font-bold text-[#ddf477]">{o.surface}</td>
                          <td className="px-3 py-1.5 text-right">{o.sessions}</td>
                          <td className={`px-3 py-1.5 text-right font-bold ${healthColorHex(o.successPct)}`}>
                            {o.successPct}%
                          </td>
                          <td className="px-3 py-1.5 text-right">{o.watchedHours}h</td>
                          <td className="px-3 py-1.5 text-right text-[#00d4ff]">{fmtMs(o.ttffP50Ms)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>

              <NocPanel code="// 05.3" title="MIX DE PAGAMENTOS & ELASTICIDADE PWYW" noPadding>
                <div className="p-3 space-y-3">
                  {business.paymentMix.length === 0 ? (
                    <div className="text-[11px] text-[#555555]">Sem pagamentos de produção no período.</div>
                  ) : (
                    <table className="w-full text-left text-[11px]">
                      <thead className="border-b border-[#1c1c1c] text-[10px] uppercase text-[#666666]">
                        <tr>
                          <th className="py-1.5">Método</th>
                          <th className="py-1.5 text-right">Aprov/Pend/Rej</th>
                          <th className="py-1.5 text-right">Receita</th>
                          <th className="py-1.5 text-right">Ticket</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-[#141414]">
                        {business.paymentMix.map((p) => (
                          <tr key={p.method}>
                            <td className="py-1.5 font-bold">{p.method}</td>
                            <td className="py-1.5 text-right">
                              <span className="text-[#00ff88]">{p.approvedCount}</span>/{p.pendingCount}/
                              <span className="text-[#ff3355]">{p.rejectedCount}</span>
                            </td>
                            <td className="py-1.5 text-right font-bold text-[#ddf477]">{fmtBrl(p.revenueCents)}</td>
                            <td className="py-1.5 text-right">{fmtBrl(p.avgCents)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  )}
                  {business.economyElasticity.length > 0 && (
                    <div className="border-t border-[#1c1c1c] pt-2.5">
                      <div className="text-[10px] uppercase tracking-[0.12em] text-[#666666] mb-1.5">
                        ELASTICIDADE POR ECONOMY_BAND
                      </div>
                      <div className="grid grid-cols-2 gap-1.5">
                        {business.economyElasticity.map((el) => (
                          <div key={el.economyBand} className="border border-[#1c1c1c] bg-[#000000] p-2 text-[11px]">
                            <div className="text-[#888888]">{el.economyBand}</div>
                            <div className="font-bold text-[#ddf477]">
                              {fmtBrl(el.avgCents)} <span className="text-[#666666]">({el.paymentsCount}x)</span>
                            </div>
                          </div>
                        ))}
                      </div>
                    </div>
                  )}
                </div>
              </NocPanel>
            </div>

            {/* Search Audit & Top Watched */}
            <div className="grid gap-3 lg:grid-cols-3">
              <NocPanel code="// 05.4" title="TOP ASSISTIDOS (CLOUD)" noPadding>
                {business.topWatchedCloud.length === 0 ? (
                  <div className="p-4 text-[11px] text-[#555555]">Sem histórico recente.</div>
                ) : (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Título</th>
                        <th className="px-3 py-2 text-right">Contas</th>
                        <th className="px-3 py-2 text-right">Concl.</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {business.topWatchedCloud.slice(0, 10).map((t) => (
                        <tr key={t.contentId}>
                          <td className="px-3 py-1.5 truncate max-w-[180px]" title={t.title}>
                            <span className="font-bold text-[#f0f0f0]">{t.title}</span>{" "}
                            <span className="text-[10px] text-[#666666]">{t.mediaType}</span>
                          </td>
                          <td className="px-3 py-1.5 text-right font-bold text-[#ddf477]">{t.uniqueAccounts}</td>
                          <td className="px-3 py-1.5 text-right text-[#888888]">{t.completions}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>

              <NocPanel code="// 05.5" title="BUSCA: TEXTO VS VOZ (ASR)" noPadding>
                {business.search.modes.length === 0 ? (
                  <div className="p-4 text-[11px] text-[#555555]">Sem eventos de busca no período.</div>
                ) : (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Modo</th>
                        <th className="px-3 py-2 text-right">Buscas</th>
                        <th className="px-3 py-2 text-right">Zero</th>
                        <th className="px-3 py-2 text-right">ASR Err</th>
                        <th className="px-3 py-2 text-right">P50</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {business.search.modes.map((m) => (
                        <tr key={m.inputMode}>
                          <td className="px-3 py-1.5 font-bold uppercase">{m.inputMode}</td>
                          <td className="px-3 py-1.5 text-right">{m.searches}</td>
                          <td className="px-3 py-1.5 text-right text-[#ffb000]">{m.zeroResults}</td>
                          <td className="px-3 py-1.5 text-right text-[#ff3355]">{m.asrErrors}</td>
                          <td className="px-3 py-1.5 text-right text-[#00d4ff]">{fmtMs(m.p50Ms)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>

              <NocPanel code="// 05.6" title="ZERO-RESULTS (BURACOS CATÁLOGO)">
                {business.search.zeroResults.length === 0 ? (
                  <div className="text-[11px] text-[#555555]">Nenhuma busca sem resultado no período.</div>
                ) : (
                  <div className="flex flex-wrap gap-1.5">
                    {business.search.zeroResults.map((z) => (
                      <span
                        key={z.query}
                        className="border border-[#ffb000]/50 bg-[#140d00] px-2 py-0.5 text-[11px] text-[#ffd166]"
                      >
                        &quot;{z.query}&quot; <span className="font-bold">({z.searches}x)</span>
                      </span>
                    ))}
                  </div>
                )}
              </NocPanel>
            </div>
          </div>
        )}

        {/* ================================================================ */}
        {/* MODULE 06: OPS & DATABASE (ON-DEMAND, ZERO COUNT(*))             */}
        {/* ================================================================ */}
        {activeTab === "ops" && ops && (
          <div className="space-y-3">
            <div className="grid grid-cols-2 lg:grid-cols-4 gap-2">
              <NocKpiCell
                code="DB.01"
                label="NEON POSTGRES TOTAL SIZE"
                value={fmtBytes(ops.database.totalBytes)}
                sub={`${ops.database.tables.length} tabelas monitoradas via pg_stat_user_tables`}
                tone="info"
              />
              <NocKpiCell
                code="CRON.01"
                label="VERCEL CRON SCHEDULE"
                value="ARMED · 04:00Z"
                sub={`Último rollup: ${fmtDateTime(ops.retention.lastRollupAt)}`}
                tone="ok"
                led="ok"
              />
              <NocKpiCell
                code="RET.01"
                label="RETENÇÃO LGPD ATIVA"
                value={`${ops.retention.rawDays}D / ${ops.retention.crashDays}D / ${ops.retention.expiredTokensHours}H`}
                sub="Bruto 60d · Crashes 90d · Tokens expirados 24h"
                tone="lime"
              />
              <NocKpiCell
                code="OPS.01"
                label="WEBHOOKS / OPS / AUDIT"
                value={`${ops.recentWebhooks.length} · ${ops.recentOperational.length} · ${ops.recentAuditLogs.length}`}
                sub="Registros recentes de MP, Resend, OAuth & Admin"
                tone="default"
              />
            </div>

            {/* Neon Database Table Health (pg_stat_user_tables) + Maintenance Console */}
            <div className="grid gap-3 lg:grid-cols-3">
              <div className="lg:col-span-2">
                <NocPanel
                  code="// 06.1"
                  title="NEON POSTGRES — SAÚDE DAS TABELAS (PG_STAT_USER_TABLES)"
                  subtitle="estimativa instantânea sem COUNT(*) · carregado sob demanda"
                  noPadding
                >
                  <div className="max-h-[340px] overflow-auto">
                    <table className="w-full text-left text-[11px]">
                      <thead className="sticky top-0 border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                        <tr>
                          <th className="px-3 py-2">Tabela</th>
                          <th className="px-3 py-2 text-right">Linhas (est.)</th>
                          <th className="px-3 py-2 text-right">Dead Tuples</th>
                          <th className="px-3 py-2 text-right">Total</th>
                          <th className="px-3 py-2 text-right">Índices</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-[#141414]">
                        {ops.database.tables.map((t) => (
                          <tr key={t.tableName} className="hover:bg-[#0a0a0a]">
                            <td className="px-3 py-1.5 font-bold text-[#f0f0f0]">{t.tableName}</td>
                            <td className="px-3 py-1.5 text-right text-[#00d4ff]">{t.estRows.toLocaleString("pt-BR")}</td>
                            <td
                              className={`px-3 py-1.5 text-right ${
                                t.deadRows > 500 ? "text-[#ffb000]" : "text-[#666666]"
                              }`}
                            >
                              {t.deadRows}
                            </td>
                            <td className="px-3 py-1.5 text-right font-bold">{fmtBytes(t.totalBytes)}</td>
                            <td className="px-3 py-1.5 text-right text-[#777777]">{fmtBytes(t.indexBytes)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </NocPanel>
              </div>

              <NocPanel
                code="// 06.2"
                title="CONSOLE DE ROLLUP & EXPURGO"
                subtitle="POST /api/admin/maintenance (auditado)"
                status="lime"
              >
                <div className="space-y-2.5 text-[11px]">
                  <p className="text-[#888888] leading-relaxed">
                    Executa primeiro os rollups idempotentes em{" "}
                    <span className="text-[#ddf477]">daily_audit_rollups</span> e depois limpa bruto (&gt;60d),
                    crashes (&gt;90d) e tokens expirados (&gt;24h).
                  </p>
                  <button
                    type="button"
                    disabled={runningMaintenance}
                    onClick={() => void handleRunMaintenance()}
                    className="w-full bg-[#ddf477] px-3 py-2 text-[11px] font-bold uppercase tracking-[0.1em] text-[#000000] hover:brightness-95 disabled:opacity-50"
                  >
                    {runningMaintenance ? "EXECUTANDO ROLLUP & EXPURGO..." : "▶ EXECUTAR ROLLUP & EXPURGO AGORA"}
                  </button>
                  {maintenanceOutput && (
                    <pre className="max-h-44 overflow-auto border border-[#1c1c1c] bg-[#000000] p-2 text-[10px] text-[#00ff88]">
                      {maintenanceOutput}
                    </pre>
                  )}
                  {ops.retention.recentRollups.length > 0 && (
                    <div className="border-t border-[#1c1c1c] pt-2">
                      <div className="text-[10px] uppercase text-[#666666] mb-1">ÚLTIMOS ROLLUPS GRAVADOS</div>
                      <div className="max-h-28 overflow-auto space-y-1 text-[10px]">
                        {ops.retention.recentRollups.slice(0, 8).map((r, idx) => (
                          <div key={`${r.day}-${r.metricGroup}-${r.metricKey}-${idx}`} className="flex justify-between text-[#888888]">
                            <span>
                              {r.day} · <span className="text-[#00d4ff]">{r.metricGroup}:{r.metricKey}</span>
                            </span>
                            <span>{fmtTimeOnly(r.updatedAt)}</span>
                          </div>
                        ))}
                      </div>
                    </div>
                  )}
                </div>
              </NocPanel>
            </div>

            {/* Audited is_exempt Management */}
            <NocPanel
              code="// 06.3"
              title="GESTÃO AUDITADA DE CONTAS ISENTAS (IS_EXEMPT)"
              subtitle="ação administrativa gravada permanentemente em admin_audit_logs"
            >
              <div className="flex flex-wrap gap-2">
                <input
                  type="text"
                  value={exemptQuery}
                  onChange={(e) => setExemptQuery(e.target.value)}
                  placeholder="Filtrar conta por e-mail..."
                  className="flex-1 min-w-[200px] border border-[#222222] bg-[#000000] px-3 py-1.5 text-[11.5px] text-[#f0f0f0]"
                />
                <input
                  type="text"
                  value={exemptReason}
                  onChange={(e) => setExemptReason(e.target.value)}
                  placeholder="Motivo para trilha de auditoria..."
                  className="flex-1 min-w-[220px] border border-[#222222] bg-[#000000] px-3 py-1.5 text-[11.5px] text-[#f0f0f0]"
                />
                <button
                  type="button"
                  onClick={() => void loadExemptUsers(exemptQuery)}
                  className="border border-[#2a2a2a] bg-[#0a0a0a] px-4 py-1.5 text-[11px] font-bold uppercase text-[#e6e6e6] hover:border-[#ddf477]"
                >
                  BUSCAR
                </button>
              </div>
              {exemptFeedback && <div className="mt-2 text-[11px] text-[#00ff88]">{exemptFeedback}</div>}
              {exemptUsers.length > 0 && (
                <div className="mt-3 overflow-x-auto border border-[#1c1c1c]">
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Conta</th>
                        <th className="px-3 py-2 text-right">TVs</th>
                        <th className="px-3 py-2">Status</th>
                        <th className="px-3 py-2 text-right">Ação</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {exemptUsers.map((u) => (
                        <tr key={u.id}>
                          <td className="px-3 py-1.5">
                            <span className="font-bold text-[#f0f0f0]">{u.email}</span>
                            {u.isAdmin && (
                              <span className="ml-2 border border-[#ddf477]/60 px-1 text-[9px] font-bold text-[#ddf477]">
                                ADMIN
                              </span>
                            )}
                          </td>
                          <td className="px-3 py-1.5 text-right">{u.activeDevices}</td>
                          <td className="px-3 py-1.5 font-bold">
                            {u.isExempt ? (
                              <span className="text-[#00ff88]">ISENTA</span>
                            ) : (
                              <span className="text-[#666666]">PADRÃO</span>
                            )}
                          </td>
                          <td className="px-3 py-1.5 text-right">
                            <button
                              type="button"
                              onClick={() => void handleToggleExempt(u.id, !u.isExempt)}
                              className={`px-2.5 py-0.5 text-[10px] font-bold uppercase ${
                                u.isExempt
                                  ? "border border-[#ff3355] text-[#ff3355] hover:bg-[#ff3355] hover:text-[#000000]"
                                  : "bg-[#ddf477] text-[#000000]"
                              }`}
                            >
                              {u.isExempt ? "REVOGAR" : "CONCEDER"}
                            </button>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </NocPanel>

            {/* Webhooks + Operational Health + Admin Audit Log */}
            <div className="grid gap-3 lg:grid-cols-2">
              <NocPanel code="// 06.4" title="WEBHOOKS MERCADO PAGO" noPadding>
                {ops.recentWebhooks.length === 0 ? (
                  <div className="p-4 text-[11px] text-[#555555]">Nenhum webhook recebido ainda.</div>
                ) : (
                  <table className="w-full text-left text-[11px]">
                    <thead className="border-b border-[#1c1c1c] bg-[#080808] text-[10px] uppercase text-[#666666]">
                      <tr>
                        <th className="px-3 py-2">Hora</th>
                        <th className="px-3 py-2">HTTP</th>
                        <th className="px-3 py-2">Outcome</th>
                        <th className="px-3 py-2">External ID</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#141414]">
                      {ops.recentWebhooks.map((w) => (
                        <tr key={w.id}>
                          <td className="px-3 py-1.5 text-[#777777]">{fmtDateTime(w.createdAt)}</td>
                          <td
                            className={`px-3 py-1.5 font-bold ${
                              w.httpStatus >= 400 || !w.signatureValid ? "text-[#ff3355]" : "text-[#00ff88]"
                            }`}
                          >
                            {w.httpStatus} {!w.signatureValid && "[BAD_SIG]"}
                          </td>
                          <td className="px-3 py-1.5">{w.outcome}</td>
                          <td className="px-3 py-1.5 text-[#777777]">{w.externalId || "—"}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </NocPanel>

              <NocPanel code="// 06.5" title="LOGS OPERACIONAIS & TRILHA ADMIN_AUDIT_LOGS">
                {ops.recentOperational.length === 0 && ops.recentAuditLogs.length === 0 ? (
                  <div className="text-[11px] text-[#555555]">Sem registros operacionais ou administrativos.</div>
                ) : (
                  <div className="max-h-64 overflow-auto space-y-1.5 text-[11px]">
                    {ops.recentOperational.map((o) => (
                      <div key={`op-${o.id}`} className="border border-[#1c1c1c] bg-[#000000] px-2.5 py-1.5">
                        <div className="flex justify-between gap-2">
                          <span className={o.severity === "error" ? "font-bold text-[#ff3355]" : "font-bold text-[#ffb000]"}>
                            [{o.category}] {o.code}
                          </span>
                          <span className="text-[#555555]">{fmtDateTime(o.createdAt)}</span>
                        </div>
                        {o.message && <div className="text-[#888888]">{o.message}</div>}
                      </div>
                    ))}
                    {ops.recentAuditLogs.map((a) => (
                      <div key={`aud-${a.id}`} className="border border-[#ddf477]/30 bg-[#070902] px-2.5 py-1.5">
                        <div className="flex justify-between gap-2">
                          <span className="font-bold text-[#ddf477]">AUDIT :: {a.action}</span>
                          <span className="text-[#666666]">{fmtDateTime(a.createdAt)}</span>
                        </div>
                        <div className="text-[10px] text-[#999999] truncate">
                          {a.targetType}:{a.targetId} {JSON.stringify(a.details)}
                        </div>
                      </div>
                    ))}
                  </div>
                )}
              </NocPanel>
            </div>
          </div>
        )}

        {/* Loading placeholder when switching to an unloaded tab */}
        {((activeTab === "player" && !player) ||
          (activeTab === "sources" && !sources) ||
          (activeTab === "stability" && !stability) ||
          (activeTab === "business" && !business) ||
          (activeTab === "ops" && !ops)) && (
          <div className="border border-[#1c1c1c] bg-[#050505] p-8 text-center text-[11.5px] text-[#777777]">
            <NocLed status="lime" blink className="mr-2" />
            CARREGANDO TELEMETRIA DO MÓDULO [{activeTab.toUpperCase()}]...
          </div>
        )}
      </main>

      {/* ================= COMPACT NOC FOOTER STATUS LINE ================= */}
      <footer className="border-t border-[#181818] bg-[#050505] px-3 py-1.5 text-[10px] text-[#555555] flex flex-wrap items-center justify-between gap-2">
        <span>WIHUB NOC // FIRST-PARTY TELEMETRY · ZERO EXTERNAL SDKS · ZERO-PII TECHNICAL QUERIES</span>
        <span>RETENTION: 60D RAW / 90D CRASHES / 24H EXPIRED TOKENS · CRON 04:00 UTC</span>
      </footer>
    </div>
  );
}
