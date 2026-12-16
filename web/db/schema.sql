-- Schema oficial do banco Neon Postgres do WiHub
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE IF NOT EXISTS users (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  email TEXT NOT NULL UNIQUE,
  name TEXT NOT NULL DEFAULT '',
  password_hash TEXT,
  google_sub TEXT UNIQUE,
  is_exempt BOOLEAN NOT NULL DEFAULT FALSE,
  trial_used BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS auth_otp_codes (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  email TEXT NOT NULL,
  code_hash TEXT NOT NULL,
  attempts INT NOT NULL DEFAULT 0,
  expires_at TIMESTAMPTZ NOT NULL,
  consumed_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_auth_otp_email_created ON auth_otp_codes(email, created_at DESC);

CREATE TABLE IF NOT EXISTS web_sessions (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  expires_at TIMESTAMPTZ NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_web_sessions_user ON web_sessions(user_id);

CREATE TABLE IF NOT EXISTS devices (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  device_hash TEXT NOT NULL,
  device_name TEXT NOT NULL DEFAULT 'Android TV',
  app_version TEXT NOT NULL DEFAULT '',
  token_hash TEXT NOT NULL UNIQUE,
  revoked_at TIMESTAMPTZ,
  last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_devices_user_active ON devices(user_id) WHERE revoked_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_devices_hash ON devices(device_hash);

CREATE TABLE IF NOT EXISTS trial_device_claims (
  device_hash TEXT PRIMARY KEY,
  first_user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  claimed_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS device_pairings (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  device_code TEXT NOT NULL UNIQUE,
  user_code TEXT NOT NULL UNIQUE,
  device_hash TEXT NOT NULL,
  device_name TEXT NOT NULL DEFAULT 'Android TV',
  app_version TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'PENDING',
  approved_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
  issued_device_id UUID REFERENCES devices(id) ON DELETE SET NULL,
  issued_device_token TEXT,
  initial_config_json JSONB,
  trial_granted BOOLEAN,
  trial_denial_reason TEXT,
  expires_at TIMESTAMPTZ NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_device_pairings_expires ON device_pairings(expires_at);
ALTER TABLE device_pairings ADD COLUMN IF NOT EXISTS trial_granted BOOLEAN;
ALTER TABLE device_pairings ADD COLUMN IF NOT EXISTS trial_denial_reason TEXT;

CREATE TABLE IF NOT EXISTS subscriptions (
  user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  trial_ends_at TIMESTAMPTZ,
  paid_until TIMESTAMPTZ,
  mp_preapproval_id TEXT,
  mp_preapproval_amount_cents INT,
  auto_renew_enabled BOOLEAN NOT NULL DEFAULT FALSE,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS payments (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  provider TEXT NOT NULL DEFAULT 'mercadopago',
  provider_payment_id TEXT UNIQUE,
  method TEXT NOT NULL,
  amount_cents INT NOT NULL CHECK (amount_cents >= 100),
  status TEXT NOT NULL,
  days_granted INT NOT NULL DEFAULT 30,
  granted_at TIMESTAMPTZ,
  raw_metadata JSONB,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_payments_user_created ON payments(user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS monthly_usage_snapshots (
  user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  titles_watched_30d INT NOT NULL DEFAULT 0,
  minutes_watched_30d INT NOT NULL DEFAULT 0,
  live_sessions_30d INT NOT NULL DEFAULT 0,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS support_handoff_tokens (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  expires_at TIMESTAMPTZ NOT NULL,
  consumed_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS user_tv_preferences (
  user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  config_json JSONB NOT NULL DEFAULT '{}'::jsonb,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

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
);
CREATE INDEX IF NOT EXISTS idx_user_watch_progress_sync
  ON user_watch_progress(user_id, updated_at_ms DESC);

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
);
CREATE INDEX IF NOT EXISTS idx_user_library_items_sync
  ON user_library_items(user_id, updated_at_ms DESC);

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
);
CREATE INDEX IF NOT EXISTS idx_device_wallpapers_user ON device_wallpapers(user_id);
