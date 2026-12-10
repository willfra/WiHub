import { getSessionUser } from "@/lib/auth";
import { ActivateTvClient } from "@/components/ActivateTvClient";

export default async function AtivarPage(props: { searchParams: Promise<{ code?: string }> }) {
  const sp = await props.searchParams;
  const user = await getSessionUser();
  return <ActivateTvClient initialCode={(sp.code ?? "").toUpperCase()} userEmail={user?.email ?? null} />;
}
