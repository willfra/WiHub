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

-- ============================================================================
-- Auditoria, Observabilidade, Telemetria First-Party e Painel /admin (Etapa 1)
-- ============================================================================

ALTER TABLE users ADD COLUMN IF NOT EXISTS is_admin BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE devices ADD COLUMN IF NOT EXISTS device_ram_mb INT;
ALTER TABLE devices ADD COLUMN IF NOT EXISTS is_low_ram BOOLEAN;
ALTER TABLE devices ADD COLUMN IF NOT EXISTS android_api INT;
ALTER TABLE devices ADD COLUMN IF NOT EXISTS supports_4k BOOLEAN;
ALTER TABLE devices ADD COLUMN IF NOT EXISTS codec_caps_json JSONB;
ALTER TABLE devices ADD COLUMN IF NOT EXISTS diagnostics_enabled BOOLEAN NOT NULL DEFAULT TRUE;

CREATE TABLE IF NOT EXISTS tv_telemetry_events (
  id BIGSERIAL PRIMARY KEY,
  device_id UUID REFERENCES devices(id) ON DELETE SET NULL,
  app_version TEXT NOT NULL DEFAULT '',
  device_name TEXT NOT NULL DEFAULT '',
  event_type TEXT NOT NULL,
  payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
  occurred_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  received_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_tv_telemetry_type_occurred ON tv_telemetry_events(event_type, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_tv_telemetry_occurred ON tv_telemetry_events(occurred_at DESC);

CREATE TABLE IF NOT EXISTS tv_crash_reports (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  fingerprint TEXT NOT NULL,
  kind TEXT NOT NULL,
  app_version TEXT NOT NULL DEFAULT '',
  version_code INT,
  device_name TEXT NOT NULL DEFAULT '',
  android_api INT,
  is_low_ram BOOLEAN,
  exception_class TEXT NOT NULL DEFAULT '',
  message TEXT NOT NULL DEFAULT '',
  stacktrace TEXT NOT NULL DEFAULT '',
  activity_name TEXT NOT NULL DEFAULT '',
  device_id UUID REFERENCES devices(id) ON DELETE SET NULL,
  occurred_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_tv_crash_fingerprint_occurred ON tv_crash_reports(fingerprint, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_tv_crash_occurred ON tv_crash_reports(occurred_at DESC);

CREATE TABLE IF NOT EXISTS r8_proguard_mappings (
  version_code INT PRIMARY KEY,
  app_version TEXT NOT NULL DEFAULT '',
  mapping_text TEXT NOT NULL,
  filtered BOOLEAN NOT NULL DEFAULT FALSE,
  uploaded_by UUID REFERENCES users(id) ON DELETE SET NULL,
  uploaded_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS playback_sessions (
  id BIGSERIAL PRIMARY KEY,
  device_id UUID REFERENCES devices(id) ON DELETE SET NULL,
  app_version TEXT NOT NULL DEFAULT '',
  device_name TEXT NOT NULL DEFAULT '',
  is_low_ram BOOLEAN,
  mode TEXT NOT NULL,
  content_id TEXT NOT NULL DEFAULT '',
  title TEXT NOT NULL DEFAULT '',
  media_type TEXT NOT NULL DEFAULT '',
  origin_surface TEXT NOT NULL DEFAULT '',
  addon_id TEXT NOT NULL DEFAULT '',
  source_host TEXT NOT NULL DEFAULT '',
  ttff_ms INT,
  source_resolve_ms INT,
  probe_ms INT,
  player_buffer_ms INT,
  subtitle_mode TEXT NOT NULL DEFAULT 'none',
  watched_ms BIGINT NOT NULL DEFAULT 0,
  duration_ms BIGINT NOT NULL DEFAULT 0,
  rebuffer_count INT NOT NULL DEFAULT 0,
  rebuffer_ms INT NOT NULL DEFAULT 0,
  stall_timeout_count INT NOT NULL DEFAULT 0,
  failover_count INT NOT NULL DEFAULT 0,
  abandoned_before_play BOOLEAN NOT NULL DEFAULT FALSE,
  completed BOOLEAN NOT NULL DEFAULT FALSE,
  error_code TEXT,
  decoder_error BOOLEAN NOT NULL DEFAULT FALSE,
  video_resolution TEXT NOT NULL DEFAULT '',
  audio_profile TEXT NOT NULL DEFAULT '',
  occurred_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_playback_sessions_occurred ON playback_sessions(occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_playback_sessions_mode_occurred ON playback_sessions(mode, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_playback_sessions_host ON playback_sessions(source_host, occurred_at DESC);

CREATE TABLE IF NOT EXISTS missing_source_events (
  id BIGSERIAL PRIMARY KEY,
  device_id UUID REFERENCES devices(id) ON DELETE SET NULL,
  app_version TEXT NOT NULL DEFAULT '',
  content_id TEXT NOT NULL,
  title TEXT NOT NULL DEFAULT '',
  media_type TEXT NOT NULL DEFAULT '',
  reason TEXT NOT NULL,
  addons_tried JSONB NOT NULL DEFAULT '[]'::jsonb,
  sources_count INT NOT NULL DEFAULT 0,
  occurred_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_missing_source_occurred ON missing_source_events(occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_missing_source_content ON missing_source_events(content_id, occurred_at DESC);

CREATE TABLE IF NOT EXISTS source_health_events (
  id BIGSERIAL PRIMARY KEY,
  device_id UUID REFERENCES devices(id) ON DELETE SET NULL,
  kind TEXT NOT NULL,
  target_host TEXT NOT NULL,
  ok BOOLEAN NOT NULL,
  status_code INT,
  latency_ms INT,
  error_kind TEXT,
  items_count INT,
  occurred_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_source_health_kind_host ON source_health_events(kind, target_host, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_source_health_occurred ON source_health_events(occurred_at DESC);

CREATE TABLE IF NOT EXISTS search_audit_events (
  id BIGSERIAL PRIMARY KEY,
  device_id UUID REFERENCES devices(id) ON DELETE SET NULL,
  query_normalized TEXT NOT NULL,
  input_mode TEXT NOT NULL DEFAULT 'text',
  results_count INT NOT NULL DEFAULT 0,
  verified_count INT NOT NULL DEFAULT 0,
  latency_ms INT,
  clicked_kind TEXT,
  abandoned BOOLEAN NOT NULL DEFAULT FALSE,
  asr_error TEXT,
  occurred_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_search_audit_occurred ON search_audit_events(occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_search_audit_zero ON search_audit_events(results_count, occurred_at DESC);

CREATE TABLE IF NOT EXISTS remote_rules_config (
  id INT PRIMARY KEY CHECK (id = 1),
  version INT NOT NULL DEFAULT 1,
  demoted_stream_hosts JSONB NOT NULL DEFAULT '[]'::jsonb,
  blocked_stream_hosts JSONB NOT NULL DEFAULT '[]'::jsonb,
  dead_iptv_hosts JSONB NOT NULL DEFAULT '["otteravision.com"]'::jsonb,
  notes TEXT NOT NULL DEFAULT '',
  updated_by UUID REFERENCES users(id) ON DELETE SET NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO remote_rules_config (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

CREATE TABLE IF NOT EXISTS webhook_events (
  id BIGSERIAL PRIMARY KEY,
  provider TEXT NOT NULL DEFAULT 'mercadopago',
  event_type TEXT NOT NULL DEFAULT '',
  external_id TEXT NOT NULL DEFAULT '',
  signature_valid BOOLEAN NOT NULL DEFAULT TRUE,
  http_status INT NOT NULL DEFAULT 200,
  outcome TEXT NOT NULL DEFAULT '',
  error_message TEXT,
  payload_json JSONB,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_webhook_events_created ON webhook_events(created_at DESC);

CREATE TABLE IF NOT EXISTS subscription_events (
  id BIGSERIAL PRIMARY KEY,
  user_id UUID REFERENCES users(id) ON DELETE SET NULL,
  event_type TEXT NOT NULL,
  method TEXT,
  amount_cents INT,
  economy_band TEXT,
  metadata_json JSONB NOT NULL DEFAULT '{}'::jsonb,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_subscription_events_type_created ON subscription_events(event_type, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_subscription_events_user ON subscription_events(user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS operational_events (
  id BIGSERIAL PRIMARY KEY,
  category TEXT NOT NULL,
  severity TEXT NOT NULL DEFAULT 'error',
  code TEXT NOT NULL DEFAULT '',
  message TEXT NOT NULL DEFAULT '',
  metadata_json JSONB NOT NULL DEFAULT '{}'::jsonb,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_operational_events_cat_created ON operational_events(category, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_operational_events_created ON operational_events(created_at DESC);

CREATE TABLE IF NOT EXISTS admin_audit_logs (
  id BIGSERIAL PRIMARY KEY,
  admin_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
  action TEXT NOT NULL,
  target_type TEXT NOT NULL DEFAULT '',
  target_id TEXT NOT NULL DEFAULT '',
  details_json JSONB NOT NULL DEFAULT '{}'::jsonb,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_admin_audit_logs_created ON admin_audit_logs(created_at DESC);

CREATE TABLE IF NOT EXISTS daily_audit_rollups (
  day DATE NOT NULL,
  metric_group TEXT NOT NULL,
  metric_key TEXT NOT NULL,
  metrics_json JSONB NOT NULL DEFAULT '{}'::jsonb,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (day, metric_group, metric_key)
);
