import { cookies } from "next/headers";
import { NextResponse } from "next/server";
import { getAppBaseUrl } from "@/lib/db";
import { randomTokenHex } from "@/lib/crypto";

export async function GET(req: Request) {
  const clientId = process.env.GOOGLE_CLIENT_ID?.trim();
  const baseUrl = getAppBaseUrl();
  const { searchParams } = new URL(req.url);
  const nextPath = searchParams.get("next") || "/conta";
  const safeNext = nextPath.startsWith("/") && !nextPath.startsWith("//") ? nextPath : "/conta";

  if (!clientId) {
    return NextResponse.redirect(`${baseUrl}/entrar?error=google_not_configured&next=${encodeURIComponent(safeNext)}`);
  }

  const state = randomTokenHex(16);
  const jar = await cookies();
  jar.set("wihub_oauth_state", JSON.stringify({ state, next: safeNext }), {
    httpOnly: true,
    sameSite: "lax",
    secure: process.env.NODE_ENV === "production",
    path: "/",
    maxAge: 600,
  });

  const redirectUri = `${baseUrl}/api/auth/google/callback`;
  const params = new URLSearchParams({
    client_id: clientId,
    redirect_uri: redirectUri,
    response_type: "code",
    scope: "openid email profile",
    state,
    prompt: "select_account",
  });
  return NextResponse.redirect(`https://accounts.google.com/o/oauth2/v2/auth?${params.toString()}`);
}
