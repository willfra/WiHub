import { neon, type NeonQueryFunction } from "@neondatabase/serverless";

let cachedSql: NeonQueryFunction<false, false> | null = null;
let onboardingSchemaReady: Promise<void> | null = null;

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

export function getAppBaseUrl(): string {
  const explicit = process.env.NEXT_PUBLIC_APP_URL?.trim();
  if (explicit) return explicit.replace(/\/+$/, "");
  const vercelProd = process.env.VERCEL_PROJECT_PRODUCTION_URL?.trim();
  if (vercelProd) return `https://${vercelProd.replace(/^https?:\/\//, "").replace(/\/+$/, "")}`;
  const vercelUrl = process.env.VERCEL_URL?.trim();
  if (vercelUrl) return `https://${vercelUrl.replace(/^https?:\/\//, "").replace(/\/+$/, "")}`;
  return "http://localhost:3000";
}
