import { NextResponse } from "next/server";
import { authenticateTvDevice } from "@/lib/tvAuth";
import { getPendingDeviceWallpaperBinary } from "@/lib/deviceWallpapers";

export async function GET(req: Request) {
  try {
    const auth = await authenticateTvDevice(req);
    if (!auth.ok) return auth.response;

    const pending = await getPendingDeviceWallpaperBinary(auth.device.deviceId);
    if (!pending) {
      return new NextResponse(null, { status: 204 });
    }

    return new NextResponse(new Uint8Array(pending.bytes), {
      status: 200,
      headers: {
        "Content-Type": pending.mime,
        "Content-Length": String(pending.bytes.length),
        "X-Wallpaper-Transfer-Id": pending.transferId,
        "Cache-Control": "no-store",
      },
    });
  } catch (err) {
    console.error("[tv/wallpaper GET]", err);
    return NextResponse.json({ error: "Erro ao baixar papel de parede." }, { status: 500 });
  }
}
