import { ensureAuditAndTelemetrySchema, getSql } from "./db";
import { recordAdminAuditLog } from "./adminAuth";
import { extractSafeHost } from "./telemetrySanitizer";

export interface RemoteRulesConfig {
  version: number;
  demotedStreamHosts: string[];
  blockedStreamHosts: string[];
  deadIptvHosts: string[];
  notes: string;
  updatedAt: string | null;
}

const DEFAULT_DEAD_IPTV_HOSTS = ["otteravision.com"];
const MAX_HOSTS_PER_LIST = 100;

export function normalizeHostList(raw: unknown): string[] {
  const items = Array.isArray(raw)
    ? raw
    : typeof raw === "string"
    ? raw.split(/[\r\n,;]+/)
    : [];

  const out: string[] = [];
  const seen = new Set<string>();
  for (const item of items) {
    const host = extractSafeHost(item);
    if (!host || host === "custom_host") continue;
    if (seen.has(host)) continue;
    seen.add(host);
    out.push(host);
    if (out.length >= MAX_HOSTS_PER_LIST) break;
  }
  return out;
}

export async function getRemoteRules(): Promise<RemoteRulesConfig> {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);

  const rows = await sql`
    SELECT version, demoted_stream_hosts, blocked_stream_hosts, dead_iptv_hosts, notes, updated_at
    FROM remote_rules_config
    WHERE id = 1
    LIMIT 1
  `;
  if (rows.length === 0) {
    return {
      version: 1,
      demotedStreamHosts: [],
      blockedStreamHosts: [],
      deadIptvHosts: [...DEFAULT_DEAD_IPTV_HOSTS],
      notes: "",
      updatedAt: null,
    };
  }
  const r = rows[0];
  return {
    version: Number(r.version ?? 1),
    demotedStreamHosts: normalizeHostList(r.demoted_stream_hosts),
    blockedStreamHosts: normalizeHostList(r.blocked_stream_hosts),
    deadIptvHosts: normalizeHostList(r.dead_iptv_hosts),
    notes: String(r.notes ?? ""),
    updatedAt: r.updated_at ? new Date(r.updated_at as string).toISOString() : null,
  };
}

export async function updateRemoteRules(
  adminUserId: string,
  input: {
    demotedStreamHosts?: unknown;
    blockedStreamHosts?: unknown;
    deadIptvHosts?: unknown;
    notes?: string;
  }
): Promise<RemoteRulesConfig> {
  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);
  const current = await getRemoteRules();

  const demoted =
    input.demotedStreamHosts !== undefined
      ? normalizeHostList(input.demotedStreamHosts)
      : current.demotedStreamHosts;
  const blocked =
    input.blockedStreamHosts !== undefined
      ? normalizeHostList(input.blockedStreamHosts)
      : current.blockedStreamHosts;
  const deadIptv =
    input.deadIptvHosts !== undefined
      ? normalizeHostList(input.deadIptvHosts)
      : current.deadIptvHosts;
  const notes =
    typeof input.notes === "string" ? input.notes.trim().slice(0, 500) : current.notes;

  const updated = await sql`
    INSERT INTO remote_rules_config (
      id, version, demoted_stream_hosts, blocked_stream_hosts, dead_iptv_hosts, notes, updated_by, updated_at
    )
    VALUES (
      1,
      2,
      ${JSON.stringify(demoted)}::jsonb,
      ${JSON.stringify(blocked)}::jsonb,
      ${JSON.stringify(deadIptv)}::jsonb,
      ${notes},
      ${adminUserId},
      NOW()
    )
    ON CONFLICT (id) DO UPDATE
    SET version = remote_rules_config.version + 1,
        demoted_stream_hosts = EXCLUDED.demoted_stream_hosts,
        blocked_stream_hosts = EXCLUDED.blocked_stream_hosts,
        dead_iptv_hosts = EXCLUDED.dead_iptv_hosts,
        notes = EXCLUDED.notes,
        updated_by = EXCLUDED.updated_by,
        updated_at = NOW()
    RETURNING version, demoted_stream_hosts, blocked_stream_hosts, dead_iptv_hosts, notes, updated_at
  `;

  const row = updated[0];
  const next: RemoteRulesConfig = {
    version: Number(row.version ?? current.version + 1),
    demotedStreamHosts: normalizeHostList(row.demoted_stream_hosts),
    blockedStreamHosts: normalizeHostList(row.blocked_stream_hosts),
    deadIptvHosts: normalizeHostList(row.dead_iptv_hosts),
    notes: String(row.notes ?? ""),
    updatedAt: row.updated_at ? new Date(row.updated_at as string).toISOString() : new Date().toISOString(),
  };

  await recordAdminAuditLog({
    adminUserId,
    action: "remote_rules_updated",
    targetType: "remote_rules_config",
    targetId: "1",
    details: {
      version: next.version,
      demotedCount: next.demotedStreamHosts.length,
      blockedCount: next.blockedStreamHosts.length,
      deadIptvCount: next.deadIptvHosts.length,
    },
  });

  return next;
}
