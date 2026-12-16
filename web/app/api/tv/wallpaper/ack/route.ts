import { NextResponse } from "next/server";
import { authenticateTvDevice } from "@/lib/tvAuth";
import { ackDeviceWallpaperDelivery } from "@/lib/deviceWallpapers";

export async function POST(req: Request) {
  try {
    const auth = await authenticateTvDevice(req);
    if (!auth.ok) return auth.response;

    const body = (await req.json()) as { transferId?: string };
    const transferId = typeof body.transferId === "string" ? body.transferId.trim() : "";
    if (!transferId) {
      return NextResponse.json({ error: "transferId obrigatório." }, { status: 400 });
    }

    const result = await ackDeviceWallpaperDelivery(auth.device.deviceId, transferId);
    return NextResponse.json({
      ok: true,
      cleared: result.cleared,
      deviceWallpaper: result.meta,
    });
  } catch (err) {
    console.error("[tv/wallpaper/ack POST]", err);
    return NextResponse.json({ error: "Erro ao confirmar entrega do papel de parede." }, { status: 500 });
  }
}
