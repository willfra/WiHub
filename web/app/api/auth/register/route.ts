import { NextResponse } from "next/server";
import { createWebSession, isValidEmail, normalizeEmail } from "@/lib/auth";
import { hashPassword } from "@/lib/crypto";
import { getSql } from "@/lib/db";

export async function POST(req: Request) {
  try {
    const body = (await req.json()) as {
      email?: string;
      password?: string;
      name?: string;
    };
    const email = normalizeEmail(body.email ?? "");
    const password = String(body.password ?? "");
    const name = String(body.name ?? "").trim().slice(0, 80);

    if (!isValidEmail(email)) {
      return NextResponse.json({ error: "Informe um e-mail válido." }, { status: 400 });
    }
    if (password.length < 6) {
      return NextResponse.json(
        { error: "A senha precisa ter pelo menos 6 caracteres." },
        { status: 400 }
      );
    }

    const sql = getSql();
    const existing = await sql`
      SELECT id, password_hash, google_sub FROM users WHERE email = ${email} LIMIT 1
    `;
    if (existing.length > 0) {
      const row = existing[0];
      return NextResponse.json(
        {
          error:
            !row.password_hash && row.google_sub
              ? "Este e-mail já está conectado via Google. Use Continuar com o Google abaixo."
              : "Já existe uma conta com este e-mail. Use Entrar.",
        },
        { status: 409 }
      );
    }

    const passwordHash = hashPassword(password);
    const inserted = await sql`
      INSERT INTO users (email, name, password_hash)
      VALUES (${email}, ${name}, ${passwordHash})
      RETURNING id, email, name
    `;
    const created = inserted[0];

    await sql`
      INSERT INTO subscriptions (user_id) VALUES (${created.id}) ON CONFLICT (user_id) DO NOTHING
    `;

    await createWebSession(created.id as string);
    return NextResponse.json({
      ok: true,
      user: { id: created.id, email: created.email, name: created.name ?? "" },
    });
  } catch (err) {
    console.error("[auth/register]", err);
    return NextResponse.json({ error: "Não foi possível criar sua conta agora." }, { status: 500 });
  }
}
