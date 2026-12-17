import { NextResponse } from "next/server";
import { authenticateTvDevice } from "@/lib/tvAuth";
import { ensureAuditAndTelemetrySchema, getSql } from "@/lib/db";
import {
  getUserTvPreferences,
  hasAnyPreferenceField,
  mergeTvPreferences,
  resolveWeatherCoordinatesIfNeeded,
  upsertUserTvPreferences,
} from "@/lib/preferences";
import {
  getDeviceWallpaperMeta,
  setDeviceBuiltInWallpaper,
} from "@/lib/deviceWallpapers";
import { getRemoteRules } from "@/lib/remoteRules";

export async function GET(req: Request) {
  try {
    const auth = await authenticateTvDevice(req);
    if (!auth.ok) return auth.response;

    const { userId, deviceId } = auth.device;
    const [saved, deviceWallpaper, remoteRules] = await Promise.all([
      getUserTvPreferences(userId),
      getDeviceWallpaperMeta(deviceId),
      getRemoteRules().catch(() => null),
    ]);

    return NextResponse.json({
      config: saved?.config ?? null,
      updatedAt: saved?.updatedAt ?? null,
      deviceWallpaper,
      remoteRules,
    });
  } catch (err) {
    console.error("[tv/config GET]", err);
    return NextResponse.json({ error: "Erro ao carregar preferências da TV." }, { status: 500 });
  }
}

export async function PUT(req: Request) {
  try {
    const auth = await authenticateTvDevice(req);
    if (!auth.ok) return auth.response;

    const { userId, deviceId } = auth.device;
    const body = (await req.json()) as {
      accountPreferences?: Record<string, unknown> | null;
      deviceWallpaper?: { mode?: string; wallpaperId?: string } | null;
      diagnosticsEnabled?: boolean;
    };

    if (typeof body.diagnosticsEnabled === "boolean") {
      const sql = getSql();
      await ensureAuditAndTelemetrySchema(sql);
      await sql`
        UPDATE devices
        SET diagnostics_enabled = ${body.diagnosticsEnabled}
        WHERE id = ${deviceId}
      `;
    }

    let saved = await getUserTvPreferences(userId);
    if (body.accountPreferences && hasAnyPreferenceField(body.accountPreferences)) {
      // Never sync per-device uiScalePercent from TV mutations to other devices
      const patch = { ...body.accountPreferences };
      delete patch.uiScalePercent;

      const merged = mergeTvPreferences(saved?.config ?? null, patch);
      const resolved = await resolveWeatherCoordinatesIfNeeded(merged);
      const persisted = await upsertUserTvPreferences(userId, resolved);
      saved = { config: persisted, updatedAt: new Date().toISOString() };
    }

    let deviceWallpaper = await getDeviceWallpaperMeta(deviceId);
    if (body.deviceWallpaper && typeof body.deviceWallpaper === "object") {
      const mode = String(body.deviceWallpaper.mode ?? "").toLowerCase();
      if (mode === "inherit" || mode === "auto" || mode === "fixed") {
        deviceWallpaper = await setDeviceBuiltInWallpaper(
          userId,
          deviceId,
          mode,
          body.deviceWallpaper.wallpaperId
        );
      }
    }

    return NextResponse.json({
      ok: true,
      config: saved?.config ?? null,
      updatedAt: saved?.updatedAt ?? null,
      deviceWallpaper,
    });
  } catch (err) {
    console.error("[tv/config PUT]", err);
    return NextResponse.json({ error: "Erro ao salvar preferências da TV." }, { status: 500 });
  }
}
