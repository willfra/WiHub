import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth";
import { AuthForm } from "@/components/AuthForm";
import { BrandWordmark } from "@/components/EditorialSplitLayout";

const OAUTH_ERRORS: Record<string, string> = {
  google_not_configured: "Login com Google indisponível no momento.",
  oauth_state: "Sessão expirada. Tente novamente.",
  oauth_token: "Não foi possível autenticar com o Google.",
  oauth_email: "Não foi possível ler o e-mail da conta Google.",
  oauth_failed: "Falha ao conectar com o Google. Tente novamente.",
};

export default async function EntrarPage(props: {
  searchParams: Promise<{ next?: string; error?: string }>;
}) {
  const sp = await props.searchParams;
  const nextPath =
    sp.next && sp.next.startsWith("/") && !sp.next.startsWith("//") ? sp.next : "/conta";
  const user = await getSessionUser();
  if (user) {
    redirect(nextPath);
  }

  const oauthMessage = sp.error ? OAUTH_ERRORS[sp.error] : null;

  return (
    <div className="relative min-h-dvh w-full overflow-hidden">
      {/* Wallpaper ocupando 100% da tela inteira — corte seco sem degradê saindo para o painel */}
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        src="/images/wallpapers/day_ribbon_lime.webp"
        alt=""
        className="fixed inset-0 h-full w-full object-cover select-none wihub-art-enter"
      />

      {/* Logo oficial WiHub maior flutuando sobre o wallpaper (desktop) */}
      <div className="hidden lg:block fixed left-12 top-11 z-10 drop-shadow-[0_4px_20px_rgba(4,12,11,0.45)]">
        <BrandWordmark size="lg" />
      </div>

      {/* Painel lateral de login com corte seco + efeito Fluent/Acrylic (blur + saturação 255%) */}
      <div className="relative z-20 ml-auto flex min-h-dvh w-full flex-col justify-between px-7 py-10 sm:px-12 lg:w-[470px] xl:w-[510px] lg:px-14 lg:py-12 wihub-fluent-panel">
        {/* Logo oficial maior no mobile */}
        <div className="relative z-10 lg:hidden">
          <BrandWordmark size="lg" />
        </div>

        <div className="relative z-10 my-auto w-full max-w-[380px] mx-auto py-8 space-y-6">
          {oauthMessage && (
            <p className="border-l-2 border-[#ff8a8a] pl-3.5 text-[13px] text-[#ff9e9e]">
              {oauthMessage}
            </p>
          )}
          <AuthForm nextPath={nextPath} />
        </div>

        <div className="relative z-10 h-2" />
      </div>
    </div>
  );
}
