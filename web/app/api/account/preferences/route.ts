import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import {
  DEFAULT_TV_PREFERENCES,
  getUserTvPreferences,
  mergeTvPreferences,
  resolveWeatherCoordinatesIfNeeded,
  type RawTvPreferencesInput,
  upsertUserTvPreferences,
} from "@/lib/preferences";

export async function GET() {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const saved = await getUserTvPreferences(user.id);
    return NextResponse.json({
      preferences: saved?.config ?? DEFAULT_TV_PREFERENCES,
      updatedAt: saved?.updatedAt ?? null,
    });
  } catch (err) {
    console.error("[account/preferences GET]", err);
    return NextResponse.json({ error: "Erro ao carregar preferências." }, { status: 500 });
  }
}

export async function PUT(req: Request) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const body = (await req.json()) as RawTvPreferencesInput;
    const existing = await getUserTvPreferences(user.id);
    const merged = mergeTvPreferences(existing?.config ?? null, body);
    const resolved = await resolveWeatherCoordinatesIfNeeded(merged);
    const saved = await upsertUserTvPreferences(user.id, resolved);

    return NextResponse.json({
      ok: true,
      preferences: saved,
      updatedAt: new Date().toISOString(),
    });
  } catch (err) {
    console.error("[account/preferences PUT]", err);
    return NextResponse.json({ error: "Erro ao salvar preferências da conta." }, { status: 500 });
  }
}
