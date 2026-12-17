import fs from "fs";
import path from "path";
import zlib from "zlib";
import { beforeEach, describe, expect, it } from "vitest";
import { isAdminEmail, parseAdminEmails } from "@/lib/adminAuth";
import { RETENTION_POLICY, verifyCronSecret } from "@/lib/auditRetention";
import { normalizeHostList } from "@/lib/remoteRules";
import {
  checkDeviceTelemetryRateLimit,
  computeCrashFingerprint,
  extractSafeHost,
  filterR8MappingText,
  MAX_EVENTS_PER_BATCH,
  MAX_STACKTRACE_CHARS,
  normalizeSubtitleMode,
  resetTelemetryRateLimitForTests,
  retraceStacktrace,
  sanitizeTelemetryBatch,
} from "@/lib/telemetrySanitizer";

describe("Telemetry Sanitizer & Strict Privacy Isolation", () => {
  beforeEach(() => {
    resetTelemetryRateLimitForTests();
  });

  it("extracts only public hostnames and strips credentials, paths, query strings and LAN IPs", () => {
    expect(
      extractSafeHost("https://user:secretpass@fenixflix.fenixhub.online:8443/stream/movie/tt123.json?token=abc")
    ).toBe("fenixflix.fenixhub.online");
    expect(extractSafeHost("badger")).toBe("badger");
    expect(extractSafeHost("http://192.168.1.50:8080/live/user/pass/123.ts")).toBe("custom_host");
    expect(extractSafeHost("http://10.0.0.5/playlist.m3u")).toBe("custom_host");
    expect(extractSafeHost("http://localhost:3000/test")).toBe("custom_host");
    expect(extractSafeHost("https://minha-lista-privada.tv/get.php?u=1&p=2", { isUserCustom: true })).toBe(
      "custom_host"
    );
    expect(extractSafeHost("custom_host")).toBe("custom_host");
    expect(extractSafeHost("")).toBe("");
  });

  it("normalizes subtitleMode strictly to none | embedded | external", () => {
    expect(normalizeSubtitleMode("embedded")).toBe("embedded");
    expect(normalizeSubtitleMode("EXTERNAL")).toBe("external");
    expect(normalizeSubtitleMode("none")).toBe("none");
    expect(normalizeSubtitleMode("invalid")).toBe("none");
    expect(normalizeSubtitleMode(null)).toBe("none");
  });

  it("enforces batch cap, strips PII keys, sanitizes nested URLs, and truncates huge stacktraces", () => {
    const rawEvents = Array.from({ length: MAX_EVENTS_PER_BATCH + 15 }, (_, i) => ({
      eventType: i === 0 ? "crash_report" : "playback_session",
      occurredAtMs: Date.UTC(2026, 11, 16, 20, 0, 0),
      payload:
        i === 0
          ? {
              kind: "crash",
              exceptionClass: "java.lang.IllegalStateException",
              email: "should-be-stripped@example.com",
              token: "secret-token",
              stacktrace: "x".repeat(MAX_STACKTRACE_CHARS + 5000),
            }
          : {
              mode: "vod",
              sourceHost: "https://user:pass@cdn.mirror.org/movie.mp4?sig=999",
              ttffMs: 2400,
              sourceResolveMs: 650,
              probeMs: 320,
              playerBufferMs: 1430,
              subtitleMode: "external",
              email: "leak@example.com",
            },
    }));

    const batch = sanitizeTelemetryBatch(
      {
        appVersion: "1.19.0",
        versionCode: 33,
        deviceName: "TCL Android TV",
        hardwareCaps: {
          deviceRamMb: 1024,
          isLowRam: true,
          androidApi: 29,
          supports4k: false,
          diagnosticsEnabled: true,
        },
        events: rawEvents,
      },
      Date.UTC(2026, 11, 16, 20, 1, 0)
    );

    expect(batch.events).toHaveLength(MAX_EVENTS_PER_BATCH);
    expect(batch.hardwareCaps?.isLowRam).toBe(true);
    expect(batch.hardwareCaps?.deviceRamMb).toBe(1024);

    // Crash stacktrace truncated & PII stripped
    const crash = batch.events[0];
    expect((crash.payload.stacktrace as string).length).toBe(MAX_STACKTRACE_CHARS);
    expect(crash.payload.email).toBeUndefined();
    expect(crash.payload.token).toBeUndefined();

    // Playback event sanitized URL & kept TTFF breakdown
    const play = batch.events[1];
    expect(play.payload.sourceHost).toBe("cdn.mirror.org");
    expect(play.payload.sourceResolveMs).toBe(650);
    expect(play.payload.probeMs).toBe(320);
    expect(play.payload.playerBufferMs).toBe(1430);
    expect(play.payload.subtitleMode).toBe("external");
    expect(play.payload.email).toBeUndefined();
  });

  it("enforces per-device telemetry rate limits and resets after the 5-minute window", () => {
    const t0 = 1_700_000_000_000;

    // 15 small requests allowed for dev-a
    for (let i = 0; i < 15; i++) {
      const res = checkDeviceTelemetryRateLimit("dev-a", 5, t0 + i * 1000);
      expect(res.allowed).toBe(true);
    }
    // 16th request inside same 5 min window rejected
    const blocked = checkDeviceTelemetryRateLimit("dev-a", 5, t0 + 20_000);
    expect(blocked.allowed).toBe(false);
    expect(blocked.reason).toBe("requests_limit");
    expect(blocked.retryAfterSec).toBeGreaterThan(0);

    // Another device is unaffected
    expect(checkDeviceTelemetryRateLimit("dev-b", 5, t0 + 20_000).allowed).toBe(true);

    // Events volume cap triggers for bursty device
    expect(checkDeviceTelemetryRateLimit("dev-burst", 280, t0).allowed).toBe(true);
    const eventBlocked = checkDeviceTelemetryRateLimit("dev-burst", 40, t0 + 1000);
    expect(eventBlocked.allowed).toBe(false);
    expect(eventBlocked.reason).toBe("events_limit");

    // After 5 min window expires, dev-a is allowed again
    expect(checkDeviceTelemetryRateLimit("dev-a", 5, t0 + 5 * 60 * 1000 + 1000).allowed).toBe(true);
  });
});

describe("Crash Fingerprinting, R8 Mapping Filter (gzip-safe) & Pure-TS Retrace", () => {
  const sampleMapping = [
    "# compiler: R8",
    "com.unrelated.sdk.NoiseClass -> z.a:",
    "    1:5:void unused() -> a",
    "com.wihub.tv.player.PlayerActivity -> a.b.c:",
    "    10:25:void tryNextVodSource(java.lang.String):1660:1675 -> k",
    "    30:40:void onPlayerError(androidx.media3.common.PlaybackException):1040:1050 -> m",
    "androidx.media3.exoplayer.ExoPlayerImpl -> b.c.d:",
    "    5:12:void handlePlaybackError():410:417 -> x",
  ].join("\n");

  it("filters R8 mapping.txt down to com.wihub.* and critical deps and survives gzip roundtrip", () => {
    const gzipped = zlib.gzipSync(Buffer.from(sampleMapping, "utf8"));
    const unpacked = zlib.gunzipSync(gzipped).toString("utf8");
    const filtered = filterR8MappingText(unpacked);

    expect(filtered.totalClasses).toBe(3);
    expect(filtered.keptClasses).toBe(2);
    expect(filtered.filteredText).toContain("com.wihub.tv.player.PlayerActivity -> a.b.c:");
    expect(filtered.filteredText).toContain("androidx.media3.exoplayer.ExoPlayerImpl -> b.c.d:");
    expect(filtered.filteredText).not.toContain("com.unrelated.sdk.NoiseClass");
  });

  it("retraces obfuscated stacktraces back to original classes, methods and line numbers", () => {
    const obfuscated = [
      "java.lang.IllegalStateException: Boom",
      "\tat a.b.c.k(SourceFile:15)",
      "\tat a.b.c.m(SourceFile:32)",
      "\tat b.c.d.x(SourceFile:8)",
      "\tat android.os.Handler.dispatchMessage(Handler.java:106)",
    ].join("\n");

    const { filteredText } = filterR8MappingText(sampleMapping);
    const retraced = retraceStacktrace(obfuscated, filteredText);

    expect(retraced).toContain("at com.wihub.tv.player.PlayerActivity.tryNextVodSource(PlayerActivity.kt:1665)");
    expect(retraced).toContain("at com.wihub.tv.player.PlayerActivity.onPlayerError(PlayerActivity.kt:1042)");
    expect(retraced).toContain("at androidx.media3.exoplayer.ExoPlayerImpl.handlePlaybackError(ExoPlayerImpl.kt:413)");
    expect(retraced).toContain("at android.os.Handler.dispatchMessage(Handler.java:106)");
  });

  it("produces deterministic crash fingerprints grouped by app frames", () => {
    const fp1 = computeCrashFingerprint({
      kind: "crash",
      exceptionClass: "java.lang.NullPointerException",
      stacktrace: "at com.wihub.tv.player.PlayerActivity.play(PlayerActivity.kt:120)\nat android.os.Looper.loop(Looper.java:1)",
    });
    const fp2 = computeCrashFingerprint({
      kind: "crash",
      exceptionClass: "java.lang.NullPointerException",
      stacktrace: "at com.wihub.tv.player.PlayerActivity.play(PlayerActivity.kt:120)\nat android.os.Looper.loop(Looper.java:2)",
    });
    const fpOther = computeCrashFingerprint({
      kind: "anr",
      exceptionClass: "ANR",
      stacktrace: "at com.wihub.tv.MainActivity.onResume(MainActivity.kt:480)",
    });

    expect(fp1).toBe(fp2);
    expect(fp1).not.toBe(fpOther);
    expect(fp1).toHaveLength(32);
  });
});

describe("Admin RBAC, Remote Rules Normalization & Zero-PII Guarantee", () => {
  it("parses WIHUB_ADMIN_EMAILS case-insensitively across comma/semicolon delimiters", () => {
    const env = "Admin@WiHub.app, ops@wihub.app ; admin@wihub.app";
    expect(parseAdminEmails(env)).toEqual(["admin@wihub.app", "ops@wihub.app"]);
    expect(isAdminEmail("  ADMIN@WIHUB.APP ", env)).toBe(true);
    expect(isAdminEmail("user@example.com", env)).toBe(false);
  });

  it("normalizes remoteRules host lists, deduplicating and stripping URLs or private hosts", () => {
    const hosts = normalizeHostList([
      "https://Badger.Example.COM/path?token=123",
      "badger.example.com",
      "otteravision.com",
      "http://192.168.0.10/live",
      "custom_host",
      "crown",
    ]);
    expect(hosts).toEqual(["badger.example.com", "otteravision.com", "crown"]);
  });

  it("guarantees technical adminMetrics queries (including live-feed, fleet and ops) never join users or use heavy COUNT(*) in ops", () => {
    const rawSource = fs.readFileSync(path.resolve(__dirname, "../lib/adminMetrics.ts"), "utf8");
    const codeOnly = rawSource
      .replace(/\/\*[\s\S]*?\*\//g, "")
      .replace(/\/\/.*$/gm, "");
    expect(codeOnly).not.toMatch(/\bemail\b/i);
    // Ensure technical tabs (sources, player, stability, live-feed, ops) never reference the users table at all
    const techStart = codeOnly.indexOf("export async function getAdminSourcesMetrics");
    const techEnd = codeOnly.indexOf("export async function getAdminBusinessMetrics");
    const techSection = codeOnly.slice(techStart, techEnd);
    expect(techSection.length).toBeGreaterThan(500);
    expect(techSection).toContain("export async function getAdminLiveFeed");
    expect(techSection).toContain("export async function getAdminOpsMetrics");
    expect(techSection).not.toMatch(/\bFROM\s+users\b|\bJOIN\s+users\b/i);

    // Ensure getAdminOpsMetrics relies on pg_stat_user_tables / pg_total_relation_size (zero COUNT(*))
    const opsStart = codeOnly.indexOf("export async function getAdminOpsMetrics");
    const opsSection = codeOnly.slice(opsStart, techEnd);
    expect(opsSection).toContain("pg_stat_user_tables");
    expect(opsSection).toContain("pg_total_relation_size");
    expect(opsSection).not.toMatch(/COUNT\s*\(\s*\*\s*\)/i);
  });
});

describe("Audit Retention, Daily Rollups & Vercel Cron Auth (Stage 4)", () => {
  it("verifies CRON_SECRET using constant-time Bearer token matching", () => {
    const secret = "super-secret-cron-token-2026";
    expect(verifyCronSecret(`Bearer ${secret}`, secret)).toBe(true);
    expect(verifyCronSecret(`bearer ${secret}`, secret)).toBe(true);
    expect(verifyCronSecret(`Bearer ${secret}   `, secret)).toBe(true);

    // Reject wrong token (same length and different length), missing Bearer, empty/short secret
    expect(verifyCronSecret("Bearer super-secret-cron-token-2025", secret)).toBe(false);
    expect(verifyCronSecret("Bearer short", secret)).toBe(false);
    expect(verifyCronSecret(secret, secret)).toBe(false);
    expect(verifyCronSecret(null, secret)).toBe(false);
    expect(verifyCronSecret(`Bearer ${secret}`, "")).toBe(false);
    expect(verifyCronSecret("Bearer short7", "short7")).toBe(false);
  });

  it("enforces 60d raw / 90d crash / 24h expired tokens / permanent business retention policy and runs rollups BEFORE deletes", () => {
    expect(RETENTION_POLICY.rawTelemetryDays).toBe(60);
    expect(RETENTION_POLICY.crashReportsDays).toBe(90);
    expect(RETENTION_POLICY.expiredTokensHours).toBe(24);
    expect(RETENTION_POLICY.permanentTables).toEqual([
      "daily_audit_rollups",
      "subscription_events",
      "admin_audit_logs",
    ]);

    const source = fs
      .readFileSync(path.resolve(__dirname, "../lib/auditRetention.ts"), "utf8")
      .replace(/\/\*[\s\S]*?\*\//g, "")
      .replace(/\/\/.*$/gm, "");

    const lastInsertIdx = source.lastIndexOf("INSERT INTO daily_audit_rollups");
    const firstDeleteIdx = source.indexOf("DELETE FROM");
    expect(lastInsertIdx).toBeGreaterThan(0);
    expect(firstDeleteIdx).toBeGreaterThan(lastInsertIdx);
    expect(source).toContain("ON CONFLICT (day, metric_group, metric_key)");

    // Permanent tables must NEVER be deleted
    for (const perm of RETENTION_POLICY.permanentTables) {
      expect(source).not.toMatch(new RegExp(`DELETE\\s+FROM\\s+${perm}\\b`, "i"));
    }

    // Raw 60d + crash 90d tables must all be cleaned
    for (const table of [
      "tv_telemetry_events",
      "playback_sessions",
      "missing_source_events",
      "source_health_events",
      "search_audit_events",
      "webhook_events",
      "operational_events",
      "device_pairings",
      "support_handoff_tokens",
      "tv_crash_reports",
    ]) {
      expect(source).toMatch(new RegExp(`DELETE\\s+FROM\\s+${table}\\b`, "i"));
    }
  });

  it("configures daily Vercel Cron for /api/admin/maintenance in web/vercel.json", () => {
    const raw = fs.readFileSync(path.resolve(__dirname, "../vercel.json"), "utf8");
    const parsed = JSON.parse(raw) as { crons?: Array<{ path: string; schedule: string }> };
    expect(Array.isArray(parsed.crons)).toBe(true);
    const job = parsed.crons?.find((c) => c.path === "/api/admin/maintenance");
    expect(job).toBeDefined();
    expect(job?.schedule).toMatch(/^\S+\s+\S+\s+\S+\s+\S+\s+\S+$/);
  });
});
