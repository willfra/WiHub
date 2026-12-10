import { NextResponse } from "next/server";
import { createWebSession, isValidEmail, normalizeEmail } from "@/lib/auth";
import { verifyPassword } from "@/lib/crypto";
import { getSql } from "@/lib/db";

export async function POST(req: Request) {
  try {
    const body = (await req.json()) as { email?: string; password?: string };
    const email = normalizeEmail(body.email ?? "");
    const password = String(body.password ?? "");

    if (!isValidEmail(email)) {
      return NextResponse.json({ error: "Informe um e-mail válido." }, { status: 400 });
    }
    if (password.length < 6) {
      return NextResponse.json({ error: "E-mail ou senha incorretos." }, { status: 401 });
    }

    const sql = getSql();
    const rows = await sql`
      SELECT id, email, name, password_hash, google_sub
      FROM users
      WHERE email = ${email}
      LIMIT 1
    `;
    if (rows.length === 0) {
      return NextResponse.json({ error: "E-mail ou senha incorretos." }, { status: 401 });
    }

    const user = rows[0];
    const storedHash = (user.password_hash as string | null) ?? null;
    if (!storedHash) {
      return NextResponse.json(
        {
          error: user.google_sub
            ? "Esta conta usa login com Google. Clique em Continuar com o Google abaixo."
            : "Esta conta ainda não tem senha definida. Use Esqueci minha senha para acessar.",
        },
        { status: 401 }
      );
    }

    if (!verifyPassword(password, storedHash)) {
      return NextResponse.json({ error: "E-mail ou senha incorretos." }, { status: 401 });
    }

    await createWebSession(user.id as string);
    return NextResponse.json({
      ok: true,
      user: { id: user.id, email: user.email, name: user.name ?? "" },
    });
  } catch (err) {
    console.error("[auth/login]", err);
    return NextResponse.json({ error: "Não foi possível entrar agora." }, { status: 500 });
  }
}
