import { ensureAuditAndTelemetrySchema, getSql } from "./db";
import { buildEconomyReport } from "./economy";

export type OperationalCategory =
  | "auth_otp_resend"
  | "auth_google_oauth"
  | "payment_api"
  | "tv_telemetry_rate_limit";

export type SubscriptionEventType =
  | "trial_started"
  | "trial_denied"
  | "payment_granted"
  | "recurring_started"
  | "recurring_renewed"
  | "recurring_cancelled";

/**
 * Records backend operational health events (Pilar 7) without ever blocking
 * or breaking the main user request flow, and without storing PII.
 */
export async function recordOperationalEvent(params: {
  category: OperationalCategory;
  severity?: "warn" | "error";
  code: string;
  message?: string;
  metadata?: Record<string, unknown>;
}): Promise<void> {
  try {
    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);
    await sql`
      INSERT INTO operational_events (category, severity, code, message, metadata_json)
      VALUES (
        ${params.category},
        ${params.severity ?? "error"},
        ${params.code.slice(0, 80)},
        ${(params.message ?? "").slice(0, 500)},
        ${JSON.stringify(params.metadata ?? {})}::jsonb
      )
    `;
  } catch (err) {
    console.error("[audit/operational_event]", err);
  }
}

export async function recordSubscriptionEvent(params: {
  userId?: string | null;
  eventType: SubscriptionEventType;
  method?: string | null;
  amountCents?: number | null;
  economyBand?: string | null;
  metadata?: Record<string, unknown>;
}): Promise<void> {
  try {
    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);
    await sql`
      INSERT INTO subscription_events (user_id, event_type, method, amount_cents, economy_band, metadata_json)
      VALUES (
        ${params.userId ?? null},
        ${params.eventType},
        ${params.method ?? null},
        ${typeof params.amountCents === "number" ? Math.round(params.amountCents) : null},
        ${params.economyBand ? params.economyBand.slice(0, 48) : null},
        ${JSON.stringify(params.metadata ?? {})}::jsonb
      )
    `;
  } catch (err) {
    console.error("[audit/subscription_event]", err);
  }
}

export async function recordWebhookEvent(params: {
  provider?: string;
  eventType?: string;
  externalId?: string;
  signatureValid: boolean;
  httpStatus: number;
  outcome: string;
  errorMessage?: string | null;
  payload?: unknown;
}): Promise<void> {
  try {
    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);
    await sql`
      INSERT INTO webhook_events (
        provider, event_type, external_id, signature_valid, http_status, outcome, error_message, payload_json
      )
      VALUES (
        ${(params.provider ?? "mercadopago").slice(0, 40)},
        ${(params.eventType ?? "").slice(0, 60)},
        ${(params.externalId ?? "").slice(0, 120)},
        ${params.signatureValid},
        ${params.httpStatus},
        ${params.outcome.slice(0, 60)},
        ${params.errorMessage ? params.errorMessage.slice(0, 500) : null},
        ${params.payload !== undefined ? JSON.stringify(params.payload) : null}::jsonb
      )
    `;
  } catch (err) {
    console.error("[audit/webhook_event]", err);
  }
}

/**
 * Computes the current economy anchor band shown to a user based on their 30d snapshot,
 * e.g. "R$ 190-280", for pay-what-you-want elasticity analysis.
 */
export async function resolveUserEconomyBand(userId: string): Promise<{
  economyBand: string;
  titlesWatched30d: number;
  minutesWatched30d: number;
  liveSessions30d: number;
}> {
  try {
    const sql = getSql();
    const rows = await sql`
      SELECT titles_watched_30d, minutes_watched_30d, live_sessions_30d
      FROM monthly_usage_snapshots
      WHERE user_id = ${userId}
      LIMIT 1
    `;
    const titlesWatched30d = Number(rows[0]?.titles_watched_30d ?? 0);
    const minutesWatched30d = Number(rows[0]?.minutes_watched_30d ?? 0);
    const liveSessions30d = Number(rows[0]?.live_sessions_30d ?? 0);
    const report = buildEconomyReport({ titlesWatched30d, minutesWatched30d, liveSessions30d });
    return {
      economyBand: `R$ ${report.estimatedMarketMinBrl}-${report.estimatedMarketMaxBrl}`,
      titlesWatched30d,
      minutesWatched30d,
      liveSessions30d,
    };
  } catch {
    return {
      economyBand: "R$ 150-240",
      titlesWatched30d: 0,
      minutesWatched30d: 0,
      liveSessions30d: 0,
    };
  }
}
