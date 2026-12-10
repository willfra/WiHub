import { getSessionUser } from "@/lib/auth";
import { ActivateTvClient } from "@/components/ActivateTvClient";

export default async function AtivarPage(props: { searchParams: Promise<{ code?: string }> }) {
  const sp = await props.searchParams;
  const user = await getSessionUser();
  return (
    <div className="mx-auto max-w-5xl px-5 py-8 sm:px-8">
      <ActivateTvClient initialCode={(sp.code ?? "").toUpperCase()} userEmail={user?.email ?? null} />
    </div>
  );
}
