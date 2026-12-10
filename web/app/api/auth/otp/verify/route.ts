import { NextResponse } from "next/server";
import { verifyEmailOtp } from "@/lib/auth";

export async function POST(req: Request) {
  try {
    const body = (await req.json()) as { email?: string; code?: string };
    const result = await verifyEmailOtp(body.email ?? "", body.code ?? "");
    if (!result.user) {
      return NextResponse.json({ error: result.error || "Código inválido." }, { status: 400 });
    }
    return NextResponse.json({ ok: true, user: result.user });
  } catch (err) {
    console.error("[otp/verify]", err);
    return NextResponse.json({ error: "Erro interno ao verificar código." }, { status: 500 });
  }
}
