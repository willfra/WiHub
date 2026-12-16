import { NextResponse } from "next/server";
import { authenticateTvDevice } from "@/lib/tvAuth";
import {
  sanitizeLibraryBatch,
  sanitizeWatchProgressBatch,
  syncUserMediaDelta,
} from "@/lib/mediaSync";

export async function POST(req: Request) {
  try {
    const auth = await authenticateTvDevice(req);
    if (!auth.ok) return auth.response;

    const body = (await req.json()) as {
      sinceMs?: number;
      watchProgress?: unknown;
      libraryItems?: unknown;
    };

    const sinceMs = typeof body.sinceMs === "number" && Number.isFinite(body.sinceMs) ? body.sinceMs : 0;
    const watchProgress = sanitizeWatchProgressBatch(body.watchProgress);
    const libraryItems = sanitizeLibraryBatch(body.libraryItems);

    const delta = await syncUserMediaDelta({
      userId: auth.device.userId,
      sinceMs,
      watchProgress,
      libraryItems,
    });

    return NextResponse.json({
      ok: true,
      serverTimeMs: delta.serverTimeMs,
      watchProgress: delta.watchProgress,
      libraryItems: delta.libraryItems,
    });
  } catch (err) {
    console.error("[tv/sync/media POST]", err);
    return NextResponse.json({ error: "Erro ao sincronizar mídia da conta." }, { status: 500 });
  }
}
