import crypto from "crypto";
import type { NeonQueryFunction } from "@neondatabase/serverless";
import { ensureAuditAndTelemetrySchema, getSql } from "./db";

export const RETENTION_POLICY = {
  rawTelemetryDays: 60,
  crashReportsDays: 90,
  expiredTokensHours: 24,
  permanentTables: [
    "daily_audit_rollups",
    "subscription_events",
    "admin_audit_logs",
  ] as const,
} as const;

export interface AuditMaintenanceSummary {
  ranAt: string;
  rollupDaysWindow: number;
  rollupRowsUpserted: number;
  purged: {
    tvTelemetryEvents: number;
    playbackSessions: number;
    missingSourceEvents: number;
    sourceHealthEvents: number;
    searchAuditEvents: number;
    webhookEvents: number;
    operationalEvents: number;
    expiredDevicePairings: number;
    expiredHandoffTokens: number;
    expiredOtpCodes: number;
    tvCrashReports: number;
  };
  retentionPolicy: typeof RETENTION_POLICY;
}

/**
 * Constant-time verification of Vercel Cron's `Authorization: Bearer <CRON_SECRET>` header.
 * Hashes both values with SHA-256 before `timingSafeEqual` so secret length is never leaked.
 */
export function verifyCronSecret(
  authHeader: string | null | undefined,
  expectedSecret: string | undefined = process.env.CRON_SECRET
): boolean {
  const secret = (expectedSecret ?? "").trim();
  if (!secret || secret.length < 8) return false;
  if (!authHeader || typeof authHeader !== "string") return false;

  const match = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
  if (!match) return false;
  const provided = match[1].trim();
  if (!provided) return false;

  const expectedHash = crypto.createHash("sha256").update(secret, "utf8").digest();
  const providedHash = crypto.createHash("sha256").update(provided, "utf8").digest();
  return crypto.timingSafeEqual(expectedHash, providedHash);
}

/**
 * Executes idempotent daily rollups FIRST and ONLY THEN purges raw telemetry/operational
 * tables past the retention window (60 days raw, 90 days crash reports).
 *
 * Permanent tables (`daily_audit_rollups`, `subscription_events`, `admin_audit_logs`)
 * are NEVER purged.
 */
export async function runAuditRollupAndPurge(
  sql: NeonQueryFunction<false, false> = getSql()
): Promise<AuditMaintenanceSummary> {
  await ensureAuditAndTelemetrySchema(sql);

  const rollupDaysWindow = 2;
  const rawDays = RETENTION_POLICY.rawTelemetryDays;
  const crashDays = RETENTION_POLICY.crashReportsDays;
  const expiredTokenHours = RETENTION_POLICY.expiredTokensHours;

  // ==========================================================================
  // PHASE 1: Idempotent Daily Rollups (MUST always run BEFORE any purge!)
  // ==========================================================================
  let rollupRowsUpserted = 0;

  const playbackRollup = await sql`
    WITH agg AS (
      SELECT
        (occurred_at AT TIME ZONE 'UTC')::date AS day,
        mode AS metric_key,
        jsonb_build_object(
          'sessions', COUNT(*)::int,
          'successes', COUNT(*) FILTER (WHERE NOT abandoned_before_play AND error_code IS NULL)::int,
          'abandoned', COUNT(*) FILTER (WHERE abandoned_before_play)::int,
          'errored', COUNT(*) FILTER (WHERE error_code IS NOT NULL)::int,
          'completed', COUNT(*) FILTER (WHERE completed)::int,
          'decoderErrors', COUNT(*) FILTER (WHERE decoder_error)::int,
          'ttffP50Ms', PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY ttff_ms) FILTER (WHERE ttff_ms IS NOT NULL)::int,
          'resolveP50Ms', PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY source_resolve_ms) FILTER (WHERE source_resolve_ms IS NOT NULL)::int,
          'probeP50Ms', PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY probe_ms) FILTER (WHERE probe_ms IS NOT NULL)::int,
          'bufferP50Ms', PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY player_buffer_ms) FILTER (WHERE player_buffer_ms IS NOT NULL)::int,
          'watchedMs', COALESCE(SUM(watched_ms), 0)::bigint,
          'rebufferCount', COALESCE(SUM(rebuffer_count), 0)::int,
          'rebufferMs', COALESCE(SUM(rebuffer_ms), 0)::bigint,
          'stallTimeouts', COALESCE(SUM(stall_timeout_count), 0)::int
        ) AS metrics_json
      FROM playback_sessions
      WHERE occurred_at >= (NOW() AT TIME ZONE 'UTC')::date - make_interval(days => ${rollupDaysWindow})
      GROUP BY 1, 2
    )
    INSERT INTO daily_audit_rollups (day, metric_group, metric_key, metrics_json, updated_at)
    SELECT day, 'playback', metric_key, metrics_json, NOW()
    FROM agg
    ON CONFLICT (day, metric_group, metric_key)
    DO UPDATE SET metrics_json = EXCLUDED.metrics_json, updated_at = NOW()
    RETURNING day
  `;
  rollupRowsUpserted += playbackRollup.length;

  const missingRollup = await sql`
    WITH agg AS (
      SELECT
        (occurred_at AT TIME ZONE 'UTC')::date AS day,
        reason AS metric_key,
        jsonb_build_object(
          'attempts', COUNT(*)::int,
          'uniqueTitles', COUNT(DISTINCT content_id)::int,
          'uniqueDevices', COUNT(DISTINCT device_id)::int
        ) AS metrics_json
      FROM missing_source_events
      WHERE occurred_at >= (NOW() AT TIME ZONE 'UTC')::date - make_interval(days => ${rollupDaysWindow})
      GROUP BY 1, 2
    )
    INSERT INTO daily_audit_rollups (day, metric_group, metric_key, metrics_json, updated_at)
    SELECT day, 'missing_sources', metric_key, metrics_json, NOW()
    FROM agg
    ON CONFLICT (day, metric_group, metric_key)
    DO UPDATE SET metrics_json = EXCLUDED.metrics_json, updated_at = NOW()
    RETURNING day
  `;
  rollupRowsUpserted += missingRollup.length;

  const sourceHealthRollup = await sql`
    WITH agg AS (
      SELECT
        (occurred_at AT TIME ZONE 'UTC')::date AS day,
        (kind || ':' || target_host) AS metric_key,
        jsonb_build_object(
          'requests', COUNT(*)::int,
          'successes', COUNT(*) FILTER (WHERE ok)::int,
          'timeouts', COUNT(*) FILTER (WHERE error_kind = 'timeout')::int,
          'p50Ms', PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE latency_ms IS NOT NULL)::int
        ) AS metrics_json
      FROM source_health_events
      WHERE occurred_at >= (NOW() AT TIME ZONE 'UTC')::date - make_interval(days => ${rollupDaysWindow})
      GROUP BY 1, 2
    )
    INSERT INTO daily_audit_rollups (day, metric_group, metric_key, metrics_json, updated_at)
    SELECT day, 'source_health', metric_key, metrics_json, NOW()
    FROM agg
    ON CONFLICT (day, metric_group, metric_key)
    DO UPDATE SET metrics_json = EXCLUDED.metrics_json, updated_at = NOW()
    RETURNING day
  `;
  rollupRowsUpserted += sourceHealthRollup.length;

  const searchRollup = await sql`
    WITH agg AS (
      SELECT
        (occurred_at AT TIME ZONE 'UTC')::date AS day,
        input_mode AS metric_key,
        jsonb_build_object(
          'searches', COUNT(*)::int,
          'zeroResults', COUNT(*) FILTER (WHERE results_count = 0 AND query_normalized <> '')::int,
          'clicks', COUNT(*) FILTER (WHERE clicked_kind IS NOT NULL)::int,
          'abandoned', COUNT(*) FILTER (WHERE abandoned)::int,
          'asrErrors', COUNT(*) FILTER (WHERE asr_error IS NOT NULL)::int,
          'p50Ms', PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY latency_ms) FILTER (WHERE latency_ms IS NOT NULL)::int
        ) AS metrics_json
      FROM search_audit_events
      WHERE occurred_at >= (NOW() AT TIME ZONE 'UTC')::date - make_interval(days => ${rollupDaysWindow})
      GROUP BY 1, 2
    )
    INSERT INTO daily_audit_rollups (day, metric_group, metric_key, metrics_json, updated_at)
    SELECT day, 'search', metric_key, metrics_json, NOW()
    FROM agg
    ON CONFLICT (day, metric_group, metric_key)
    DO UPDATE SET metrics_json = EXCLUDED.metrics_json, updated_at = NOW()
    RETURNING day
  `;
  rollupRowsUpserted += searchRollup.length;

  const crashRollup = await sql`
    WITH agg AS (
      SELECT
        (occurred_at AT TIME ZONE 'UTC')::date AS day,
        kind AS metric_key,
        jsonb_build_object(
          'total', COUNT(*)::int,
          'impactedDevices', COUNT(DISTINCT device_id)::int,
          'lowRamOccurrences', COUNT(*) FILTER (WHERE is_low_ram)::int
        ) AS metrics_json
      FROM tv_crash_reports
      WHERE occurred_at >= (NOW() AT TIME ZONE 'UTC')::date - make_interval(days => ${rollupDaysWindow})
      GROUP BY 1, 2
    )
    INSERT INTO daily_audit_rollups (day, metric_group, metric_key, metrics_json, updated_at)
    SELECT day, 'stability', metric_key, metrics_json, NOW()
    FROM agg
    ON CONFLICT (day, metric_group, metric_key)
    DO UPDATE SET metrics_json = EXCLUDED.metrics_json, updated_at = NOW()
    RETURNING day
  `;
  rollupRowsUpserted += crashRollup.length;

  const coldStartRollup = await sql`
    WITH agg AS (
      SELECT
        (occurred_at AT TIME ZONE 'UTC')::date AS day,
        'summary'::text AS metric_key,
        jsonb_build_object(
          'boots', COUNT(*)::int,
          'totalP50Ms', PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY (payload_json->>'totalMs')::int) FILTER (WHERE payload_json ? 'totalMs')::int,
          'totalP95Ms', PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY (payload_json->>'totalMs')::int) FILTER (WHERE payload_json ? 'totalMs')::int,
          'hitCap6s', COUNT(*) FILTER (WHERE COALESCE((payload_json->>'hitSafetyCap')::boolean, false))::int
        ) AS metrics_json
      FROM tv_telemetry_events
      WHERE event_type = 'cold_start'
        AND occurred_at >= (NOW() AT TIME ZONE 'UTC')::date - make_interval(days => ${rollupDaysWindow})
      GROUP BY 1
    )
    INSERT INTO daily_audit_rollups (day, metric_group, metric_key, metrics_json, updated_at)
    SELECT day, 'cold_start', metric_key, metrics_json, NOW()
    FROM agg
    ON CONFLICT (day, metric_group, metric_key)
    DO UPDATE SET metrics_json = EXCLUDED.metrics_json, updated_at = NOW()
    RETURNING day
  `;
  rollupRowsUpserted += coldStartRollup.length;

  const deviceSnapshotRollup = await sql`
    INSERT INTO daily_audit_rollups (day, metric_group, metric_key, metrics_json, updated_at)
    SELECT
      (NOW() AT TIME ZONE 'UTC')::date,
      'devices',
      'active_snapshot',
      jsonb_build_object(
        'activeTotal', COUNT(*) FILTER (WHERE revoked_at IS NULL)::int,
        'dauDevices', COUNT(*) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '24 hours')::int,
        'wauDevices', COUNT(*) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '7 days')::int,
        'mauDevices', COUNT(*) FILTER (WHERE revoked_at IS NULL AND last_seen_at >= NOW() - INTERVAL '30 days')::int,
        'lowRamCount', COUNT(*) FILTER (WHERE revoked_at IS NULL AND is_low_ram = TRUE)::int,
        'optOutCount', COUNT(*) FILTER (WHERE revoked_at IS NULL AND diagnostics_enabled = FALSE)::int
      ),
      NOW()
    FROM devices
    ON CONFLICT (day, metric_group, metric_key)
    DO UPDATE SET metrics_json = EXCLUDED.metrics_json, updated_at = NOW()
    RETURNING day
  `;
  rollupRowsUpserted += deviceSnapshotRollup.length;

  // ==========================================================================
  // PHASE 2: Retention Purge (60d raw telemetry & expired tokens; 90d crashes)
  // Permanent tables (daily_audit_rollups, subscription_events, admin_audit_logs)
  // are intentionally untouched.
  // ==========================================================================
  const [
    delTelemetry,
    delPlayback,
    delMissing,
    delHealth,
    delSearch,
    delWebhooks,
    delOperational,
    delPairings,
    delHandoffs,
    delOtps,
    delCrashes,
  ] = await Promise.all([
    sql`
      DELETE FROM tv_telemetry_events
      WHERE occurred_at < NOW() - make_interval(days => ${rawDays})
      RETURNING id
    `,
    sql`
      DELETE FROM playback_sessions
      WHERE occurred_at < NOW() - make_interval(days => ${rawDays})
      RETURNING id
    `,
    sql`
      DELETE FROM missing_source_events
      WHERE occurred_at < NOW() - make_interval(days => ${rawDays})
      RETURNING id
    `,
    sql`
      DELETE FROM source_health_events
      WHERE occurred_at < NOW() - make_interval(days => ${rawDays})
      RETURNING id
    `,
    sql`
      DELETE FROM search_audit_events
      WHERE occurred_at < NOW() - make_interval(days => ${rawDays})
      RETURNING id
    `,
    sql`
      DELETE FROM webhook_events
      WHERE created_at < NOW() - make_interval(days => ${rawDays})
      RETURNING id
    `,
    sql`
      DELETE FROM operational_events
      WHERE created_at < NOW() - make_interval(days => ${rawDays})
      RETURNING id
    `,
    sql`
      DELETE FROM device_pairings
      WHERE expires_at < NOW() - make_interval(days => ${rawDays})
      RETURNING id
    `,
    sql`
      DELETE FROM support_handoff_tokens
      WHERE expires_at < NOW() - make_interval(hours => ${expiredTokenHours})
      RETURNING id
    `,
    sql`
      DELETE FROM auth_otp_codes
      WHERE expires_at < NOW() - make_interval(hours => ${expiredTokenHours})
      RETURNING id
    `,
    sql`
      DELETE FROM tv_crash_reports
      WHERE occurred_at < NOW() - make_interval(days => ${crashDays})
      RETURNING id
    `,
  ]);

  return {
    ranAt: new Date().toISOString(),
    rollupDaysWindow,
    rollupRowsUpserted,
    purged: {
      tvTelemetryEvents: delTelemetry.length,
      playbackSessions: delPlayback.length,
      missingSourceEvents: delMissing.length,
      sourceHealthEvents: delHealth.length,
      searchAuditEvents: delSearch.length,
      webhookEvents: delWebhooks.length,
      operationalEvents: delOperational.length,
      expiredDevicePairings: delPairings.length,
      expiredHandoffTokens: delHandoffs.length,
      expiredOtpCodes: delOtps.length,
      tvCrashReports: delCrashes.length,
    },
    retentionPolicy: RETENTION_POLICY,
  };
}
