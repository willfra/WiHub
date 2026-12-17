import { NextResponse } from "next/server";
import { authenticateTvDevice } from "@/lib/tvAuth";
import { ensureAuditAndTelemetrySchema, getSql } from "@/lib/db";
import { recordOperationalEvent } from "@/lib/auditEvents";
import {
  ALLOWED_CRASH_KINDS,
  ALLOWED_MISSING_SOURCE_REASONS,
  ALLOWED_SOURCE_HEALTH_KINDS,
  checkDeviceTelemetryRateLimit,
  clampInt,
  clampText,
  computeCrashFingerprint,
  extractSafeHost,
  MAX_TELEMETRY_BODY_BYTES,
  normalizeSubtitleMode,
  sanitizeTelemetryBatch,
} from "@/lib/telemetrySanitizer";

export async function POST(req: Request) {
  try {
    const auth = await authenticateTvDevice(req);
    if (!auth.ok) return auth.response;

    const { deviceId, deviceName: authDeviceName } = auth.device;

    const contentLength = Number(req.headers.get("content-length") ?? "0");
    if (Number.isFinite(contentLength) && contentLength > MAX_TELEMETRY_BODY_BYTES) {
      return NextResponse.json(
        { error: "Payload de telemetria excede o limite de 128 KB." },
        { status: 413 }
      );
    }

    const rawText = await req.text();
    if (Buffer.byteLength(rawText, "utf8") > MAX_TELEMETRY_BODY_BYTES) {
      return NextResponse.json(
        { error: "Payload de telemetria excede o limite de 128 KB." },
        { status: 413 }
      );
    }

    let parsedJson: unknown;
    try {
      parsedJson = rawText ? JSON.parse(rawText) : {};
    } catch {
      return NextResponse.json({ error: "JSON inválido." }, { status: 400 });
    }

    const batch = sanitizeTelemetryBatch(parsedJson);
    const rateCheck = checkDeviceTelemetryRateLimit(deviceId, batch.events.length);
    if (!rateCheck.allowed) {
      void recordOperationalEvent({
        category: "tv_telemetry_rate_limit",
        severity: "warn",
        code: rateCheck.reason ?? "rate_limited",
        message: `Device ${deviceId.slice(0, 8)} throttled (${batch.events.length} events)`,
        metadata: { deviceId, eventsCount: batch.events.length, retryAfterSec: rateCheck.retryAfterSec },
      });
      return NextResponse.json(
        { error: "Limite de envio de telemetria atingido temporariamente.", retryAfterSec: rateCheck.retryAfterSec },
        {
          status: 429,
          headers: { "Retry-After": String(rateCheck.retryAfterSec) },
        }
      );
    }

    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);

    const deviceName = batch.deviceName || authDeviceName || "Android TV";

    // Update device hardware/codec inventory and app version when provided (zero PII)
    if (batch.hardwareCaps || batch.appVersion) {
      const hc = batch.hardwareCaps;
      await sql`
        UPDATE devices
        SET app_version = CASE WHEN ${batch.appVersion} <> '' THEN ${batch.appVersion} ELSE app_version END,
            device_ram_mb = COALESCE(${hc?.deviceRamMb ?? null}, device_ram_mb),
            is_low_ram = COALESCE(${hc?.isLowRam ?? null}, is_low_ram),
            android_api = COALESCE(${hc?.androidApi ?? null}, android_api),
            supports_4k = COALESCE(${hc?.supports4k ?? null}, supports_4k),
            codec_caps_json = COALESCE(${hc?.codecCaps ? JSON.stringify(hc.codecCaps) : null}::jsonb, codec_caps_json),
            diagnostics_enabled = COALESCE(${hc?.diagnosticsEnabled ?? null}, diagnostics_enabled),
            last_seen_at = NOW()
        WHERE id = ${deviceId}
      `;
    }

    let accepted = 0;

    for (const ev of batch.events) {
      const p = ev.payload;

      if (ev.eventType === "crash_report") {
        const rawKind = clampText(p.kind, 16).toLowerCase();
        const kind = (ALLOWED_CRASH_KINDS as readonly string[]).includes(rawKind) ? rawKind : "crash";
        const exceptionClass = clampText(p.exceptionClass, 180) || "UnknownException";
        const message = clampText(p.message, 500);
        const stacktrace = typeof p.stacktrace === "string" ? p.stacktrace : "";
        const activityName = clampText(p.activityName, 120);
        const fingerprint =
          clampText(p.fingerprint, 64) ||
          computeCrashFingerprint({ kind, exceptionClass, stacktrace });
        const androidApi = clampInt(p.androidApi, 21, 99) ?? batch.hardwareCaps?.androidApi ?? null;
        const isLowRam =
          typeof p.isLowRam === "boolean" ? p.isLowRam : batch.hardwareCaps?.isLowRam ?? null;

        await sql`
          INSERT INTO tv_crash_reports (
            fingerprint, kind, app_version, version_code, device_name, android_api, is_low_ram,
            exception_class, message, stacktrace, activity_name, device_id, occurred_at
          )
          VALUES (
            ${fingerprint},
            ${kind},
            ${batch.appVersion},
            ${batch.versionCode},
            ${deviceName},
            ${androidApi},
            ${isLowRam},
            ${exceptionClass},
            ${message},
            ${stacktrace},
            ${activityName},
            ${deviceId},
            ${ev.occurredAt}
          )
        `;
        accepted += 1;
        continue;
      }

      if (ev.eventType === "playback_session") {
        const mode = clampText(p.mode, 16).toLowerCase() === "live" ? "live" : "vod";
        const isUserCustom = Boolean(p.isUserCustomHost);
        const sourceHost = extractSafeHost(p.sourceHost, { isUserCustom });
        const addonId = extractSafeHost(p.addonId, { isUserCustom: Boolean(p.isUserCustomAddon) });
        const subtitleMode = normalizeSubtitleMode(p.subtitleMode);

        await sql`
          INSERT INTO playback_sessions (
            device_id, app_version, device_name, is_low_ram, mode,
            content_id, title, media_type, origin_surface, addon_id, source_host,
            ttff_ms, source_resolve_ms, probe_ms, player_buffer_ms, subtitle_mode,
            watched_ms, duration_ms, rebuffer_count, rebuffer_ms, stall_timeout_count,
            failover_count, abandoned_before_play, completed, error_code, decoder_error,
            video_resolution, audio_profile, occurred_at
          )
          VALUES (
            ${deviceId},
            ${batch.appVersion},
            ${deviceName},
            ${typeof p.isLowRam === "boolean" ? p.isLowRam : batch.hardwareCaps?.isLowRam ?? null},
            ${mode},
            ${clampText(p.contentId, 120)},
            ${clampText(p.title, 200)},
            ${clampText(p.mediaType, 32)},
            ${clampText(p.originSurface, 48)},
            ${addonId},
            ${sourceHost},
            ${clampInt(p.ttffMs, 0, 300_000)},
            ${clampInt(p.sourceResolveMs, 0, 120_000)},
            ${clampInt(p.probeMs, 0, 60_000)},
            ${clampInt(p.playerBufferMs, 0, 180_000)},
            ${subtitleMode},
            ${clampInt(p.watchedMs, 0, 86_400_000) ?? 0},
            ${clampInt(p.durationMs, 0, 86_400_000) ?? 0},
            ${clampInt(p.rebufferCount, 0, 10_000) ?? 0},
            ${clampInt(p.rebufferMs, 0, 86_400_000) ?? 0},
            ${clampInt(p.stallTimeoutCount, 0, 1_000) ?? 0},
            ${clampInt(p.failoverCount, 0, 200) ?? 0},
            ${Boolean(p.abandonedBeforePlay)},
            ${Boolean(p.completed)},
            ${clampText(p.errorCode, 80) || null},
            ${Boolean(p.decoderError)},
            ${clampText(p.videoResolution, 32)},
            ${clampText(p.audioProfile, 32)},
            ${ev.occurredAt}
          )
        `;
        accepted += 1;
        continue;
      }

      if (ev.eventType === "missing_source") {
        const contentId = clampText(p.contentId, 120);
        if (!contentId) continue;
        const rawReason = clampText(p.reason, 48).toLowerCase();
        const reason = (ALLOWED_MISSING_SOURCE_REASONS as readonly string[]).includes(rawReason)
          ? rawReason
          : "zero_sources";
        const addonsTried = Array.isArray(p.addonsTried)
          ? p.addonsTried
              .slice(0, 15)
              .map((a) => extractSafeHost(a))
              .filter(Boolean)
          : [];

        await sql`
          INSERT INTO missing_source_events (
            device_id, app_version, content_id, title, media_type, reason, addons_tried, sources_count, occurred_at
          )
          VALUES (
            ${deviceId},
            ${batch.appVersion},
            ${contentId},
            ${clampText(p.title, 200)},
            ${clampText(p.mediaType, 32) || "movie"},
            ${reason},
            ${JSON.stringify(addonsTried)}::jsonb,
            ${clampInt(p.sourcesCount, 0, 500) ?? 0},
            ${ev.occurredAt}
          )
        `;
        accepted += 1;
        continue;
      }

      if (ev.eventType === "source_health") {
        const rawKind = clampText(p.kind, 32).toLowerCase();
        const kind = (ALLOWED_SOURCE_HEALTH_KINDS as readonly string[]).includes(rawKind)
          ? rawKind
          : "addon_stream";
        const targetHost = extractSafeHost(p.targetHost, {
          isUserCustom: Boolean(p.isUserCustomHost),
        });
        if (!targetHost) continue;

        await sql`
          INSERT INTO source_health_events (
            device_id, kind, target_host, ok, status_code, latency_ms, error_kind, items_count, occurred_at
          )
          VALUES (
            ${deviceId},
            ${kind},
            ${targetHost},
            ${Boolean(p.ok)},
            ${clampInt(p.statusCode, 0, 999)},
            ${clampInt(p.latencyMs, 0, 180_000)},
            ${clampText(p.errorKind, 80) || null},
            ${clampInt(p.itemsCount, 0, 100_000)},
            ${ev.occurredAt}
          )
        `;
        accepted += 1;
        continue;
      }

      if (ev.eventType === "search_audit") {
        const queryNormalized = clampText(p.queryNormalized, 120).toLowerCase();
        const asrError = clampText(p.asrError, 64) || null;
        if (!queryNormalized && !asrError) continue;
        const rawMode = clampText(p.inputMode, 24).toLowerCase();
        const inputMode =
          rawMode === "voice_system" || rawMode === "voice_inline" ? rawMode : "text";

        await sql`
          INSERT INTO search_audit_events (
            device_id, query_normalized, input_mode, results_count, verified_count,
            latency_ms, clicked_kind, abandoned, asr_error, occurred_at
          )
          VALUES (
            ${deviceId},
            ${queryNormalized},
            ${inputMode},
            ${clampInt(p.resultsCount, 0, 10_000) ?? 0},
            ${clampInt(p.verifiedCount, 0, 10_000) ?? 0},
            ${clampInt(p.latencyMs, 0, 60_000)},
            ${clampText(p.clickedKind, 32) || null},
            ${Boolean(p.abandoned)},
            ${asrError},
            ${ev.occurredAt}
          )
        `;
        accepted += 1;
        continue;
      }

      // Generic technical/product events (cold_start, memory_trim, catalog_refresh, trailer_health, funnel_*, clock_rollback, sync_error, weather_error, sqlite_error)
      await sql`
        INSERT INTO tv_telemetry_events (
          device_id, app_version, device_name, event_type, payload_json, occurred_at
        )
        VALUES (
          ${deviceId},
          ${batch.appVersion},
          ${deviceName},
          ${ev.eventType},
          ${JSON.stringify(p)}::jsonb,
          ${ev.occurredAt}
        )
      `;
      accepted += 1;
    }

    return NextResponse.json({
      ok: true,
      accepted,
      serverTimeMs: Date.now(),
    });
  } catch (err) {
    console.error("[tv/telemetry POST]", err);
    return NextResponse.json({ error: "Erro ao processar telemetria." }, { status: 500 });
  }
}
