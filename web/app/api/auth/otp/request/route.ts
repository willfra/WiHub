import { NextResponse } from "next/server";
import { requestEmailOtp } from "@/lib/auth";

export async function POST(req: Request) {
  try {
    const body = (await req.json()) as { email?: string };
    const result = await requestEmailOtp(body.email ?? "");
    if (!result.sent) {
      return NextResponse.json({ error: result.error || "Erro ao enviar código." }, { status: 400 });
    }
    return NextResponse.json({ ok: true, devCode: result.devCode });
  } catch (err) {
    console.error("[otp/request]", err);
    return NextResponse.json({ error: "Erro interno ao solicitar código." }, { status: 500 });
  }
}
