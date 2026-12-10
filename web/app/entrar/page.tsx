import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth";
import { AuthForm } from "@/components/AuthForm";

export default async function EntrarPage(props: {
  searchParams: Promise<{ next?: string; error?: string }>;
}) {
  const sp = await props.searchParams;
  const nextPath = sp.next && sp.next.startsWith("/") && !sp.next.startsWith("//") ? sp.next : "/conta";
  const user = await getSessionUser();
  if (user) {
    redirect(nextPath);
  }

  return (
    <div className="mx-auto max-w-5xl px-5 py-8 sm:px-8 space-y-4">
      {sp.error === "google_not_configured" && (
        <div className="mx-auto max-w-md rounded-xl border border-amber-300/35 bg-amber-400/10 px-4 py-3 text-xs text-amber-100">
          Login com Google ainda não configurado neste ambiente. Use o código de 6 dígitos por e-mail abaixo.
        </div>
      )}
      <AuthForm nextPath={nextPath} />
    </div>
  );
}
