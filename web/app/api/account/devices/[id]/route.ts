import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";

export async function DELETE(_req: Request, context: { params: Promise<{ id: string }> }) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const { id } = await context.params;
    const sql = getSql();
    const res = await sql`
      UPDATE devices
      SET revoked_at = NOW()
      WHERE id = ${id} AND user_id = ${user.id} AND revoked_at IS NULL
      RETURNING id
    `;
    if (res.length === 0) {
      return NextResponse.json({ error: "TV não encontrada." }, { status: 404 });
    }
    return NextResponse.json({ ok: true });
  } catch (err) {
    console.error("[account/devices/delete]", err);
    return NextResponse.json({ error: "Erro ao desvincular TV." }, { status: 500 });
  }
}
