import { NextResponse } from "next/server";
import { getSql } from "./db";
import { sha256Hex } from "./crypto";

export interface AuthenticatedTvDevice {
  deviceId: string;
  userId: string;
  deviceName: string;
}

export type TvAuthResult =
  | { ok: true; device: AuthenticatedTvDevice }
  | { ok: false; response: NextResponse };

export async function authenticateTvDevice(req: Request): Promise<TvAuthResult> {
  const authHeader = req.headers.get("authorization") ?? "";
  const rawToken = authHeader.startsWith("Bearer ") ? authHeader.slice(7).trim() : "";
  if (rawToken.length < 16) {
    return {
      ok: false,
      response: NextResponse.json({ error: "Não autenticado." }, { status: 401 }),
    };
  }

  const sql = getSql();
  const tokenHash = sha256Hex(rawToken);
  const devRows = await sql`
    SELECT id, user_id, device_name, revoked_at
    FROM devices
    WHERE token_hash = ${tokenHash}
    LIMIT 1
  `;
  if (devRows.length === 0) {
    return {
      ok: false,
      response: NextResponse.json(
        { error: "Dispositivo desconhecido.", code: "DEVICE_NOT_FOUND" },
        { status: 401 }
      ),
    };
  }
  const dev = devRows[0];
  if (dev.revoked_at) {
    return {
      ok: false,
      response: NextResponse.json(
        { error: "TV desvinculada da conta.", code: "DEVICE_REVOKED" },
        { status: 401 }
      ),
    };
  }

  // Lightweight heartbeat update
  void sql`UPDATE devices SET last_seen_at = NOW() WHERE id = ${dev.id}`.catch(() => {});

  return {
    ok: true,
    device: {
      deviceId: String(dev.id),
      userId: String(dev.user_id),
      deviceName: String(dev.device_name ?? "Android TV"),
    },
  };
}
