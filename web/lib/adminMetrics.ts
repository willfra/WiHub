import { ensureAuditAndTelemetrySchema, getSql } from "./db";
import { getRemoteRules } from "./remoteRules";

export type AdminRangeKey = "24h" | "7d" | "30d";

export function parseAdminRange(raw: string | null | undefined): AdminRangeKey {
  if (raw === "24h" || raw === "30d") return raw;
  return "7d";
}

function rangeToHours(range: AdminRangeKey): number {
  if (range === "24h") return 24;
  if (range === "30d") return 24 * 30;
  return 24 * 7;
}

export interface AdminAlert {
  id: string;
  severity: "critical" | "warn";
  area: "sources" | "stability" | "payments" | "auth";
  title: string;
  detail: string;
}

/**
 * Computes active operational alerts displayed at the top of /admin (no external notifications).
 * Technical queries never join or expose users.email.
 */
export async function computeActiveAlerts(): Promise<AdminAlert[]> {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);
  const alerts: AdminAlert[] = [];

  const [addonDegradations, missingSpikes, webhookErrors, opErrors, crashSpike] = await Promise.all([
    sql`
      SELECT target_host, kind,
             COUNT(*)::int AS total,
             COUNT(*) FILTER (WHERE NOT ok)::int AS failed
      FROM source_health_events
      WHERE occurred_at >= NOW() - INTERVAL '2 hours'
      GROUP BY target_host, kind
      HAVING COUNT(*) >= 5
         AND (COUNT(*) FILTER (WHERE NOT ok))::float / COUNT(*) >= 0.4
      ORDER BY failed DESC
      LIMIT 4
    `,
    sql`
      SELECT content_id, MAX(title) AS title, COUNT(*)::int AS attempts, COUNT(DISTINCT device_id)::int AS devices
      FROM missing_source_events
      WHERE occurred_at >= NOW() - INTERVAL '24 hours'
        AND reason NOT IN ('no_digital_yet')
      GROUP BY content_id
      HAVING COUNT(*) >= 5
      ORDER BY attempts DESC
      LIMIT 3
    `,
    sql`
      SELECT COUNT(*)::int AS cnt,
             COUNT(*) FILTER (WHERE NOT signature_valid)::int AS bad_sig
      FROM webhook_events
      WHERE created_at >= NOW() - INTERVAL '24 hours'
        AND (http_status >= 400 OR outcome = 'error' OR NOT signature_valid)
    `,
    sql`
      SELECT category, COUNT(*)::int AS cnt
      FROM operational_events
      WHERE created_at >= NOW() - INTERVAL '24 hours'
        AND severity = 'error'
      GROUP BY category
      HAVING COUNT(*) >= 1
    `,
    sql`
      SELECT COUNT(*)::int AS crashes,
             COUNT(DISTINCT device_id)::int AS devices
      FROM tv_crash_reports
      WHERE occurred_at >= NOW() - INTERVAL '24 hours'
    `,
  ]);

  for (const row of addonDegradations) {
    const total = Number(row.total ?? 0);
    const failed = Number(row.failed ?? 0);
    const pct = total > 0 ? Math.round((failed / total) * 100) : 0;
    alerts.push({
      id: `source-${row.kind}-${row.target_host}`,
      severity: pct >= 70 ? "critical" : "warn",
      area: "sources",
      title: `Degradação em ${row.target_host} (${pct}% de falha)`,
      detail: `${failed}/${total} chamadas (${row.kind}) falharam nas últimas 2h.`,
    });
  }

  for (const row of missingSpikes) {
    alerts.push({
      id: `missing-${row.content_id}`,
      severity: "warn",
      area: "sources",
      title: `Título em alta sem fonte: ${row.title || row.content_id}`,
      detail: `${row.attempts} tentativa(s) sem reprodução em ${row.devices} TV(s) nas últimas 24h.`,
    });
  }

  const whErrCnt = Number(webhookErrors[0]?.cnt ?? 0);
  const whBadSig = Number(webhookErrors[0]?.bad_sig ?? 0);
  if (whErrCnt > 0) {
    alerts.push({
      id: "webhook-mp-errors",
      severity: "critical",
      area: "payments",
      title: `${whErrCnt} erro(s) de webhook Mercado Pago (24h)`,
      detail: whBadSig > 0 ? `Inclui ${whBadSig} assinatura(s) inválida(s).` : "Verifique a aba Negócio → Webhooks.",
    });
  }

  for (const row of opErrors) {
    const cat = String(row.category);
    const cnt = Number(row.cnt ?? 0);
    alerts.push({
      id: `op-${cat}`,
      severity: cat === "payment_api" ? "critical" : "warn",
      area: cat === "payment_api" ? "payments" : "auth",
      title: `${cnt} falha(s) operacionais em ${cat} (24h)`,
      detail: "Consulte os logs operacionais na aba Negócio & Operação.",
    });
  }

  const crashes24h = Number(crashSpike[0]?.crashes ?? 0);
  const crashDevices = Number(crashSpike[0]?.devices ?? 0);
  if (crashes24h >= 5) {
    alerts.push({
      id: "crashes-24h",
      severity: crashes24h >= 20 ? "critical" : "warn",
      area: "stability",
      title: `${crashes24h} crash/ANR/LMK nas últimas 24h`,
      detail: `Afetando ${crashDevices} TV(s) distintas. Abra a aba Estabilidade para desofuscar.`,
    });
  }

  return alerts;
}

/**
 * Tab 1: Visão Geral ("Saúde Agora")
 * Strictly aggregated — zero users.email exposed.
 */
export async function getAdminOverviewMetrics(range: AdminRangeKey) {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);
  const hours = rangeToHours(range);

  const [
    activeUsers,
    activeDevices,
    versions,
    entitlementDist,
    revenueSummary,
    playbackKpis,
    crashKpis,
    missingCount,
    coldStartKpi,
    rollupRows,
    alerts,
  ] = await Promise.all([
    sql`
      SELECT
        COUNT(*)::int AS total_users,
        COUNT(*) FILTER (WHERE created_at >= NOW() - make_interval(hours => ${hours}))::int AS new_users_range,
        COUNT(*) FILTER (WHERE is_exempt)::int AS exempt_users
      FROM users
    `,
    sql`
      SELECT
        COUNT(*) FILTER (WHERE revoked_at IS NULL)::int AS active_devices_total,
        COUNT(*) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '15 minutes')::int AS online_now_devices,
        COUNT(*) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '24 hours')::int AS dau_devices,
        COUNT(*) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '7 days')::int AS wau_devices,
        COUNT(*) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '30 days')::int AS mau_devices,
        COUNT(DISTINCT user_id) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '24 hours')::int AS dau_accounts,
        COUNT(DISTINCT user_id) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '7 days')::int AS wau_accounts,
        COUNT(DISTINCT user_id) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '30 days')::int AS mau_accounts
      FROM devices
    `,
    sql`
      SELECT COALESCE(NULLIF(app_version, ''), 'desconhecida') AS app_version,
             COUNT(*)::int AS devices,
             COUNT(*) FILTER (WHERE last_seen_at >= NOW() - INTERVAL '7 days')::int AS active_7d
      FROM devices
      WHERE revoked_at IS NULL
      GROUP BY 1
      ORDER BY active_7d DESC, devices DESC
      LIMIT 12
    `,
    sql`
      SELECT
        COUNT(*) FILTER (WHERE u.is_exempt)::int AS exempt,
        COUNT(*) FILTER (
          WHERE NOT u.is_exempt
            AND s.paid_until IS NOT NULL AND s.paid_until >= NOW()
            AND (s.trial_ends_at IS NULL OR s.paid_until >= s.trial_ends_at)
        )::int AS active_paid,
        COUNT(*) FILTER (
          WHERE NOT u.is_exempt
            AND s.trial_ends_at IS NOT NULL AND s.trial_ends_at >= NOW()
            AND (s.paid_until IS NULL OR s.trial_ends_at > s.paid_until)
        )::int AS trial,
        COUNT(*) FILTER (
          WHERE NOT u.is_exempt
            AND GREATEST(COALESCE(s.paid_until, 'epoch'::timestamptz), COALESCE(s.trial_ends_at, 'epoch'::timestamptz)) < NOW()
            AND GREATEST(COALESCE(s.paid_until, 'epoch'::timestamptz), COALESCE(s.trial_ends_at, 'epoch'::timestamptz)) >= NOW() - INTERVAL '7 days'
        )::int AS grace_period,
        COUNT(*) FILTER (
          WHERE NOT u.is_exempt
            AND GREATEST(COALESCE(s.paid_until, 'epoch'::timestamptz), COALESCE(s.trial_ends_at, 'epoch'::timestamptz)) < NOW() - INTERVAL '7 days'
        )::int AS paused,
        COALESCE(SUM(s.mp_preapproval_amount_cents) FILTER (WHERE s.auto_renew_enabled), 0)::bigint AS mrr_cents,
        COUNT(*) FILTER (WHERE s.auto_renew_enabled)::int AS recurring_active_count
      FROM users u
      LEFT JOIN subscriptions s ON s.user_id = u.id
    `,
    sql`
      SELECT
        COALESCE(SUM(amount_cents) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false), 0)::bigint AS revenue_cents,
        COUNT(*) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false)::int AS approved_count,
        COALESCE(AVG(amount_cents) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false), 0)::int AS avg_ticket_cents,
        COALESCE(SUM(amount_cents) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = true), 0)::bigint AS sandbox_revenue_cents,
        COUNT(*) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = true)::int AS sandbox_approved_count
      FROM payments
      WHERE created_at >= NOW() - make_interval(hours => ${hours})
    `,
    sql`
      SELECT
        COUNT(*)::int AS total_sessions,
        COUNT(*) FILTER (WHERE NOT abandoned_before_play AND error_code IS NULL)::int AS success_sessions,
        PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY ttff_ms) FILTER (WHERE ttff_ms IS NOT NULL)::int AS ttff_p50_ms,
        COALESCE(SUM(watched_ms), 0)::bigint AS total_watched_ms
      FROM playback_sessions
      WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
    `,
    sql`
      SELECT
        COUNT(*)::int AS total_crashes,
        COUNT(DISTINCT device_id)::int AS impacted_devices
      FROM tv_crash_reports
      WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
    `,
    sql`
      SELECT COUNT(*)::int AS total
      FROM missing_source_events
      WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
    `,
    sql`
      SELECT
        COUNT(*)::int AS boots,
        PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY (payload_json->>'totalMs')::int) FILTER (WHERE payload_json ? 'totalMs')::int AS total_p50_ms,
        COUNT(*) FILTER (WHERE COALESCE((payload_json->>'hitSafetyCap')::boolean, false))::int AS hit_cap_6s
      FROM tv_telemetry_events
      WHERE event_type = 'cold_start'
        AND occurred_at >= NOW() - make_interval(hours => ${hours})
    `,
    sql`
      SELECT day::text AS day, metric_group, metric_key, metrics_json
      FROM daily_audit_rollups
      WHERE day >= (NOW() AT TIME ZONE 'UTC')::date - INTERVAL '30 days'
      ORDER BY day ASC
    `,
    computeActiveAlerts(),
  ]);

  const u = activeUsers[0] ?? {};
  const d = activeDevices[0] ?? {};
  const e = entitlementDist[0] ?? {};
  const r = revenueSummary[0] ?? {};
  const p = playbackKpis[0] ?? {};
  const c = crashKpis[0] ?? {};
  const cs = coldStartKpi[0] ?? {};

  const totalSessions = Number(p.total_sessions ?? 0);
  const successSessions = Number(p.success_sessions ?? 0);
  const playSuccessPct = totalSessions > 0 ? Math.round((successSessions / totalSessions) * 1000) / 10 : null;
  const windowActiveDevices =
    range === "24h"
      ? Number(d.dau_devices ?? 0)
      : range === "7d"
      ? Number(d.wau_devices ?? 0)
      : Number(d.mau_devices ?? 0);
  const fallbackTotalDevices = Number(d.active_devices_total ?? 0);
  const activeDevBase = Math.max(1, windowActiveDevices > 0 ? windowActiveDevices : fallbackTotalDevices);
  const impactedCrashDevs = Number(c.impacted_devices ?? 0);
  const crashFreeDevicesPct =
    windowActiveDevices > 0 || fallbackTotalDevices > 0
      ? Math.max(0, Math.round((1 - impactedCrashDevs / activeDevBase) * 1000) / 10)
      : 100;

  // Build compact daily trend points for NOC sparklines from daily_audit_rollups
  const byDay = new Map<
    string,
    { day: string; activeDevices: number; sessions: number; ttffP50Ms: number | null; errored: number; crashes: number }
  >();
  for (const row of rollupRows) {
    const dayStr = String(row.day).slice(0, 10);
    const entry = byDay.get(dayStr) ?? {
      day: dayStr,
      activeDevices: 0,
      sessions: 0,
      ttffP50Ms: null,
      errored: 0,
      crashes: 0,
    };
    const m = (row.metrics_json ?? {}) as Record<string, unknown>;
    if (row.metric_group === "devices" && row.metric_key === "active_snapshot") {
      entry.activeDevices = Number(m.dauDevices ?? m.activeTotal ?? 0);
    } else if (row.metric_group === "playback") {
      entry.sessions += Number(m.sessions ?? 0);
      entry.errored += Number(m.errored ?? 0);
      if (row.metric_key === "vod" && m.ttffP50Ms != null) {
        entry.ttffP50Ms = Number(m.ttffP50Ms);
      }
    } else if (row.metric_group === "stability") {
      entry.crashes += Number(m.total ?? 0);
    }
    byDay.set(dayStr, entry);
  }
  const trends = Array.from(byDay.values()).sort((a, b) => a.day.localeCompare(b.day));

  return {
    range,
    generatedAt: new Date().toISOString(),
    users: {
      total: Number(u.total_users ?? 0),
      newInRange: Number(u.new_users_range ?? 0),
      exempt: Number(u.exempt_users ?? 0),
    },
    devices: {
      activeTotal: Number(d.active_devices_total ?? 0),
      onlineNow: Number(d.online_now_devices ?? 0),
      dauDevices: Number(d.dau_devices ?? 0),
      wauDevices: Number(d.wau_devices ?? 0),
      mauDevices: Number(d.mau_devices ?? 0),
      dauAccounts: Number(d.dau_accounts ?? 0),
      wauAccounts: Number(d.wau_accounts ?? 0),
      mauAccounts: Number(d.mau_accounts ?? 0),
    },
    entitlements: {
      exempt: Number(e.exempt ?? 0),
      activePaid: Number(e.active_paid ?? 0),
      trial: Number(e.trial ?? 0),
      gracePeriod: Number(e.grace_period ?? 0),
      paused: Number(e.paused ?? 0),
      mrrCents: Number(e.mrr_cents ?? 0),
      recurringActiveCount: Number(e.recurring_active_count ?? 0),
    },
    revenue: {
      revenueCents: Number(r.revenue_cents ?? 0),
      approvedCount: Number(r.approved_count ?? 0),
      avgTicketCents: Number(r.avg_ticket_cents ?? 0),
      sandboxRevenueCents: Number(r.sandbox_revenue_cents ?? 0),
      sandboxApprovedCount: Number(r.sandbox_approved_count ?? 0),
    },
    quality: {
      totalSessions,
      playSuccessPct,
      ttffP50Ms: p.ttff_p50_ms !== null && p.ttff_p50_ms !== undefined ? Number(p.ttff_p50_ms) : null,
      watchedHours: Math.round((Number(p.total_watched_ms ?? 0) / 3_600_000) * 10) / 10,
      totalCrashes: Number(c.total_crashes ?? 0),
      impactedCrashDevices: impactedCrashDevs,
      crashFreeDevicesPct,
      missingSourceAttempts: Number(missingCount[0]?.total ?? 0),
      coldStartP50Ms: cs.total_p50_ms != null ? Number(cs.total_p50_ms) : null,
      coldStartBoots: Number(cs.boots ?? 0),
      coldStartHitCap6s: Number(cs.hit_cap_6s ?? 0),
    },
    versions: versions.map((v) => ({
      appVersion: String(v.app_version),
      devices: Number(v.devices ?? 0),
      active7d: Number(v.active_7d ?? 0),
    })),
    trends,
    alerts,
  };
}

/**
 * Tab 2: Fontes, Add-ons & Filmes Sem Fonte (Zero PII)
 */
export async function getAdminSourcesMetrics(range: AdminRangeKey, reasonFilter?: string | null) {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);
  const hours = rangeToHours(range);
  const cleanReason = reasonFilter && reasonFilter !== "all" ? reasonFilter.trim().slice(0, 48) : null;

  const [missingRanking, missingByReason, addonHealth, mirrorHealth, ptTranslationHealth, remoteRules] =
    await Promise.all([
      cleanReason
        ? sql`
            SELECT content_id,
                   MAX(title) AS title,
                   MAX(media_type) AS media_type,
                   reason,
                   COUNT(*)::int AS attempts,
                   COUNT(DISTINCT device_id)::int AS unique_devices,
                   MAX(occurred_at) AS last_seen_at
            FROM missing_source_events
            WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
              AND reason = ${cleanReason}
            GROUP BY content_id, reason
            ORDER BY attempts DESC, last_seen_at DESC
            LIMIT 40
          `
        : sql`
            SELECT content_id,
                   MAX(title) AS title,
                   MAX(media_type) AS media_type,
                   reason,
                   COUNT(*)::int AS attempts,
                   COUNT(DISTINCT device_id)::int AS unique_devices,
                   MAX(occurred_at) AS last_seen_at
            FROM missing_source_events
            WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
            GROUP BY content_id, reason
            ORDER BY attempts DESC, last_seen_at DESC
            LIMIT 40
          `,
      sql`
        SELECT reason, COUNT(*)::int AS attempts, COUNT(DISTINCT content_id)::int AS titles
        FROM missing_source_events
        WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
        GROUP BY reason
        ORDER BY attempts DESC
      `,
      sql`
        SELECT target_host, kind,
               COUNT(*)::int AS requests,
               COUNT(*) FILTER (WHERE ok)::int AS successes,
               COUNT(*) FILTER (WHERE error_kind = 'timeout')::int AS timeouts,
               PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE latency_ms IS NOT NULL)::int AS p50_ms,
               PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE latency_ms IS NOT NULL)::int AS p95_ms,
               MAX(latency_ms)::int AS max_ms,
               ROUND(AVG(items_count) FILTER (WHERE items_count IS NOT NULL))::int AS avg_items,
               ARRAY_AGG(DISTINCT error_kind) FILTER (WHERE error_kind IS NOT NULL AND error_kind <> '') AS error_kinds
        FROM source_health_events
        WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
          AND kind IN ('addon_catalog', 'addon_stream', 'subtitles', 'credits', 'trailer')
        GROUP BY target_host, kind
        ORDER BY requests DESC
        LIMIT 30
      `,
      sql`
        SELECT target_host,
               COUNT(*)::int AS requests,
               COUNT(*) FILTER (WHERE ok)::int AS successes,
               COUNT(*) FILTER (WHERE error_kind = 'non_media')::int AS non_media_errors,
               COUNT(*) FILTER (WHERE error_kind = 'timeout')::int AS timeouts,
               PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE latency_ms IS NOT NULL)::int AS p50_ms,
               PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE latency_ms IS NOT NULL)::int AS p95_ms,
               ARRAY_AGG(DISTINCT error_kind) FILTER (WHERE error_kind IS NOT NULL AND error_kind <> '') AS error_kinds
        FROM source_health_events
        WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
          AND kind = 'stream_mirror'
        GROUP BY target_host
        ORDER BY requests DESC
        LIMIT 30
      `,
      sql`
        SELECT
          COUNT(*)::int AS refreshes,
          COALESCE(SUM((payload_json->>'ptNegativeInserted')::int), 0)::int AS pt_negative_total,
          COALESCE(SUM((payload_json->>'degradedShelvesSaved')::int), 0)::int AS degraded_saved_total
        FROM tv_telemetry_events
        WHERE event_type = 'catalog_refresh'
          AND occurred_at >= NOW() - make_interval(hours => ${hours})
      `,
      getRemoteRules(),
    ]);

  return {
    range,
    missingRanking: missingRanking.map((r) => ({
      contentId: String(r.content_id),
      title: String(r.title || r.content_id),
      mediaType: String(r.media_type || "movie"),
      reason: String(r.reason),
      attempts: Number(r.attempts ?? 0),
      uniqueDevices: Number(r.unique_devices ?? 0),
      lastSeenAt: r.last_seen_at ? new Date(r.last_seen_at as string).toISOString() : null,
    })),
    missingByReason: missingByReason.map((r) => ({
      reason: String(r.reason),
      attempts: Number(r.attempts ?? 0),
      titles: Number(r.titles ?? 0),
    })),
    addonHealth: addonHealth.map((r) => {
      const reqs = Number(r.requests ?? 0);
      const ok = Number(r.successes ?? 0);
      const avgItems = r.avg_items !== null && r.avg_items !== undefined ? Number(r.avg_items) : null;
      const errorKinds = Array.isArray(r.error_kinds) ? r.error_kinds.map(String).filter(Boolean) : [];
      const kind = String(r.kind);
      const isItemYieldKind = kind === "addon_catalog" || kind === "addon_stream" || kind === "subtitles";
      const zeroYield = isItemYieldKind && reqs >= 2 && ok === reqs && avgItems === 0;
      return {
        host: String(r.target_host),
        kind,
        requests: reqs,
        successPct: reqs > 0 ? Math.round((ok / reqs) * 1000) / 10 : 0,
        timeouts: Number(r.timeouts ?? 0),
        p50Ms: r.p50_ms !== null && r.p50_ms !== undefined ? Number(r.p50_ms) : null,
        p95Ms: r.p95_ms !== null && r.p95_ms !== undefined ? Number(r.p95_ms) : null,
        maxMs: r.max_ms !== null && r.max_ms !== undefined ? Number(r.max_ms) : null,
        avgItems,
        errorKinds,
        zeroYield,
      };
    }),
    mirrorHealth: mirrorHealth.map((r) => {
      const reqs = Number(r.requests ?? 0);
      const ok = Number(r.successes ?? 0);
      const errorKinds = Array.isArray(r.error_kinds) ? r.error_kinds.map(String).filter(Boolean) : [];
      return {
        host: String(r.target_host),
        requests: reqs,
        successPct: reqs > 0 ? Math.round((ok / reqs) * 1000) / 10 : 0,
        nonMediaErrors: Number(r.non_media_errors ?? 0),
        timeouts: Number(r.timeouts ?? 0),
        p50Ms: r.p50_ms !== null && r.p50_ms !== undefined ? Number(r.p50_ms) : null,
        p95Ms: r.p95_ms !== null && r.p95_ms !== undefined ? Number(r.p95_ms) : null,
        errorKinds,
      };
    }),
    catalogTranslation: {
      refreshes: Number(ptTranslationHealth[0]?.refreshes ?? 0),
      ptNegativeTotal: Number(ptTranslationHealth[0]?.pt_negative_total ?? 0),
      degradedSavedTotal: Number(ptTranslationHealth[0]?.degraded_saved_total ?? 0),
    },
    remoteRules,
  };
}

/**
 * Tab 3: Player (QoE) & TV ao Vivo / IPTV (Zero PII)
 */
export async function getAdminPlayerMetrics(range: AdminRangeKey) {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);
  const hours = rangeToHours(range);

  const [
    vodSummary,
    liveSummary,
    errorBreakdown,
    subtitleDist,
    iptvPlaylists,
    failingLiveChannels,
    byVersion,
    recentSessions,
  ] = await Promise.all([
      sql`
        SELECT
          COUNT(*)::int AS sessions,
          COUNT(*) FILTER (WHERE abandoned_before_play)::int AS abandoned,
          COUNT(*) FILTER (WHERE error_code IS NOT NULL)::int AS errored,
          COUNT(*) FILTER (WHERE decoder_error)::int AS decoder_errors,
          COUNT(*) FILTER (WHERE completed)::int AS completed,
          PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY ttff_ms) FILTER (WHERE ttff_ms IS NOT NULL)::int AS ttff_p50_ms,
          PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY ttff_ms) FILTER (WHERE ttff_ms IS NOT NULL)::int AS ttff_p95_ms,
          PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY source_resolve_ms) FILTER (WHERE source_resolve_ms IS NOT NULL)::int AS resolve_p50_ms,
          PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY probe_ms) FILTER (WHERE probe_ms IS NOT NULL)::int AS probe_p50_ms,
          PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY player_buffer_ms) FILTER (WHERE player_buffer_ms IS NOT NULL)::int AS buffer_p50_ms,
          COALESCE(SUM(rebuffer_count), 0)::int AS total_rebuffers,
          COALESCE(SUM(rebuffer_ms), 0)::bigint AS total_rebuffer_ms,
          COALESCE(SUM(stall_timeout_count), 0)::int AS stall_timeouts,
          COALESCE(SUM(watched_ms), 0)::bigint AS total_watched_ms,
          COALESCE(AVG(failover_count), 0)::float AS avg_failovers
        FROM playback_sessions
        WHERE mode = 'vod'
          AND occurred_at >= NOW() - make_interval(hours => ${hours})
      `,
      sql`
        SELECT
          COUNT(*)::int AS sessions,
          COUNT(*) FILTER (WHERE abandoned_before_play)::int AS abandoned,
          COUNT(*) FILTER (WHERE error_code IS NOT NULL)::int AS errored,
          PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY ttff_ms) FILTER (WHERE ttff_ms IS NOT NULL)::int AS ttff_p50_ms,
          COALESCE(SUM(rebuffer_count), 0)::int AS total_rebuffers,
          COALESCE(SUM(stall_timeout_count), 0)::int AS stall_timeouts,
          COALESCE(SUM(watched_ms), 0)::bigint AS total_watched_ms
        FROM playback_sessions
        WHERE mode = 'live'
          AND occurred_at >= NOW() - make_interval(hours => ${hours})
      `,
      sql`
        SELECT error_code, mode, COUNT(*)::int AS count, COUNT(DISTINCT device_id)::int AS devices
        FROM playback_sessions
        WHERE error_code IS NOT NULL
          AND occurred_at >= NOW() - make_interval(hours => ${hours})
        GROUP BY error_code, mode
        ORDER BY count DESC
        LIMIT 20
      `,
      sql`
        SELECT subtitle_mode, COUNT(*)::int AS sessions
        FROM playback_sessions
        WHERE mode = 'vod'
          AND occurred_at >= NOW() - make_interval(hours => ${hours})
        GROUP BY subtitle_mode
        ORDER BY sessions DESC
      `,
      sql`
        SELECT target_host,
               COUNT(*)::int AS syncs,
               COUNT(*) FILTER (WHERE ok)::int AS successes,
               ROUND(AVG(items_count) FILTER (WHERE items_count IS NOT NULL))::int AS avg_channels,
               PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE latency_ms IS NOT NULL)::int AS p50_ms
        FROM source_health_events
        WHERE kind = 'iptv_playlist'
          AND occurred_at >= NOW() - make_interval(hours => ${hours})
        GROUP BY target_host
        ORDER BY syncs DESC
        LIMIT 20
      `,
      sql`
        SELECT COALESCE(NULLIF(title, ''), content_id) AS channel_name,
               source_host,
               COUNT(*)::int AS attempts,
               COUNT(*) FILTER (WHERE error_code IS NOT NULL OR stall_timeout_count > 0)::int AS failures
        FROM playback_sessions
        WHERE mode = 'live'
          AND occurred_at >= NOW() - make_interval(hours => ${hours})
        GROUP BY 1, source_host
        HAVING COUNT(*) FILTER (WHERE error_code IS NOT NULL OR stall_timeout_count > 0) > 0
        ORDER BY failures DESC
        LIMIT 20
      `,
      sql`
        SELECT COALESCE(NULLIF(app_version, ''), 'desconhecida') AS app_version,
               COUNT(*)::int AS sessions,
               COUNT(*) FILTER (WHERE error_code IS NOT NULL)::int AS errored,
               PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY ttff_ms) FILTER (WHERE ttff_ms IS NOT NULL)::int AS ttff_p50_ms
        FROM playback_sessions
        WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
        GROUP BY 1
        ORDER BY sessions DESC
        LIMIT 10
      `,
      sql`
        SELECT id, mode, device_name, app_version, is_low_ram, content_id, title, media_type,
               origin_surface, addon_id, source_host, ttff_ms, source_resolve_ms, probe_ms,
               player_buffer_ms, subtitle_mode, watched_ms, duration_ms, rebuffer_count,
               stall_timeout_count, failover_count, abandoned_before_play, completed,
               error_code, decoder_error, video_resolution, audio_profile, occurred_at
        FROM playback_sessions
        WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
        ORDER BY occurred_at DESC
        LIMIT 25
      `,
    ]);

  const v = vodSummary[0] ?? {};
  const l = liveSummary[0] ?? {};
  const vodWatchedMs = Number(v.total_watched_ms ?? 0);
  const vodRebufferMs = Number(v.total_rebuffer_ms ?? 0);
  const vodSessions = Number(v.sessions ?? 0);
  const liveSessions = Number(l.sessions ?? 0);

  return {
    range,
    vod: {
      sessions: vodSessions,
      abandonmentPct: vodSessions > 0 ? Math.round((Number(v.abandoned ?? 0) / vodSessions) * 1000) / 10 : 0,
      errorPct: vodSessions > 0 ? Math.round((Number(v.errored ?? 0) / vodSessions) * 1000) / 10 : 0,
      decoderErrors: Number(v.decoder_errors ?? 0),
      completionPct: vodSessions > 0 ? Math.round((Number(v.completed ?? 0) / vodSessions) * 1000) / 10 : 0,
      ttffP50Ms: v.ttff_p50_ms != null ? Number(v.ttff_p50_ms) : null,
      ttffP95Ms: v.ttff_p95_ms != null ? Number(v.ttff_p95_ms) : null,
      resolveP50Ms: v.resolve_p50_ms != null ? Number(v.resolve_p50_ms) : null,
      probeP50Ms: v.probe_p50_ms != null ? Number(v.probe_p50_ms) : null,
      bufferP50Ms: v.buffer_p50_ms != null ? Number(v.buffer_p50_ms) : null,
      totalRebuffers: Number(v.total_rebuffers ?? 0),
      rebufferRatioPct:
        vodWatchedMs + vodRebufferMs > 0
          ? Math.round((vodRebufferMs / (vodWatchedMs + vodRebufferMs)) * 10000) / 100
          : 0,
      stallTimeouts: Number(v.stall_timeouts ?? 0),
      avgFailovers: Math.round(Number(v.avg_failovers ?? 0) * 100) / 100,
    },
    live: {
      sessions: liveSessions,
      abandonmentPct: liveSessions > 0 ? Math.round((Number(l.abandoned ?? 0) / liveSessions) * 1000) / 10 : 0,
      errorPct: liveSessions > 0 ? Math.round((Number(l.errored ?? 0) / liveSessions) * 1000) / 10 : 0,
      ttffP50Ms: l.ttff_p50_ms != null ? Number(l.ttff_p50_ms) : null,
      totalRebuffers: Number(l.total_rebuffers ?? 0),
      stallTimeouts: Number(l.stall_timeouts ?? 0),
      watchedHours: Math.round((Number(l.total_watched_ms ?? 0) / 3_600_000) * 10) / 10,
    },
    errorBreakdown: errorBreakdown.map((r) => ({
      errorCode: String(r.error_code),
      mode: String(r.mode),
      count: Number(r.count ?? 0),
      devices: Number(r.devices ?? 0),
    })),
    subtitleDist: subtitleDist.map((r) => ({
      mode: String(r.subtitle_mode || "none"),
      sessions: Number(r.sessions ?? 0),
    })),
    iptvPlaylists: iptvPlaylists.map((r) => {
      const syncs = Number(r.syncs ?? 0);
      const ok = Number(r.successes ?? 0);
      return {
        host: String(r.target_host),
        syncs,
        successPct: syncs > 0 ? Math.round((ok / syncs) * 1000) / 10 : 0,
        avgChannels: r.avg_channels != null ? Number(r.avg_channels) : null,
        p50Ms: r.p50_ms != null ? Number(r.p50_ms) : null,
      };
    }),
    failingLiveChannels: failingLiveChannels.map((r) => ({
      channelName: String(r.channel_name),
      sourceHost: String(r.source_host || "custom_host"),
      attempts: Number(r.attempts ?? 0),
      failures: Number(r.failures ?? 0),
    })),
    byVersion: byVersion.map((r) => ({
      appVersion: String(r.app_version),
      sessions: Number(r.sessions ?? 0),
      errored: Number(r.errored ?? 0),
      ttffP50Ms: r.ttff_p50_ms != null ? Number(r.ttff_p50_ms) : null,
    })),
    recentSessions: recentSessions.map((s) => ({
      id: Number(s.id),
      mode: String(s.mode || "vod"),
      deviceName: String(s.device_name || "Android TV"),
      appVersion: String(s.app_version || ""),
      isLowRam: s.is_low_ram != null ? Boolean(s.is_low_ram) : null,
      contentId: String(s.content_id || ""),
      title: String(s.title || s.content_id || "—"),
      mediaType: String(s.media_type || ""),
      originSurface: String(s.origin_surface || ""),
      addonId: String(s.addon_id || ""),
      sourceHost: String(s.source_host || ""),
      ttffMs: s.ttff_ms != null ? Number(s.ttff_ms) : null,
      sourceResolveMs: s.source_resolve_ms != null ? Number(s.source_resolve_ms) : null,
      probeMs: s.probe_ms != null ? Number(s.probe_ms) : null,
      playerBufferMs: s.player_buffer_ms != null ? Number(s.player_buffer_ms) : null,
      subtitleMode: String(s.subtitle_mode || "none"),
      watchedMs: Number(s.watched_ms ?? 0),
      durationMs: Number(s.duration_ms ?? 0),
      rebufferCount: Number(s.rebuffer_count ?? 0),
      stallTimeoutCount: Number(s.stall_timeout_count ?? 0),
      failoverCount: Number(s.failover_count ?? 0),
      abandonedBeforePlay: Boolean(s.abandoned_before_play),
      completed: Boolean(s.completed),
      errorCode: s.error_code ? String(s.error_code) : null,
      decoderError: Boolean(s.decoder_error),
      videoResolution: String(s.video_resolution || ""),
      audioProfile: String(s.audio_profile || ""),
      occurredAt: s.occurred_at ? new Date(s.occurred_at as string).toISOString() : null,
    })),
  };
}

/**
 * Tab 4: Crashes, ANRs, LMK, Cold Start & Parque 1 GB RAM (Zero PII)
 */
export async function getAdminStabilityMetrics(range: AdminRangeKey) {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);
  const hours = rangeToHours(range);

  const [crashGroups, kindCounts, coldStartStats, hardwareDist, trimCounts, mappings, fleetRows] = await Promise.all([
    sql`
      SELECT fingerprint,
             MAX(kind) AS kind,
             MAX(exception_class) AS exception_class,
             MAX(message) AS message,
             MAX(activity_name) AS activity_name,
             MAX(app_version) AS latest_app_version,
             MAX(version_code) AS latest_version_code,
             MAX(stacktrace) AS sample_stacktrace,
             COUNT(*)::int AS occurrences,
             COUNT(DISTINCT device_id)::int AS impacted_devices,
             COUNT(*) FILTER (WHERE is_low_ram)::int AS low_ram_occurrences,
             MAX(occurred_at) AS last_seen_at
      FROM tv_crash_reports
      WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY fingerprint
      ORDER BY occurrences DESC, last_seen_at DESC
      LIMIT 25
    `,
    sql`
      SELECT kind, COUNT(*)::int AS total, COUNT(DISTINCT device_id)::int AS devices
      FROM tv_crash_reports
      WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY kind
    `,
    sql`
      SELECT
        COUNT(*)::int AS boots,
        PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY (payload_json->>'totalMs')::int) FILTER (WHERE payload_json ? 'totalMs')::int AS total_p50_ms,
        PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY (payload_json->>'totalMs')::int) FILTER (WHERE payload_json ? 'totalMs')::int AS total_p95_ms,
        COUNT(*) FILTER (WHERE COALESCE((payload_json->>'hitSafetyCap')::boolean, false))::int AS hit_cap_6s,
        PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY (payload_json->>'wallpaperMs')::int) FILTER (WHERE payload_json ? 'wallpaperMs')::int AS wallpaper_p50_ms,
        PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY (payload_json->>'appsMs')::int) FILTER (WHERE payload_json ? 'appsMs')::int AS apps_p50_ms,
        PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY (payload_json->>'continueMs')::int) FILTER (WHERE payload_json ? 'continueMs')::int AS continue_p50_ms,
        PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY (payload_json->>'weatherMs')::int) FILTER (WHERE payload_json ? 'weatherMs')::int AS weather_p50_ms,
        PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY (payload_json->>'catalogMs')::int) FILTER (WHERE payload_json ? 'catalogMs')::int AS catalog_p50_ms
      FROM tv_telemetry_events
      WHERE event_type = 'cold_start'
        AND occurred_at >= NOW() - make_interval(hours => ${hours})
    `,
    sql`
      SELECT
        COUNT(*)::int AS total_active,
        COUNT(*) FILTER (WHERE is_low_ram = TRUE)::int AS low_ram_count,
        COUNT(*) FILTER (WHERE supports_4k = TRUE)::int AS supports_4k_count,
        COUNT(*) FILTER (WHERE device_ram_mb IS NOT NULL)::int AS reported_hw_count,
        COUNT(*) FILTER (WHERE diagnostics_enabled = FALSE)::int AS opt_out_count
      FROM devices
      WHERE revoked_at IS NULL
    `,
    sql`
      SELECT
        COUNT(*)::int AS events,
        COALESCE(SUM((payload_json->>'lowMemoryCount')::int), 0)::int AS low_memory_total,
        COALESCE(SUM((payload_json->>'trimBackgroundCount')::int), 0)::int AS trim_bg_total
      FROM tv_telemetry_events
      WHERE event_type = 'memory_trim'
        AND occurred_at >= NOW() - make_interval(hours => ${hours})
    `,
    sql`
      SELECT version_code, app_version, filtered, LENGTH(mapping_text)::int AS size_bytes, uploaded_at
      FROM r8_proguard_mappings
      ORDER BY version_code DESC
      LIMIT 15
    `,
    sql`
      SELECT id, device_name, app_version, device_ram_mb, is_low_ram, android_api,
             supports_4k, codec_caps_json, diagnostics_enabled, last_seen_at, created_at
      FROM devices
      WHERE revoked_at IS NULL
      ORDER BY last_seen_at DESC
      LIMIT 50
    `,
  ]);

  const mappingCodes = new Set(mappings.map((m) => Number(m.version_code)));
  const cs = coldStartStats[0] ?? {};
  const hw = hardwareDist[0] ?? {};

  return {
    range,
    kindCounts: kindCounts.map((k) => ({
      kind: String(k.kind),
      total: Number(k.total ?? 0),
      devices: Number(k.devices ?? 0),
    })),
    crashGroups: crashGroups.map((g) => {
      const vc = g.latest_version_code != null ? Number(g.latest_version_code) : null;
      return {
        fingerprint: String(g.fingerprint),
        kind: String(g.kind),
        exceptionClass: String(g.exception_class),
        message: String(g.message || ""),
        activityName: String(g.activity_name || ""),
        appVersion: String(g.latest_app_version || ""),
        versionCode: vc,
        hasMapping: vc !== null && mappingCodes.has(vc),
        sampleStacktrace: String(g.sample_stacktrace || ""),
        occurrences: Number(g.occurrences ?? 0),
        impactedDevices: Number(g.impacted_devices ?? 0),
        lowRamOccurrences: Number(g.low_ram_occurrences ?? 0),
        lastSeenAt: g.last_seen_at ? new Date(g.last_seen_at as string).toISOString() : null,
      };
    }),
    coldStart: {
      boots: Number(cs.boots ?? 0),
      totalP50Ms: cs.total_p50_ms != null ? Number(cs.total_p50_ms) : null,
      totalP95Ms: cs.total_p95_ms != null ? Number(cs.total_p95_ms) : null,
      hitCap6s: Number(cs.hit_cap_6s ?? 0),
      flagsP50: {
        wallpaperMs: cs.wallpaper_p50_ms != null ? Number(cs.wallpaper_p50_ms) : null,
        appsMs: cs.apps_p50_ms != null ? Number(cs.apps_p50_ms) : null,
        continueMs: cs.continue_p50_ms != null ? Number(cs.continue_p50_ms) : null,
        weatherMs: cs.weather_p50_ms != null ? Number(cs.weather_p50_ms) : null,
        catalogMs: cs.catalog_p50_ms != null ? Number(cs.catalog_p50_ms) : null,
      },
    },
    hardware: {
      totalActive: Number(hw.total_active ?? 0),
      reportedHwCount: Number(hw.reported_hw_count ?? 0),
      lowRamCount: Number(hw.low_ram_count ?? 0),
      supports4kCount: Number(hw.supports_4k_count ?? 0),
      optOutCount: Number(hw.opt_out_count ?? 0),
      lowMemoryEvents: Number(trimCounts[0]?.low_memory_total ?? 0),
      trimBgEvents: Number(trimCounts[0]?.trim_bg_total ?? 0),
    },
    mappings: mappings.map((m) => ({
      versionCode: Number(m.version_code),
      appVersion: String(m.app_version || ""),
      filtered: Boolean(m.filtered),
      sizeBytes: Number(m.size_bytes ?? 0),
      uploadedAt: m.uploaded_at ? new Date(m.uploaded_at as string).toISOString() : null,
    })),
    fleet: fleetRows.map((d) => {
      const lastSeenMs = d.last_seen_at ? new Date(d.last_seen_at as string).getTime() : 0;
      const ageMs = lastSeenMs > 0 ? Date.now() - lastSeenMs : Number.MAX_SAFE_INTEGER;
      const status = ageMs <= 15 * 60_000 ? "online" : ageMs <= 24 * 3_600_000 ? "idle" : "stale";
      return {
        id: String(d.id).slice(0, 8),
        deviceName: String(d.device_name || "Android TV"),
        appVersion: String(d.app_version || "—"),
        ramMb: d.device_ram_mb != null ? Number(d.device_ram_mb) : null,
        isLowRam: d.is_low_ram != null ? Boolean(d.is_low_ram) : null,
        androidApi: d.android_api != null ? Number(d.android_api) : null,
        supports4k: d.supports_4k != null ? Boolean(d.supports_4k) : null,
        codecCaps: (d.codec_caps_json && typeof d.codec_caps_json === "object"
          ? d.codec_caps_json
          : null) as Record<string, unknown> | null,
        diagnosticsEnabled: Boolean(d.diagnostics_enabled),
        status,
        lastSeenAt: d.last_seen_at ? new Date(d.last_seen_at as string).toISOString() : null,
      };
    }),
  };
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

/**
 * Ultra-lightweight Live Telemetry Stream for NOC 5s polling (Zero PII, zero COUNT(*)).
 */
export async function getAdminLiveFeed(limit = 45): Promise<{
  serverTimeIso: string;
  items: LiveFeedItem[];
}> {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);

  const [playRows, healthRows, missingRows, telRows, searchRows, crashRows] = await Promise.all([
    sql`
      SELECT id, mode, device_name, title, source_host, ttff_ms, watched_ms,
             rebuffer_count, error_code, decoder_error, video_resolution, occurred_at
      FROM playback_sessions
      ORDER BY occurred_at DESC
      LIMIT 15
    `,
    sql`
      SELECT id, kind, target_host, ok, status_code, latency_ms, error_kind, items_count, occurred_at
      FROM source_health_events
      ORDER BY occurred_at DESC
      LIMIT 15
    `,
    sql`
      SELECT id, title, content_id, media_type, reason, sources_count, occurred_at
      FROM missing_source_events
      ORDER BY occurred_at DESC
      LIMIT 10
    `,
    sql`
      SELECT id, device_name, event_type, payload_json, occurred_at
      FROM tv_telemetry_events
      ORDER BY occurred_at DESC
      LIMIT 15
    `,
    sql`
      SELECT id, query_normalized, input_mode, results_count, latency_ms, clicked_kind, asr_error, occurred_at
      FROM search_audit_events
      ORDER BY occurred_at DESC
      LIMIT 10
    `,
    sql`
      SELECT id, kind, exception_class, activity_name, device_name, app_version, occurred_at
      FROM tv_crash_reports
      ORDER BY occurred_at DESC
      LIMIT 10
    `,
  ]);

  const items: LiveFeedItem[] = [];

  for (const r of playRows) {
    const err = r.error_code ? String(r.error_code) : null;
    const ttff = r.ttff_ms != null ? `${Number(r.ttff_ms)}ms` : "—";
    const watchedS = Math.round(Number(r.watched_ms ?? 0) / 1000);
    items.push({
      id: `play-${r.id}`,
      ts: new Date(r.occurred_at as string).toISOString(),
      source: "playback",
      kind: `PLAY.${String(r.mode || "vod").toUpperCase()}`,
      severity: err ? "crit" : Number(r.ttff_ms ?? 0) >= 8000 ? "warn" : "ok",
      host: String(r.source_host || "—"),
      summary: `${String(r.title || "Sem título")} (${String(r.device_name || "TV")})`,
      meta: err
        ? `ERR=${err}${r.decoder_error ? " [DECODER]" : ""}`
        : `TTFF=${ttff} WATCH=${watchedS}s ${String(r.video_resolution || "")} REBUF=${Number(r.rebuffer_count ?? 0)}`.trim(),
    });
  }

  for (const r of healthRows) {
    const ok = Boolean(r.ok);
    const itemsCnt = r.items_count != null ? Number(r.items_count) : null;
    const lat = r.latency_ms != null ? `${Number(r.latency_ms)}ms` : "—";
    const zeroYield = ok && itemsCnt === 0 && (r.kind === "addon_catalog" || r.kind === "addon_stream");
    items.push({
      id: `hlth-${r.id}`,
      ts: new Date(r.occurred_at as string).toISOString(),
      source: "source_health",
      kind: `SRC.${String(r.kind).toUpperCase()}`,
      severity: !ok ? "crit" : zeroYield ? "warn" : "ok",
      host: String(r.target_host),
      summary: ok ? (zeroYield ? "HTTP 200 · ZERO-YIELD (0 itens)" : "OK") : `FAIL ${String(r.error_kind || "")}`,
      meta: `LAT=${lat}${r.status_code != null ? ` HTTP=${r.status_code}` : ""}${itemsCnt != null ? ` ITEMS=${itemsCnt}` : ""}`,
    });
  }

  for (const r of missingRows) {
    items.push({
      id: `miss-${r.id}`,
      ts: new Date(r.occurred_at as string).toISOString(),
      source: "missing",
      kind: "MISSING_SRC",
      severity: "warn",
      host: String(r.content_id),
      summary: String(r.title || r.content_id),
      meta: `REASON=${String(r.reason)} SOURCES=${Number(r.sources_count ?? 0)}`,
    });
  }

  for (const r of telRows) {
    const evType = String(r.event_type);
    const p = (r.payload_json ?? {}) as Record<string, unknown>;
    let severity: LiveFeedItem["severity"] = "info";
    let meta = "";
    if (evType === "cold_start") {
      const cap = Boolean(p.hitSafetyCap);
      severity = cap ? "warn" : "ok";
      meta = `TOTAL=${p.totalMs ?? "?"}ms CAP=${cap ? "HIT_6S" : "OK"} WALL=${p.wallpaperMs ?? "?"}ms APPS=${p.appsMs ?? "?"}ms`;
    } else if (evType === "catalog_refresh") {
      const deg = Number(p.degradedShelvesSaved ?? 0);
      severity = deg > 0 ? "warn" : "info";
      meta = `DUR=${p.durationMs ?? "?"}ms CACHE=${Boolean(p.cacheHit)} DEGRADED_SAVED=${deg}`;
    } else if (evType === "poster_failures_summary") {
      severity = Number(p.totalFailed ?? 0) >= 10 ? "warn" : "info";
      meta = `FAILED=${p.totalFailed ?? 0} HOSTS=${JSON.stringify(p.hosts ?? {})}`;
    } else if (evType.includes("error") || evType === "clock_rollback") {
      severity = "crit";
      meta = JSON.stringify(p).slice(0, 120);
    } else {
      meta = JSON.stringify(p).slice(0, 120);
    }
    items.push({
      id: `tel-${r.id}`,
      ts: new Date(r.occurred_at as string).toISOString(),
      source: "telemetry",
      kind: `TV.${evType.toUpperCase()}`,
      severity,
      host: String(r.device_name || "TV"),
      summary: evType,
      meta,
    });
  }

  for (const r of searchRows) {
    const asrErr = r.asr_error ? String(r.asr_error) : null;
    const zero = !asrErr && Number(r.results_count ?? 0) === 0;
    items.push({
      id: `srch-${r.id}`,
      ts: new Date(r.occurred_at as string).toISOString(),
      source: "search",
      kind: `SEARCH.${String(r.input_mode || "text").toUpperCase()}`,
      severity: asrErr ? "crit" : zero ? "warn" : "info",
      host: String(r.input_mode || "text"),
      summary: asrErr ? `ASR_ERR=${asrErr}` : `"${String(r.query_normalized || "")}"`,
      meta: `RES=${Number(r.results_count ?? 0)} LAT=${r.latency_ms ?? "?"}ms${r.clicked_kind ? ` CLICK=${r.clicked_kind}` : ""}`,
    });
  }

  for (const r of crashRows) {
    items.push({
      id: `crsh-${r.id}`,
      ts: new Date(r.occurred_at as string).toISOString(),
      source: "crash",
      kind: String(r.kind || "crash").toUpperCase(),
      severity: "crit",
      host: `${String(r.device_name || "TV")} v${String(r.app_version || "?")}`,
      summary: String(r.exception_class || "Crash"),
      meta: String(r.activity_name || ""),
    });
  }

  items.sort((a, b) => b.ts.localeCompare(a.ts));

  return {
    serverTimeIso: new Date().toISOString(),
    items: items.slice(0, limit),
  };
}

/**
 * Tab 06: OPS & DATABASE (Zero PII; uses pg_stat_user_tables / pg_total_relation_size — zero COUNT(*)).
 */
export async function getAdminOpsMetrics() {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);

  const [dbTables, recentRollups, recentWebhooks, recentOperational, recentAuditLogs] = await Promise.all([
    sql`
      SELECT
        relname AS table_name,
        n_live_tup::bigint AS est_rows,
        n_dead_tup::bigint AS dead_rows,
        pg_total_relation_size(relid)::bigint AS total_bytes,
        pg_indexes_size(relid)::bigint AS index_bytes,
        last_autovacuum
      FROM pg_stat_user_tables
      ORDER BY pg_total_relation_size(relid) DESC
      LIMIT 30
    `,
    sql`
      SELECT day::text AS day, metric_group, metric_key, metrics_json, updated_at
      FROM daily_audit_rollups
      ORDER BY updated_at DESC
      LIMIT 20
    `,
    sql`
      SELECT id, provider, event_type, external_id, signature_valid, http_status, outcome, error_message, created_at
      FROM webhook_events
      ORDER BY created_at DESC
      LIMIT 20
    `,
    sql`
      SELECT id, category, severity, code, message, created_at
      FROM operational_events
      ORDER BY created_at DESC
      LIMIT 25
    `,
    sql`
      SELECT id, action, target_type, target_id, details_json, created_at
      FROM admin_audit_logs
      ORDER BY created_at DESC
      LIMIT 20
    `,
  ]);

  const totalDbBytes = dbTables.reduce((acc, t) => acc + Number(t.total_bytes ?? 0), 0);
  const lastRollupAt = recentRollups[0]?.updated_at
    ? new Date(recentRollups[0].updated_at as string).toISOString()
    : null;

  return {
    generatedAt: new Date().toISOString(),
    database: {
      totalBytes: totalDbBytes,
      tables: dbTables.map((t) => ({
        tableName: String(t.table_name),
        estRows: Number(t.est_rows ?? 0),
        deadRows: Number(t.dead_rows ?? 0),
        totalBytes: Number(t.total_bytes ?? 0),
        indexBytes: Number(t.index_bytes ?? 0),
        lastAutovacuum: t.last_autovacuum ? new Date(t.last_autovacuum as string).toISOString() : null,
      })),
    },
    retention: {
      rawDays: 60,
      crashDays: 90,
      expiredTokensHours: 24,
      cronScheduleUtc: "0 4 * * *",
      lastRollupAt,
      recentRollups: recentRollups.map((r) => ({
        day: String(r.day).slice(0, 10),
        metricGroup: String(r.metric_group),
        metricKey: String(r.metric_key),
        metrics: (r.metrics_json ?? {}) as Record<string, unknown>,
        updatedAt: r.updated_at ? new Date(r.updated_at as string).toISOString() : null,
      })),
    },
    recentWebhooks: recentWebhooks.map((w) => ({
      id: Number(w.id),
      provider: String(w.provider),
      eventType: String(w.event_type),
      externalId: String(w.external_id),
      signatureValid: Boolean(w.signature_valid),
      httpStatus: Number(w.http_status),
      outcome: String(w.outcome),
      errorMessage: w.error_message ? String(w.error_message) : null,
      createdAt: new Date(w.created_at as string).toISOString(),
    })),
    recentOperational: recentOperational.map((o) => ({
      id: Number(o.id),
      category: String(o.category),
      severity: String(o.severity),
      code: String(o.code),
      message: String(o.message),
      createdAt: new Date(o.created_at as string).toISOString(),
    })),
    recentAuditLogs: recentAuditLogs.map((a) => ({
      id: Number(a.id),
      action: String(a.action),
      targetType: String(a.target_type),
      targetId: String(a.target_id),
      details: a.details_json ?? {},
      createdAt: new Date(a.created_at as string).toISOString(),
    })),
  };
}

/**
 * Tab 5: Negócio, Conteúdo, Busca & Operação (Pilar 5, 6 e 7)
 * Search and playback content rankings stay strictly aggregated (zero users.email).
 */
export async function getAdminBusinessMetrics(range: AdminRangeKey) {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);
  const hours = rangeToHours(range);

  const [
    pairingFunnel,
    paymentMix,
    sandboxSummary,
    economyElasticity,
    subscriptionEvents,
    topWatchedCloud,
    originAttribution,
    tvFunnelRows,
    topSearchZero,
    topSearchAll,
    searchModes,
    recentWebhooks,
    recentOperational,
    recentAuditLogs,
  ] = await Promise.all([
    sql`
      SELECT
        COUNT(*)::int AS started,
        COUNT(*) FILTER (WHERE status IN ('APPROVED', 'CONSUMED'))::int AS approved,
        COUNT(*) FILTER (WHERE status = 'CONSUMED')::int AS consumed,
        COUNT(*) FILTER (WHERE status = 'EXPIRED' OR (status = 'PENDING' AND expires_at < NOW()))::int AS expired,
        COUNT(*) FILTER (WHERE trial_granted = TRUE)::int AS trial_granted,
        COUNT(*) FILTER (WHERE trial_denial_reason = 'device_used')::int AS denied_device_used,
        COUNT(*) FILTER (WHERE trial_denial_reason = 'account_used')::int AS denied_account_used
      FROM device_pairings
      WHERE created_at >= NOW() - make_interval(hours => ${hours})
    `,
    sql`
      SELECT method,
             COUNT(*) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false)::int AS approved_count,
             COUNT(*) FILTER (WHERE status = 'pending' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false)::int AS pending_count,
             COUNT(*) FILTER (WHERE status = 'rejected' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false)::int AS rejected_count,
             COALESCE(SUM(amount_cents) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false), 0)::bigint AS revenue_cents,
             COALESCE(AVG(amount_cents) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false), 0)::int AS avg_cents
      FROM payments
      WHERE created_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY method
      ORDER BY revenue_cents DESC
    `,
    sql`
      SELECT
        COUNT(*) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = true)::int AS sandbox_approved_count,
        COALESCE(SUM(amount_cents) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = true), 0)::bigint AS sandbox_revenue_cents,
        COUNT(*) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false)::int AS prod_approved_count,
        COALESCE(SUM(amount_cents) FILTER (WHERE status = 'approved' AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false), 0)::bigint AS prod_revenue_cents
      FROM payments
      WHERE created_at >= NOW() - make_interval(hours => ${hours})
    `,
    sql`
      SELECT COALESCE(NULLIF(raw_metadata->>'economyBand', ''), 'não registrada') AS economy_band,
             COUNT(*)::int AS payments_count,
             COALESCE(AVG(amount_cents), 0)::int AS avg_cents,
             COUNT(*) FILTER (WHERE method = 'card_recurring')::int AS recurring_count
      FROM payments
      WHERE status = 'approved'
        AND COALESCE((raw_metadata->>'isSandbox')::boolean, false) = false
        AND created_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY 1
      ORDER BY payments_count DESC
    `,
    sql`
      SELECT event_type,
             COUNT(*)::int AS count,
             COALESCE(SUM(amount_cents), 0)::bigint AS total_amount_cents
      FROM subscription_events
      WHERE created_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY event_type
      ORDER BY count DESC
    `,
    sql`
      SELECT
        SPLIT_PART(content_id, ':', 1) AS base_id,
        MAX(title) AS title,
        MAX(media_type) AS media_type,
        COUNT(DISTINCT user_id)::int AS unique_accounts,
        COUNT(*) FILTER (WHERE completed)::int AS completions
      FROM user_watch_progress
      WHERE deleted_at_ms = 0
        AND position_ms >= 60000
        AND updated_at_ms >= (EXTRACT(EPOCH FROM (NOW() - make_interval(hours => ${hours}))) * 1000)::bigint
      GROUP BY 1
      ORDER BY unique_accounts DESC, completions DESC
      LIMIT 15
    `,
    sql`
      SELECT
        COALESCE(NULLIF(origin_surface, ''), 'direct') AS surface,
        COUNT(*)::int AS sessions,
        COUNT(*) FILTER (WHERE NOT abandoned_before_play AND error_code IS NULL)::int AS successes,
        COUNT(*) FILTER (WHERE completed)::int AS completions,
        COALESCE(SUM(watched_ms), 0)::bigint AS total_watched_ms,
        PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY ttff_ms) FILTER (WHERE ttff_ms IS NOT NULL)::int AS ttff_p50_ms
      FROM playback_sessions
      WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY 1
      ORDER BY sessions DESC
      LIMIT 12
    `,
    sql`
      SELECT event_type, COUNT(*)::int AS cnt
      FROM tv_telemetry_events
      WHERE event_type IN ('onboarding_deferred', 'grace_banner_shown', 'paywall_opened', 'license_offline_expired')
        AND occurred_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY event_type
    `,
    sql`
      SELECT query_normalized,
             COUNT(*)::int AS searches,
             COUNT(DISTINCT device_id)::int AS devices
      FROM search_audit_events
      WHERE results_count = 0
        AND query_normalized <> ''
        AND occurred_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY query_normalized
      ORDER BY searches DESC
      LIMIT 20
    `,
    sql`
      SELECT query_normalized,
             COUNT(*)::int AS searches,
             ROUND(AVG(results_count))::int AS avg_results,
             COUNT(*) FILTER (WHERE clicked_kind IS NOT NULL)::int AS clicks
      FROM search_audit_events
      WHERE query_normalized <> ''
        AND occurred_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY query_normalized
      ORDER BY searches DESC
      LIMIT 15
    `,
    sql`
      SELECT input_mode,
             COUNT(*)::int AS searches,
             COUNT(*) FILTER (WHERE results_count = 0)::int AS zero_results,
             COUNT(*) FILTER (WHERE asr_error IS NOT NULL)::int AS asr_errors,
             PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE latency_ms IS NOT NULL)::int AS p50_ms
      FROM search_audit_events
      WHERE occurred_at >= NOW() - make_interval(hours => ${hours})
      GROUP BY input_mode
    `,
    sql`
      SELECT id, provider, event_type, external_id, signature_valid, http_status, outcome, error_message, created_at
      FROM webhook_events
      ORDER BY created_at DESC
      LIMIT 20
    `,
    sql`
      SELECT id, category, severity, code, message, created_at
      FROM operational_events
      ORDER BY created_at DESC
      LIMIT 25
    `,
    sql`
      SELECT id, action, target_type, target_id, details_json, created_at
      FROM admin_audit_logs
      ORDER BY created_at DESC
      LIMIT 20
    `,
  ]);

  const pf = pairingFunnel[0] ?? {};
  const sb = sandboxSummary[0] ?? {};
  const tvFunnelMap = new Map<string, number>(
    tvFunnelRows.map((row) => [String(row.event_type), Number(row.cnt ?? 0)])
  );

  return {
    range,
    pairingFunnel: {
      started: Number(pf.started ?? 0),
      approved: Number(pf.approved ?? 0),
      consumed: Number(pf.consumed ?? 0),
      expired: Number(pf.expired ?? 0),
      trialGranted: Number(pf.trial_granted ?? 0),
      deniedDeviceUsed: Number(pf.denied_device_used ?? 0),
      deniedAccountUsed: Number(pf.denied_account_used ?? 0),
    },
    tvFunnel: {
      onboardingDeferred: tvFunnelMap.get("onboarding_deferred") ?? 0,
      graceBannerShown: tvFunnelMap.get("grace_banner_shown") ?? 0,
      paywallOpened: tvFunnelMap.get("paywall_opened") ?? 0,
      licenseOfflineExpired: tvFunnelMap.get("license_offline_expired") ?? 0,
    },
    revenueSplit: {
      prodApprovedCount: Number(sb.prod_approved_count ?? 0),
      prodRevenueCents: Number(sb.prod_revenue_cents ?? 0),
      sandboxApprovedCount: Number(sb.sandbox_approved_count ?? 0),
      sandboxRevenueCents: Number(sb.sandbox_revenue_cents ?? 0),
    },
    paymentMix: paymentMix.map((p) => ({
      method: String(p.method),
      approvedCount: Number(p.approved_count ?? 0),
      pendingCount: Number(p.pending_count ?? 0),
      rejectedCount: Number(p.rejected_count ?? 0),
      revenueCents: Number(p.revenue_cents ?? 0),
      avgCents: Number(p.avg_cents ?? 0),
    })),
    economyElasticity: economyElasticity.map((e) => ({
      economyBand: String(e.economy_band),
      paymentsCount: Number(e.payments_count ?? 0),
      avgCents: Number(e.avg_cents ?? 0),
      recurringCount: Number(e.recurring_count ?? 0),
    })),
    subscriptionEvents: subscriptionEvents.map((s) => ({
      eventType: String(s.event_type),
      count: Number(s.count ?? 0),
      totalAmountCents: Number(s.total_amount_cents ?? 0),
    })),
    originAttribution: originAttribution.map((o) => {
      const sessions = Number(o.sessions ?? 0);
      const successes = Number(o.successes ?? 0);
      const completions = Number(o.completions ?? 0);
      return {
        surface: String(o.surface),
        sessions,
        successPct: sessions > 0 ? Math.round((successes / sessions) * 1000) / 10 : 0,
        completionPct: sessions > 0 ? Math.round((completions / sessions) * 1000) / 10 : 0,
        watchedHours: Math.round((Number(o.total_watched_ms ?? 0) / 3_600_000) * 100) / 100,
        ttffP50Ms: o.ttff_p50_ms != null ? Number(o.ttff_p50_ms) : null,
      };
    }),
    topWatchedCloud: topWatchedCloud.map((t) => ({
      contentId: String(t.base_id),
      title: String(t.title || t.base_id),
      mediaType: String(t.media_type || "movie"),
      uniqueAccounts: Number(t.unique_accounts ?? 0),
      completions: Number(t.completions ?? 0),
    })),
    search: {
      zeroResults: topSearchZero.map((s) => ({
        query: String(s.query_normalized),
        searches: Number(s.searches ?? 0),
        devices: Number(s.devices ?? 0),
      })),
      topQueries: topSearchAll.map((s) => ({
        query: String(s.query_normalized),
        searches: Number(s.searches ?? 0),
        avgResults: Number(s.avg_results ?? 0),
        clicks: Number(s.clicks ?? 0),
      })),
      modes: searchModes.map((m) => ({
        inputMode: String(m.input_mode),
        searches: Number(m.searches ?? 0),
        zeroResults: Number(m.zero_results ?? 0),
        asrErrors: Number(m.asr_errors ?? 0),
        p50Ms: m.p50_ms != null ? Number(m.p50_ms) : null,
      })),
    },
    recentWebhooks: recentWebhooks.map((w) => ({
      id: Number(w.id),
      provider: String(w.provider),
      eventType: String(w.event_type),
      externalId: String(w.external_id),
      signatureValid: Boolean(w.signature_valid),
      httpStatus: Number(w.http_status),
      outcome: String(w.outcome),
      errorMessage: w.error_message ? String(w.error_message) : null,
      createdAt: new Date(w.created_at as string).toISOString(),
    })),
    recentOperational: recentOperational.map((o) => ({
      id: Number(o.id),
      category: String(o.category),
      severity: String(o.severity),
      code: String(o.code),
      message: String(o.message),
      createdAt: new Date(o.created_at as string).toISOString(),
    })),
    recentAuditLogs: recentAuditLogs.map((a) => ({
      id: Number(a.id),
      action: String(a.action),
      targetType: String(a.target_type),
      targetId: String(a.target_id),
      details: a.details_json ?? {},
      createdAt: new Date(a.created_at as string).toISOString(),
    })),
  };
}
