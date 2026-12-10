import { NextResponse } from "next/server";
import { destroyWebSession } from "@/lib/auth";

export async function POST() {
  await destroyWebSession();
  return NextResponse.json({ ok: true });
}
