import Link from "next/link";

interface BrandWordmarkProps {
  size?: "sm" | "md" | "lg";
}

export function BrandWordmark({ size = "md" }: BrandWordmarkProps) {
  const h =
    size === "lg"
      ? "h-[44px] sm:h-[52px]"
      : size === "sm"
      ? "h-[26px]"
      : "h-[32px]";
  return (
    <Link href="/" className="inline-flex items-center gap-2 select-none group">
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        src="/images/wihub-mark.webp"
        alt="WiHub"
        className={`${h} w-auto block transition-transform duration-200 ease-[cubic-bezier(0.23,1,0.32,1)] group-hover:scale-[1.03]`}
      />
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        src="/images/wihub-text.webp"
        alt=""
        aria-hidden="true"
        className={`${h} w-auto block`}
      />
    </Link>
  );
}

interface EditorialSplitLayoutProps {
  wallpaperSrc: string;
  wallpaperLabel?: string;
  asideContent?: React.ReactNode;
  isLoggedIn?: boolean;
  activeNav?: "entrar" | "ativar" | "apoiar";
  children: React.ReactNode;
}

/**
 * Full-bleed asymmetric editorial layout inspired by WiHub's TV Acrylic & Feathered Hero architecture:
 * - Left column: full-height curated WiHub wallpaper feathered organically into deep obsidian petrol (#060a0c),
 *   official WiHub logo at top-left, and open typographic context at bottom-left (ZERO boxed cards).
 * - Right column: open, breathable canvas with minimal top-right wayfinding and staggered form entrance.
 */
export function EditorialSplitLayout({
  wallpaperSrc,
  wallpaperLabel,
  asideContent,
  isLoggedIn = false,
  activeNav,
  children,
}: EditorialSplitLayoutProps) {
  return (
    <div className="min-h-dvh lg:grid lg:grid-cols-[minmax(400px,45%)_1fr] bg-[#060a0c]">
      {/* Lateral Visual com Wallpaper Oficial do WiHub */}
      <aside className="relative flex flex-col justify-between overflow-hidden min-h-[290px] sm:min-h-[340px] lg:sticky lg:top-0 lg:h-dvh px-6 py-7 sm:px-10 sm:py-9 lg:px-12 lg:py-10">
        {/* Imagem de wallpaper com fade suave na borda direita/inferior (sem linha dura) */}
        <div className="pointer-events-none absolute inset-0 wihub-feather-split">
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img
            key={wallpaperSrc}
            src={wallpaperSrc}
            alt=""
            className="h-full w-full object-cover wihub-art-enter"
          />
          {/* Véu escuro direcional para legibilidade perfeita da tipografia sobre a arte */}
          <div
            className="absolute inset-0"
            style={{
              background:
                "linear-gradient(180deg, rgba(6,10,12,0.52) 0%, rgba(6,10,12,0.14) 38%, rgba(6,10,12,0.72) 82%, rgba(6,10,12,0.94) 100%)",
            }}
          />
        </div>

        {/* Topo: Logo oficial WiHub + navegação compacta no mobile */}
        <div className="relative z-10 flex items-center justify-between">
          <BrandWordmark />

          <nav className="flex lg:hidden items-center gap-5 text-xs font-medium text-[#f7f5ea]/75">
            <Link href="/" className="hover:text-[#f7f5ea]">
              Início
            </Link>
            <Link
              href="/ativar"
              className={activeNav === "ativar" ? "text-[#ddf477]" : "hover:text-[#f7f5ea]"}
            >
              Ativar TV
            </Link>
            <Link
              href={isLoggedIn ? "/conta" : "/entrar"}
              className={activeNav === "entrar" ? "text-[#ddf477]" : "hover:text-[#f7f5ea]"}
            >
              {isLoggedIn ? "Conta" : "Entrar"}
            </Link>
          </nav>
        </div>

        {/* Base: Conteúdo editorial aberto sobre o wallpaper */}
        <div className="relative z-10 mt-12 lg:mt-0 max-w-[440px] space-y-4">
          {asideContent}

          {wallpaperLabel && (
            <p className="pt-2 text-[11px] tracking-[0.06em] uppercase text-[#f7f5ea]/38">
              Papel de parede WiHub · {wallpaperLabel}
            </p>
          )}
        </div>
      </aside>

      {/* Coluna Direita: Canvas editorial aberto, zero caixas */}
      <div className="relative flex flex-col justify-between px-6 pt-4 pb-14 sm:px-12 lg:px-16 xl:px-24 lg:py-10">
        {/* Wayfinding discreto no topo direito (desktop) */}
        <header className="hidden lg:flex items-center justify-end gap-8 text-[13.5px] font-medium text-[#f7f5ea]/65">
          <Link href="/" className="transition-colors hover:text-[#f7f5ea]">
            Início
          </Link>
          <Link
            href="/ativar"
            className={`relative py-1 transition-colors ${
              activeNav === "ativar" ? "text-[#f7f5ea]" : "hover:text-[#f7f5ea]"
            }`}
          >
            Ativar TV
            {activeNav === "ativar" && (
              <span className="absolute inset-x-0 -bottom-0.5 h-[2px] bg-[#ddf477]" />
            )}
          </Link>
          <Link
            href="/apoiar"
            className={`relative py-1 transition-colors ${
              activeNav === "apoiar" ? "text-[#f7f5ea]" : "hover:text-[#f7f5ea]"
            }`}
          >
            Apoiar
            {activeNav === "apoiar" && (
              <span className="absolute inset-x-0 -bottom-0.5 h-[2px] bg-[#ddf477]" />
            )}
          </Link>
          {isLoggedIn ? (
            <Link href="/conta" className="text-[#ddf477] transition-opacity hover:opacity-85">
              Minha conta
            </Link>
          ) : (
            <Link
              href="/entrar"
              className={`relative py-1 transition-colors ${
                activeNav === "entrar" ? "text-[#f7f5ea]" : "hover:text-[#f7f5ea]"
              }`}
            >
              Entrar
              {activeNav === "entrar" && (
                <span className="absolute inset-x-0 -bottom-0.5 h-[2px] bg-[#ddf477]" />
              )}
            </Link>
          )}
        </header>

        {/* Conteúdo interativo centralizado com respiro */}
        <div className="my-auto w-full max-w-[460px] pt-4 lg:pt-8">{children}</div>

        {/* Rodapé mínimo sem borda pesada */}
        <div className="pt-12 flex items-center gap-6 text-[12px] text-[#f7f5ea]/38">
          <Link href="/ajuda" className="hover:text-[#f7f5ea]/70 transition-colors">
            Ajuda
          </Link>
          <Link href="/termos" className="hover:text-[#f7f5ea]/70 transition-colors">
            Termos
          </Link>
          <Link href="/privacidade" className="hover:text-[#f7f5ea]/70 transition-colors">
            Privacidade
          </Link>
        </div>
      </div>
    </div>
  );
}
