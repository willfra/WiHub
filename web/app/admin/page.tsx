import Link from "next/link";
import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth";
import { getAdminSessionUser } from "@/lib/adminAuth";
import { getAdminOverviewMetrics } from "@/lib/adminMetrics";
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
      <div className="mx-auto max-w-[640px] px-6 py-20 text-center space-y-5">
        <div className="wihub-kicker justify-center">
          <span className="wihub-dot" />
          <span>Acesso restrito</span>
        </div>
        <h1 className="wihub-heading text-[28px] font-bold text-[#f7f5ea]">
          Painel exclusivo para administradores
        </h1>
        <p className="text-[14.5px] leading-relaxed text-[#f7f5ea]/65">
          A conta <span className="text-[#f7f5ea] font-medium">{session.email}</span> não possui
          permissão administrativa. Configure <code className="text-[#ddf477]">WIHUB_ADMIN_EMAILS</code>{" "}
          no ambiente ou habilite <code className="text-[#ddf477]">users.is_admin = TRUE</code> no banco.
        </p>
        <div className="pt-2">
          <Link
            href="/conta"
            className="inline-flex items-center rounded-full border border-[#f7f5ea]/20 px-5 py-2.5 text-[13.5px] font-medium text-[#f7f5ea] hover:bg-[#f7f5ea]/10 transition"
          >
            Voltar para Minha conta
          </Link>
        </div>
      </div>
    );
  }

  const initialOverview = await getAdminOverviewMetrics("7d");

  return (
    <AdminDashboardClient
      adminEmail={admin.email}
      initialOverview={initialOverview}
    />
  );
}
