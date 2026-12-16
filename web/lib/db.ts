import { neon, type NeonQueryFunction } from "@neondatabase/serverless";

let cachedSql: NeonQueryFunction<false, false> | null = null;
let onboardingSchemaReady: Promise<void> | null = null;
let cloudSyncSchemaReady: Promise<void> | null = null;

export function getSql(): NeonQueryFunction<false, false> {
  if (!cachedSql) {
    const url = process.env.DATABASE_URL;
    if (!url) {
      throw new Error("DATABASE_URL não configurada.");
    }
    cachedSql = neon(url);
  }
  return cachedSql;
}

/**
 * Ensures idempotent onboarding tables/columns exist on databases created before
 * the cloud-preferences migration. Runs at most once per server process.
 */
export async function ensureOnboardingSchema(
  sql: NeonQueryFunction<false, false> = getSql()
): Promise<void> {
  if (!onboardingSchemaReady) {
    onboardingSchemaReady = (async () => {
      await sql`
        CREATE TABLE IF NOT EXISTS user_tv_preferences (
          user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
          config_json JSONB NOT NULL DEFAULT '{}'::jsonb,
          updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
        )
      `;
      await sql`ALTER TABLE device_pairings ADD COLUMN IF NOT EXISTS trial_granted BOOLEAN`;
      await sql`ALTER TABLE device_pairings ADD COLUMN IF NOT EXISTS trial_denial_reason TEXT`;
    })().catch((err) => {
      onboardingSchemaReady = null;
      throw err;
    });
  }
  return onboardingSchemaReady;
}

/**
 * Ensures idempotent cloud-sync tables (watch progress, library items, and ephemeral
 * per-device wallpaper transfers) exist on the Neon Postgres database.
 */
export async function ensureCloudSyncSchema(
  sql: NeonQueryFunction<false, false> = getSql()
): Promise<void> {
  await ensureOnboardingSchema(sql);
  if (!cloudSyncSchemaReady) {
    cloudSyncSchemaReady = (async () => {
      await sql`
        CREATE TABLE IF NOT EXISTS user_watch_progress (
          user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
          content_id TEXT NOT NULL,
          media_type TEXT NOT NULL,
          title TEXT NOT NULL DEFAULT '',
          subtitle TEXT NOT NULL DEFAULT '',
          backdrop_url TEXT NOT NULL DEFAULT '',
          stream_url TEXT NOT NULL DEFAULT '',
          position_ms BIGINT NOT NULL DEFAULT 0,
          duration_ms BIGINT NOT NULL DEFAULT 0,
          logo_url TEXT NOT NULL DEFAULT '',
          stream_label TEXT NOT NULL DEFAULT '',
          completed BOOLEAN NOT NULL DEFAULT FALSE,
          hidden_from_continue BOOLEAN NOT NULL DEFAULT FALSE,
          source_manifest_url TEXT NOT NULL DEFAULT '',
          updated_at_ms BIGINT NOT NULL,
          deleted_at_ms BIGINT NOT NULL DEFAULT 0,
          PRIMARY KEY (user_id, content_id)
        )
      `;
      await sql`
        CREATE INDEX IF NOT EXISTS idx_user_watch_progress_sync
          ON user_watch_progress(user_id, updated_at_ms DESC)
      `;
      await sql`
        CREATE TABLE IF NOT EXISTS user_library_items (
          user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
          list_type TEXT NOT NULL,
          content_id TEXT NOT NULL,
          media_type TEXT NOT NULL,
          name TEXT NOT NULL DEFAULT '',
          poster_url TEXT NOT NULL DEFAULT '',
          background_url TEXT NOT NULL DEFAULT '',
          release_info TEXT NOT NULL DEFAULT '',
          imdb_rating TEXT NOT NULL DEFAULT '',
          description TEXT NOT NULL DEFAULT '',
          logo_url TEXT NOT NULL DEFAULT '',
          source_manifest_url TEXT NOT NULL DEFAULT '',
          released_at TEXT NOT NULL DEFAULT '',
          saved_as_upcoming BOOLEAN NOT NULL DEFAULT FALSE,
          added_at_ms BIGINT NOT NULL DEFAULT 0,
          updated_at_ms BIGINT NOT NULL,
          deleted_at_ms BIGINT NOT NULL DEFAULT 0,
          PRIMARY KEY (user_id, list_type, content_id)
        )
      `;
      await sql`
        CREATE INDEX IF NOT EXISTS idx_user_library_items_sync
          ON user_library_items(user_id, updated_at_ms DESC)
      `;
      await sql`
        CREATE TABLE IF NOT EXISTS device_wallpapers (
          device_id UUID PRIMARY KEY REFERENCES devices(id) ON DELETE CASCADE,
          user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
          wallpaper_mode TEXT NOT NULL DEFAULT 'inherit',
          wallpaper_id TEXT NOT NULL DEFAULT 'auto',
          pending_transfer_id UUID,
          pending_image_bytes BYTEA,
          pending_image_mime TEXT,
          pending_expires_at TIMESTAMPTZ,
          delivered_at TIMESTAMPTZ,
          updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
        )
      `;
      await sql`
        CREATE INDEX IF NOT EXISTS idx_device_wallpapers_user
          ON device_wallpapers(user_id)
      `;
    })().catch((err) => {
      cloudSyncSchemaReady = null;
      throw err;
    });
  }
  return cloudSyncSchemaReady;
}

export function getAppBaseUrl(): string {
  const explicit = process.env.NEXT_PUBLIC_APP_URL?.trim();
  if (explicit) return explicit.replace(/\/+$/, "");
  const vercelProd = process.env.VERCEL_PROJECT_PRODUCTION_URL?.trim();
  if (vercelProd) return `https://${vercelProd.replace(/^https?:\/\//, "").replace(/\/+$/, "")}`;
  const vercelUrl = process.env.VERCEL_URL?.trim();
  if (vercelUrl) return `https://${vercelUrl.replace(/^https?:\/\//, "").replace(/\/+$/, "")}`;
  return "http://localhost:3000";
}
