import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth";
import { AuthForm } from "@/components/AuthForm";
import { EditorialSplitLayout } from "@/components/EditorialSplitLayout";

const OAUTH_ERRORS: Record<string, string> = {
  google_not_configured: "O login com Google ainda não está ativo neste ambiente. Use seu e-mail abaixo.",
  oauth_state: "A sessão de autenticação expirou. Tente novamente.",
  oauth_token: "Não foi possível concluir a autenticação com o Google.",
  oauth_email: "Sua conta Google não informou um e-mail válido.",
  oauth_failed: "Ocorreu uma falha temporária ao conectar com o Google.",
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
    <EditorialSplitLayout
      wallpaperSrc="/images/wallpapers/night_lencois.webp"
      wallpaperLabel="Lençóis sob o Luar"
      activeNav="entrar"
      isLoggedIn={false}
      asideContent={
        <div className="space-y-3">
          <div className="wihub-kicker">
            <span className="wihub-dot" />
            <span>Conta WiHub</span>
          </div>
          <h2 className="wihub-heading text-[26px] sm:text-[30px] font-bold text-[#f7f5ea]">
            Entre sem senhas. Até 3 TVs na mesma conta.
          </h2>
          <p className="text-[14px] leading-[1.6] text-[#f7f5ea]/68">
            Gerencie seus dispositivos da sala e do quarto, acompanhe seus dias ativos e apoie
            quando quiser.
          </p>
        </div>
      }
    >
      <div className="space-y-6">
        {oauthMessage && (
          <p className="border-l-2 border-[#ddf477] pl-3.5 text-[13px] text-[#f7f5ea]/82">
            {oauthMessage}
          </p>
        )}
        <AuthForm nextPath={nextPath} />
      </div>
    </EditorialSplitLayout>
  );
}
