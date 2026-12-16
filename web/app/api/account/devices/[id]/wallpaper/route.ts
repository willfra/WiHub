import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";
import {
  getDeviceWallpaperMeta,
  getPendingDeviceWallpaperBinary,
  queueDeviceCustomWallpaper,
  setDeviceBuiltInWallpaper,
  validateCustomWallpaperUpload,
} from "@/lib/deviceWallpapers";

async function verifyDeviceOwnership(userId: string, deviceId: string): Promise<boolean> {
  if (!/^[0-9a-f-]{32,36}$/i.test(deviceId)) return false;
  const sql = getSql();
  const rows = await sql`
    SELECT id FROM devices
    WHERE id = ${deviceId}::uuid AND user_id = ${userId} AND revoked_at IS NULL
    LIMIT 1
  `;
  return rows.length > 0;
}

export async function GET(
  req: Request,
  context: { params: Promise<{ id: string }> }
) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const { id } = await context.params;
    if (!(await verifyDeviceOwnership(user.id, id))) {
      return NextResponse.json({ error: "Dispositivo não encontrado." }, { status: 404 });
    }

    const url = new URL(req.url);
    if (url.searchParams.get("preview") === "1") {
      const pending = await getPendingDeviceWallpaperBinary(id);
      if (!pending) {
        return new NextResponse(null, { status: 204 });
      }
      return new NextResponse(new Uint8Array(pending.bytes), {
        status: 200,
        headers: {
          "Content-Type": pending.mime,
          "Cache-Control": "no-store",
        },
      });
    }

    const meta = await getDeviceWallpaperMeta(id);
    return NextResponse.json({ wallpaper: meta });
  } catch (err) {
    console.error("[account/devices/wallpaper GET]", err);
    return NextResponse.json({ error: "Erro ao consultar papel de parede." }, { status: 500 });
  }
}

export async function PUT(
  req: Request,
  context: { params: Promise<{ id: string }> }
) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const { id } = await context.params;
    if (!(await verifyDeviceOwnership(user.id, id))) {
      return NextResponse.json({ error: "Dispositivo não encontrado." }, { status: 404 });
    }

    const contentType = (req.headers.get("content-type") ?? "").toLowerCase();

    // Multipart upload for custom image (ephemeral queue -> delivered to TV -> deleted from DB)
    if (contentType.includes("multipart/form-data")) {
      const formData = await req.formData();
      const file = formData.get("file");
      if (!(file instanceof File)) {
        return NextResponse.json({ error: "Selecione uma imagem válida." }, { status: 400 });
      }
      const bytes = Buffer.from(await file.arrayBuffer());
      const check = validateCustomWallpaperUpload(bytes, file.type || "image/webp");
      if (!check.ok) {
        return NextResponse.json({ error: check.error }, { status: 400 });
      }
      const meta = await queueDeviceCustomWallpaper(user.id, id, bytes, check.mime);
      return NextResponse.json({ ok: true, wallpaper: meta });
    }

    // JSON payload (built-in wallpaper mode/id, or base64 dataUrl fallback)
    const body = (await req.json()) as {
      mode?: string;
      wallpaperId?: string;
      imageBase64?: string;
      mime?: string;
    };

    if (body.mode === "custom" && typeof body.imageBase64 === "string") {
      const cleanB64 = body.imageBase64.replace(/^data:[^;]+;base64,/, "").trim();
      const bytes = Buffer.from(cleanB64, "base64");
      const check = validateCustomWallpaperUpload(bytes, body.mime || "image/webp");
      if (!check.ok) {
        return NextResponse.json({ error: check.error }, { status: 400 });
      }
      const meta = await queueDeviceCustomWallpaper(user.id, id, bytes, check.mime);
      return NextResponse.json({ ok: true, wallpaper: meta });
    }

    const meta = await setDeviceBuiltInWallpaper(user.id, id, body.mode, body.wallpaperId);
    return NextResponse.json({ ok: true, wallpaper: meta });
  } catch (err) {
    console.error("[account/devices/wallpaper PUT]", err);
    return NextResponse.json({ error: "Erro ao atualizar papel de parede do dispositivo." }, { status: 500 });
  }
}

export async function DELETE(
  _req: Request,
  context: { params: Promise<{ id: string }> }
) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const { id } = await context.params;
    if (!(await verifyDeviceOwnership(user.id, id))) {
      return NextResponse.json({ error: "Dispositivo não encontrado." }, { status: 404 });
    }

    const meta = await setDeviceBuiltInWallpaper(user.id, id, "inherit", "auto");
    return NextResponse.json({ ok: true, wallpaper: meta });
  } catch (err) {
    console.error("[account/devices/wallpaper DELETE]", err);
    return NextResponse.json({ error: "Erro ao restaurar papel de parede." }, { status: 500 });
  }
}
