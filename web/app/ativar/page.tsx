import { getSessionUser } from "@/lib/auth";
import { getUserTvPreferences, type TvPreferences } from "@/lib/preferences";
import { ActivateTvClient } from "@/components/ActivateTvClient";

export default async function AtivarPage(props: { searchParams: Promise<{ code?: string }> }) {
  const sp = await props.searchParams;
  const user = await getSessionUser();

  let savedPreferences: TvPreferences | null = null;
  if (user) {
    try {
      const saved = await getUserTvPreferences(user.id);
      savedPreferences = saved?.config ?? null;
    } catch {
      savedPreferences = null;
    }
  }

  return (
    <ActivateTvClient
      initialCode={(sp.code ?? "").toUpperCase()}
      userEmail={user?.email ?? null}
      initialSavedPreferences={savedPreferences}
    />
  );
}
