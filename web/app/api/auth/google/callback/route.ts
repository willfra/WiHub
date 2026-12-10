import { cookies } from "next/headers";
import { NextResponse } from "next/server";
import { createWebSession, findOrCreateUserByEmail } from "@/lib/auth";
import { getAppBaseUrl } from "@/lib/db";

export async function GET(req: Request) {
  const baseUrl = getAppBaseUrl();
  const { searchParams } = new URL(req.url);
  const code = searchParams.get("code");
  const state = searchParams.get("state");

  const jar = await cookies();
  const storedRaw = jar.get("wihub_oauth_state")?.value;
  jar.delete("wihub_oauth_state");

  let nextPath = "/conta";
  try {
    const parsed = storedRaw ? (JSON.parse(storedRaw) as { state?: string; next?: string }) : null;
    if (!code || !state || !parsed || parsed.state !== state) {
      return NextResponse.redirect(`${baseUrl}/entrar?error=oauth_state`);
    }
    if (parsed.next && parsed.next.startsWith("/") && !parsed.next.startsWith("//")) {
      nextPath = parsed.next;
    }

    const clientId = process.env.GOOGLE_CLIENT_ID?.trim() || "";
    const clientSecret = process.env.GOOGLE_CLIENT_SECRET?.trim() || "";
    const redirectUri = `${baseUrl}/api/auth/google/callback`;

    const tokenRes = await fetch("https://oauth2.googleapis.com/token", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        code,
        client_id: clientId,
        client_secret: clientSecret,
        redirect_uri: redirectUri,
        grant_type: "authorization_code",
      }),
    });
    const tokenJson = (await tokenRes.json()) as { access_token?: string };
    if (!tokenRes.ok || !tokenJson.access_token) {
      return NextResponse.redirect(`${baseUrl}/entrar?error=oauth_token`);
    }

    const profileRes = await fetch("https://www.googleapis.com/oauth2/v3/userinfo", {
      headers: { Authorization: `Bearer ${tokenJson.access_token}` },
    });
    const profile = (await profileRes.json()) as { sub?: string; email?: string; name?: string };
    if (!profile.email) {
      return NextResponse.redirect(`${baseUrl}/entrar?error=oauth_email`);
    }

    const user = await findOrCreateUserByEmail(profile.email, profile.name ?? "", profile.sub);
    await createWebSession(user.id);
    return NextResponse.redirect(`${baseUrl}${nextPath}`);
  } catch (err) {
    console.error("[google/callback]", err);
    return NextResponse.redirect(`${baseUrl}/entrar?error=oauth_failed`);
  }
}
