import type { Metadata } from "next";
import Link from "next/link";
import { Plus_Jakarta_Sans } from "next/font/google";
import { getSessionUser } from "@/lib/auth";
import { SiteHeader } from "@/components/SiteHeader";
import "./globals.css";

const plusJakarta = Plus_Jakarta_Sans({
  subsets: ["latin"],
  weight: ["400", "500", "600", "700", "800"],
  display: "swap",
});

export const metadata: Metadata = {
  title: "WiHub — Sua tela inicial leve para Android TV",
  description:
    "Filmes, séries, estreias e TV ao vivo em uma tela inicial leve para sua Android TV. Comece grátis por 30 dias sem cadastrar cartão.",
};

export default async function RootLayout({ children }: { children: React.ReactNode }) {
  const user = await getSessionUser().catch(() => null);

  return (
    <html lang="pt-BR" className={plusJakarta.className}>
      <body className="min-h-screen flex flex-col relative">
        <SiteHeader isLoggedIn={Boolean(user)} />

        <main className="relative z-10 flex-1 w-full">{children}</main>

        <footer className="relative z-10 mt-14 border-t border-[#f7f5ea]/10 overflow-hidden">
          {/* Curva orgânica petróleo sutil no canto inferior direito */}
          <div
            aria-hidden="true"
            className="pointer-events-none absolute -right-12 -bottom-16 h-48 w-72 rounded-full bg-gradient-to-tl from-[#1b4640]/55 via-[#102927]/35 to-transparent blur-xl"
          />

          <div className="relative mx-auto flex max-w-[1120px] flex-col items-center justify-between gap-6 px-5 py-9 sm:flex-row sm:px-8">
            <div className="flex items-center gap-4">
              <Link href="/" className="flex items-center gap-2.5">
                {/* eslint-disable-next-line @next/next/no-img-element */}
                <img src="/images/wihub-mark.webp" alt="WiHub" className="h-6 w-auto" />
                <span className="text-lg font-extrabold tracking-tight text-[#f7f5ea]">WiHub</span>
              </Link>
              <span className="hidden sm:inline-block h-6 w-px bg-[#f7f5ea]/15" />
              <span className="text-xs text-[#f7f5ea]/55">Sua TV, do seu jeito.</span>
            </div>

            <div className="flex items-center gap-7 text-xs font-medium text-[#f7f5ea]/65">
              <Link href="/ajuda" className="transition-colors hover:text-[#ddf477]">
                Ajuda
              </Link>
              <Link href="/termos" className="transition-colors hover:text-[#ddf477]">
                Termos de Uso
              </Link>
              <Link href="/privacidade" className="transition-colors hover:text-[#ddf477]">
                Privacidade
              </Link>
            </div>

            <div className="flex items-center gap-4 text-[#f7f5ea]/55">
              <Link
                href="/ajuda"
                aria-label="Tutoriais em vídeo"
                className="transition-colors hover:text-[#ddf477]"
              >
                <svg viewBox="0 0 24 24" fill="currentColor" className="h-5 w-5">
                  <path d="M21.58 7.19a2.75 2.75 0 0 0-1.94-1.95C17.93 4.78 12 4.78 12 4.78s-5.93 0-7.64.46A2.75 2.75 0 0 0 2.42 7.2 28.8 28.8 0 0 0 2 12a28.8 28.8 0 0 0 .42 4.81 2.75 2.75 0 0 0 1.94 1.95c1.71.46 7.64.46 7.64.46s5.93 0 7.64-.46a2.75 2.75 0 0 0 1.94-1.95A28.8 28.8 0 0 0 22 12a28.8 28.8 0 0 0-.42-4.81ZM10 15.1V8.9l5.2 3.1L10 15.1Z" />
                </svg>
              </Link>
              <Link
                href="/ajuda"
                aria-label="Comunidade WiHub"
                className="transition-colors hover:text-[#ddf477]"
              >
                <svg viewBox="0 0 24 24" fill="currentColor" className="h-[18px] w-[18px]">
                  <path d="M21.42 4.22a1.2 1.2 0 0 0-1.26-.15L3.13 11.2a1.15 1.15 0 0 0 .08 2.15l4.26 1.44 1.65 5.15a1 1 0 0 0 1.67.4l2.43-2.37 4.23 3.1a1.2 1.2 0 0 0 1.88-.72l2.6-14.92a1.2 1.2 0 0 0-.51-1.21Zm-3.6 3.74-8.04 7.16-.31 2.52-.97-3.03 9.32-6.65Z" />
                </svg>
              </Link>
            </div>
          </div>
        </footer>
      </body>
    </html>
  );
}
