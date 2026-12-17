import Link from "next/link";
import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth";
import { getAdminSessionUser } from "@/lib/adminAuth";
import { getAdminLiveFeed, getAdminOverviewMetrics } from "@/lib/adminMetrics";
import { AdminDashboardClient } from "@/components/AdminDashboardClient";

export const dynamic = "force-dynamic";

export default async function AdminPage() {
  const session = await getSessionUser();
  if (!session) {
    redirect("/entrar?next=/admin");
  }

  const admin = await getAdminSessionUser();
  if (!admin) {
    return (
      <div className="noc-shell min-h-dvh bg-[#000000] text-[#e8e8e8] flex items-center justify-center p-6">
        <div className="w-full max-w-[580px] border border-[#ff3355]/60 bg-[#050505] p-6 space-y-4">
          <div className="flex items-center gap-2 text-[11px] uppercase tracking-[0.16em] text-[#ff3355]">
            <span className="inline-block h-2 w-2 bg-[#ff3355] noc-led-crit" />
            <span>HTTP 403 // ACCESS DENIED · RBAC GUARD</span>
          </div>
          <h1 className="text-[20px] font-bold tracking-tight text-[#ffffff]">
            CONTA SEM PRIVILÉGIO ADMINISTRATIVO
          </h1>
          <p className="text-[12.5px] leading-relaxed text-[#a0a0a0]">
            Identidade autenticada: <span className="text-[#ffffff]">{session.email}</span>.
            Configure <code className="text-[#ddf477]">WIHUB_ADMIN_EMAILS</code> na Vercel ou
            habilite <code className="text-[#ddf477]">users.is_admin = TRUE</code> no Neon Postgres.
          </p>
          <div className="pt-2">
            <Link
              href="/conta"
              className="inline-block border border-[#2a2a2a] bg-[#0c0c0c] px-4 py-2 text-[11.5px] font-semibold uppercase tracking-[0.12em] text-[#e8e8e8] hover:border-[#ddf477] hover:text-[#ddf477]"
            >
              [← RETORNAR AO PORTAL]
            </Link>
          </div>
        </div>
      </div>
    );
  }

  const [initialOverview, initialLiveFeed] = await Promise.all([
    getAdminOverviewMetrics("7d"),
    getAdminLiveFeed(45),
  ]);

  return (
    <AdminDashboardClient
      adminEmail={admin.email}
      initialOverview={initialOverview}
      initialLiveFeed={initialLiveFeed}
    />
  );
}
