import crypto from "crypto";
import { ensureCloudSyncSchema, getSql } from "./db";
import { isValidWallpaperId } from "./wallpapers";

export type DeviceWallpaperMode = "inherit" | "auto" | "fixed" | "custom";

export const MAX_CUSTOM_WALLPAPER_BYTES = 750 * 1024; // 750 KB server hard cap
export const ALLOWED_WALLPAPER_MIMES = new Set(["image/webp", "image/jpeg", "image/png"]);
export const PENDING_WALLPAPER_TTL_DAYS = 7;

export interface DeviceWallpaperMeta {
  deviceId: string;
  mode: DeviceWallpaperMode;
  wallpaperId: string;
  pendingTransferId: string | null;
  hasPendingImage: boolean;
  deliveredAt: string | null;
  updatedAt: string | null;
}

export interface PendingWallpaperBinary {
  transferId: string;
  bytes: Buffer;
  mime: string;
}

export function defaultDeviceWallpaperMeta(deviceId: string): DeviceWallpaperMeta {
  return {
    deviceId,
    mode: "inherit",
    wallpaperId: "auto",
    pendingTransferId: null,
    hasPendingImage: false,
    deliveredAt: null,
    updatedAt: null,
  };
}

export function validateCustomWallpaperUpload(
  bytes: Buffer,
  mime: string
): { ok: true; mime: string } | { ok: false; error: string } {
  const cleanMime = mime.trim().toLowerCase().split(";")[0];
  if (!ALLOWED_WALLPAPER_MIMES.has(cleanMime)) {
    return { ok: false, error: "Formato inválido. Envie uma imagem WebP, JPG ou PNG." };
  }
  if (!bytes || bytes.length < 128) {
    return { ok: false, error: "Imagem inválida ou vazia." };
  }
  if (bytes.length > MAX_CUSTOM_WALLPAPER_BYTES) {
    return {
      ok: false,
      error: `Imagem muito grande (${Math.round(bytes.length / 1024)} KB). O limite é ${Math.round(
        MAX_CUSTOM_WALLPAPER_BYTES / 1024
      )} KB.`,
    };
  }
  return { ok: true, mime: cleanMime };
}

function normalizeBuiltInMode(
  rawMode: unknown,
  rawWallpaperId: unknown
): { mode: "inherit" | "auto" | "fixed"; wallpaperId: string } {
  const modeStr = typeof rawMode === "string" ? rawMode.trim().toLowerCase() : "";
  const idStr = typeof rawWallpaperId === "string" ? rawWallpaperId.trim() : "";

  if (modeStr === "inherit") {
    return { mode: "inherit", wallpaperId: "auto" };
  }
  if (modeStr === "auto" || idStr === "auto") {
    return { mode: "auto", wallpaperId: "auto" };
  }
  if (isValidWallpaperId(idStr) && idStr !== "auto") {
    return { mode: "fixed", wallpaperId: idStr };
  }
  return { mode: "inherit", wallpaperId: "auto" };
}

function mapRowToMeta(deviceId: string, row: Record<string, unknown> | undefined): DeviceWallpaperMeta {
  if (!row) return defaultDeviceWallpaperMeta(deviceId);
  const rawMode = String(row.wallpaper_mode ?? "inherit");
  const mode: DeviceWallpaperMode =
    rawMode === "auto" || rawMode === "fixed" || rawMode === "custom" ? rawMode : "inherit";
  const expiresAt = row.pending_expires_at ? new Date(String(row.pending_expires_at)).getTime() : 0;
  const pendingActive = Boolean(row.pending_transfer_id) && (!expiresAt || expiresAt > Date.now());
  return {
    deviceId,
    mode,
    wallpaperId: String(row.wallpaper_id ?? "auto"),
    pendingTransferId: pendingActive ? String(row.pending_transfer_id) : null,
    hasPendingImage: pendingActive && Boolean(row.has_pending_bytes),
    deliveredAt: row.delivered_at ? String(row.delivered_at) : null,
    updatedAt: row.updated_at ? String(row.updated_at) : null,
  };
}

export async function purgeExpiredPendingWallpapers(): Promise<void> {
  const sql = getSql();
  await ensureCloudSyncSchema(sql);
  await sql`
    UPDATE device_wallpapers
    SET pending_transfer_id = NULL,
        pending_image_bytes = NULL,
        pending_image_mime = NULL,
        pending_expires_at = NULL
    WHERE pending_image_bytes IS NOT NULL
      AND pending_expires_at IS NOT NULL
      AND pending_expires_at < NOW()
  `;
}

export async function getDeviceWallpaperMeta(deviceId: string): Promise<DeviceWallpaperMeta> {
  const sql = getSql();
  await ensureCloudSyncSchema(sql);
  const rows = await sql`
    SELECT device_id, wallpaper_mode, wallpaper_id, pending_transfer_id,
           (pending_image_bytes IS NOT NULL) AS has_pending_bytes,
           pending_expires_at, delivered_at, updated_at
    FROM device_wallpapers
    WHERE device_id = ${deviceId}
    LIMIT 1
  `;
  return mapRowToMeta(deviceId, rows[0] as Record<string, unknown> | undefined);
}

export async function getUserDevicesWallpaperMeta(
  userId: string
): Promise<Map<string, DeviceWallpaperMeta>> {
  const sql = getSql();
  await ensureCloudSyncSchema(sql);
  const rows = await sql`
    SELECT device_id, wallpaper_mode, wallpaper_id, pending_transfer_id,
           (pending_image_bytes IS NOT NULL) AS has_pending_bytes,
           pending_expires_at, delivered_at, updated_at
    FROM device_wallpapers
    WHERE user_id = ${userId}
  `;
  const map = new Map<string, DeviceWallpaperMeta>();
  for (const r of rows) {
    const devId = String(r.device_id);
    map.set(devId, mapRowToMeta(devId, r as Record<string, unknown>));
  }
  return map;
}

export async function setDeviceBuiltInWallpaper(
  userId: string,
  deviceId: string,
  rawMode: unknown,
  rawWallpaperId: unknown
): Promise<DeviceWallpaperMeta> {
  const sql = getSql();
  await ensureCloudSyncSchema(sql);
  const clean = normalizeBuiltInMode(rawMode, rawWallpaperId);

  await sql`
    INSERT INTO device_wallpapers (
      device_id, user_id, wallpaper_mode, wallpaper_id,
      pending_transfer_id, pending_image_bytes, pending_image_mime, pending_expires_at,
      updated_at
    )
    VALUES (
      ${deviceId}, ${userId}, ${clean.mode}, ${clean.wallpaperId},
      NULL, NULL, NULL, NULL,
      NOW()
    )
    ON CONFLICT (device_id) DO UPDATE
    SET user_id = EXCLUDED.user_id,
        wallpaper_mode = EXCLUDED.wallpaper_mode,
        wallpaper_id = EXCLUDED.wallpaper_id,
        pending_transfer_id = NULL,
        pending_image_bytes = NULL,
        pending_image_mime = NULL,
        pending_expires_at = NULL,
        updated_at = NOW()
  `;

  return getDeviceWallpaperMeta(deviceId);
}

export async function queueDeviceCustomWallpaper(
  userId: string,
  deviceId: string,
  imageBytes: Buffer,
  mime: string
): Promise<DeviceWallpaperMeta> {
  const sql = getSql();
  await ensureCloudSyncSchema(sql);
  // Opportunistic cleanup of expired transfers across accounts
  void purgeExpiredPendingWallpapers().catch(() => {});

  const transferId = crypto.randomUUID();
  const expiresAtIso = new Date(
    Date.now() + PENDING_WALLPAPER_TTL_DAYS * 24 * 60 * 60 * 1000
  ).toISOString();

  await sql`
    INSERT INTO device_wallpapers (
      device_id, user_id, wallpaper_mode, wallpaper_id,
      pending_transfer_id, pending_image_bytes, pending_image_mime, pending_expires_at,
      updated_at
    )
    VALUES (
      ${deviceId}, ${userId}, 'custom', 'custom',
      ${transferId}::uuid, ${imageBytes}, ${mime}, ${expiresAtIso}::timestamptz,
      NOW()
    )
    ON CONFLICT (device_id) DO UPDATE
    SET user_id = EXCLUDED.user_id,
        wallpaper_mode = 'custom',
        wallpaper_id = 'custom',
        pending_transfer_id = EXCLUDED.pending_transfer_id,
        pending_image_bytes = EXCLUDED.pending_image_bytes,
        pending_image_mime = EXCLUDED.pending_image_mime,
        pending_expires_at = EXCLUDED.pending_expires_at,
        updated_at = NOW()
  `;

  return getDeviceWallpaperMeta(deviceId);
}

export async function getPendingDeviceWallpaperBinary(
  deviceId: string
): Promise<PendingWallpaperBinary | null> {
  const sql = getSql();
  await ensureCloudSyncSchema(sql);
  const rows = await sql`
    SELECT pending_transfer_id, pending_image_bytes, pending_image_mime, pending_expires_at
    FROM device_wallpapers
    WHERE device_id = ${deviceId}
      AND pending_transfer_id IS NOT NULL
      AND pending_image_bytes IS NOT NULL
    LIMIT 1
  `;
  if (rows.length === 0) return null;
  const row = rows[0];
  const expiresAt = row.pending_expires_at ? new Date(String(row.pending_expires_at)).getTime() : 0;
  if (expiresAt > 0 && expiresAt < Date.now()) {
    void purgeExpiredPendingWallpapers().catch(() => {});
    return null;
  }

  const rawBytes = row.pending_image_bytes;
  let buf: Buffer;
  if (Buffer.isBuffer(rawBytes)) {
    buf = rawBytes;
  } else if (rawBytes instanceof Uint8Array) {
    buf = Buffer.from(rawBytes);
  } else if (typeof rawBytes === "string" && rawBytes.startsWith("\\x")) {
    buf = Buffer.from(rawBytes.slice(2), "hex");
  } else {
    return null;
  }

  return {
    transferId: String(row.pending_transfer_id),
    bytes: buf,
    mime: String(row.pending_image_mime ?? "image/webp"),
  };
}

export async function ackDeviceWallpaperDelivery(
  deviceId: string,
  transferId: string
): Promise<{ cleared: boolean; meta: DeviceWallpaperMeta }> {
  const sql = getSql();
  await ensureCloudSyncSchema(sql);
  const cleanId = transferId.trim();
  if (!/^[0-9a-f-]{32,36}$/i.test(cleanId)) {
    return { cleared: false, meta: await getDeviceWallpaperMeta(deviceId) };
  }

  const updated = await sql`
    UPDATE device_wallpapers
    SET pending_transfer_id = NULL,
        pending_image_bytes = NULL,
        pending_image_mime = NULL,
        pending_expires_at = NULL,
        delivered_at = NOW(),
        updated_at = NOW()
    WHERE device_id = ${deviceId}
      AND pending_transfer_id = ${cleanId}::uuid
    RETURNING device_id
  `;

  return {
    cleared: updated.length > 0,
    meta: await getDeviceWallpaperMeta(deviceId),
  };
}
