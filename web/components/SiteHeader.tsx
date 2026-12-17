"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { BrandWordmark } from "./EditorialSplitLayout";

interface SiteChromeProps {
  isLoggedIn: boolean;
  children: React.ReactNode;
}

const SPLIT_ROUTES = ["/entrar", "/ativar", "/apoiar", "/admin"];

/**
 * Renders the top navigation bar and editorial footer ONLY on open-canvas pages (`/`, `/conta`, `/ajuda`, `/termos`, `/privacidade`).
 * Immersive split-screen pages (`/entrar`, `/ativar`, `/apoiar`) own the full 100dvh viewport from (0,0) with their lateral wallpaper panel.
 */
export function SiteHeader({ isLoggedIn, children }: SiteChromeProps) {
  const pathname = usePathname() || "/";
  const isSplitRoute = SPLIT_ROUTES.some((r) => pathname === r || pathname.startsWith(`${r}/`));

  if (isSplitRoute) {
    return <main className="min-h-dvh w-full">{children}</main>;
  }

  return (
    <div className="min-h-dvh flex flex-col">
      <header className="wihub-chrome-bar sticky top-0 z-30 w-full bg-[#060a0c]/68 backdrop-blur-xl">
        <div className="mx-auto flex max-w-[1160px] items-center justify-between px-6 py-4 sm:px-10">
          <BrandWordmark />

          <nav className="flex items-center gap-6 sm:gap-9 text-[13.5px] sm:text-[14px] font-medium text-[#f7f5ea]/72">
            <Link
              href="/ativar"
              className="relative py-1 transition-colors hover:text-[#f7f5ea]"
            >
              Ativar TV
            </Link>
            <Link
              href="/apoiar"
              className="relative py-1 transition-colors hover:text-[#f7f5ea]"
            >
              Apoiar
            </Link>
            {isLoggedIn ? (
              <Link
                href="/conta"
                className={`relative py-1 transition-colors ${
                  pathname.startsWith("/conta") ? "text-[#f7f5ea]" : "text-[#ddf477] hover:opacity-85"
                }`}
              >
                Minha conta
                {pathname.startsWith("/conta") && (
                  <span className="absolute inset-x-0 -bottom-0.5 h-[2px] bg-[#ddf477]" />
                )}
              </Link>
            ) : (
              <Link
                href="/entrar"
                className="relative py-1 transition-colors hover:text-[#f7f5ea]"
              >
                Entrar
              </Link>
            )}
          </nav>
        </div>
      </header>

      <main className="flex-1 w-full">{children}</main>

      <footer className="mt-20 border-t border-[#f7f5ea]/10">
        <div className="mx-auto flex max-w-[1160px] flex-col items-start justify-between gap-6 px-6 py-10 sm:flex-row sm:items-center sm:px-10">
          <div className="flex items-center gap-4">
            <BrandWordmark size="sm" />
            <span className="h-4 w-px bg-[#f7f5ea]/14" />
            <span className="text-[12.5px] text-[#f7f5ea]/48">Sua TV, do seu jeito.</span>
          </div>

          <div className="flex flex-wrap items-center gap-7 text-[12.5px] text-[#f7f5ea]/55">
            <Link href="/ajuda" className="transition-colors hover:text-[#f7f5ea]">
              Ajuda
            </Link>
            <Link href="/termos" className="transition-colors hover:text-[#f7f5ea]">
              Termos de Uso
            </Link>
            <Link href="/privacidade" className="transition-colors hover:text-[#f7f5ea]">
              Privacidade
            </Link>
          </div>
        </div>
      </footer>
    </div>
  );
}
