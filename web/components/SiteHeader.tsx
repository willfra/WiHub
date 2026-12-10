"use client";

import Link from "next/link";
import { useEffect, useState } from "react";

interface SiteHeaderProps {
  isLoggedIn: boolean;
}

export function SiteHeader({ isLoggedIn }: SiteHeaderProps) {
  const [bright, setBright] = useState(false);

  useEffect(() => {
    try {
      const saved = window.localStorage.getItem("wihub_ambient");
      if (saved === "bright") {
        document.documentElement.setAttribute("data-ambient", "bright");
        setBright(true);
      }
    } catch {
      // ignore storage errors
    }
  }, []);

  function toggleAmbient() {
    const next = !bright;
    setBright(next);
    if (next) {
      document.documentElement.setAttribute("data-ambient", "bright");
      try {
        window.localStorage.setItem("wihub_ambient", "bright");
      } catch {
        // ignore
      }
    } else {
      document.documentElement.removeAttribute("data-ambient");
      try {
        window.localStorage.setItem("wihub_ambient", "dark");
      } catch {
        // ignore
      }
    }
  }

  return (
    <header className="relative z-30 w-full">
      <div className="mx-auto flex max-w-[1120px] items-center justify-between px-5 py-5 sm:px-8">
        {/* Marca oficial WiHub */}
        <Link href="/" className="group flex items-center gap-2.5">
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img
            src="/images/wihub-mark.webp"
            alt="WiHub"
            className="h-7 w-auto object-contain transition-transform duration-200 group-hover:scale-105"
          />
          <span className="text-[20px] font-extrabold tracking-[-0.025em] text-[#f7f5ea]">
            WiHub
          </span>
        </Link>

        {/* Navegação central limpa */}
        <nav className="hidden md:flex items-center gap-9 text-[14.5px] font-medium text-[#f7f5ea]/82">
          <Link href="/ativar" className="transition-colors hover:text-[#ddf477]">
            Ativar TV
          </Link>
          <Link href="/apoiar" className="transition-colors hover:text-[#ddf477]">
            Apoiar
          </Link>
          {isLoggedIn ? (
            <Link href="/conta" className="font-semibold text-[#ddf477] transition-opacity hover:opacity-85">
              Minha conta
            </Link>
          ) : (
            <Link href="/entrar" className="transition-colors hover:text-[#ddf477]">
              Entrar
            </Link>
          )}
        </nav>

        {/* Navegação compacta mobile + botão circular de brilho ambiente */}
        <div className="flex items-center gap-3">
          <div className="flex md:hidden items-center gap-4 text-xs font-semibold text-[#f7f5ea]/85">
            <Link href="/ativar" className="hover:text-[#ddf477]">
              Ativar TV
            </Link>
            <Link href="/apoiar" className="hover:text-[#ddf477]">
              Apoiar
            </Link>
            <Link href={isLoggedIn ? "/conta" : "/entrar"} className="text-[#ddf477]">
              {isLoggedIn ? "Conta" : "Entrar"}
            </Link>
          </div>

          <button
            type="button"
            onClick={toggleAmbient}
            aria-label={bright ? "Ativar modo cinema escuro" : "Ativar brilho suave"}
            title={bright ? "Modo cinema escuro" : "Brilho ambiente suave"}
            className="flex h-10 w-10 items-center justify-center rounded-full border border-[#f7f5ea]/18 bg-[#0b1817]/60 text-[#f7f5ea]/85 backdrop-blur-md transition hover:border-[#ddf477]/60 hover:text-[#ddf477]"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.75" className="h-[18px] w-[18px]">
              <circle cx="12" cy="12" r="4" />
              <path strokeLinecap="round" d="M12 2.5v2M12 19.5v2M4.22 4.22l1.42 1.42M18.36 18.36l1.42 1.42M2.5 12h2M19.5 12h2M4.22 19.78l1.42-1.42M18.36 5.64l1.42-1.42" />
            </svg>
          </button>
        </div>
      </div>
    </header>
  );
}
