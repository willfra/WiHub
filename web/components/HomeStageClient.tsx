"use client";

import { useState } from "react";

const TV_SCREENS = [
  {
    id: "home",
    label: "Tela inicial",
    src: "/images/screens/01-home.png",
    caption: "Seus apps, clima local, consoles HDMI e onde você parou — na primeira dobra.",
  },
  {
    id: "cinema",
    label: "Cinema & Estreias",
    src: "/images/screens/02-cinema.png",
    caption: "Catálogo integrado com trailers, contagens de estreia e fontes em português.",
  },
  {
    id: "live",
    label: "TV ao vivo",
    src: "/images/screens/03-live.png",
    caption: "Canais abertos e listas M3U com guia de programação EPG em tempo real.",
  },
  {
    id: "area",
    label: "Minha área",
    src: "/images/screens/04-area.png",
    caption: "Histórico completo, favoritos e avisos automáticos quando um filme aguardado estreia.",
  },
] as const;

export function HomeTvShowcase() {
  const [activeIdx, setActiveIdx] = useState(0);
  const [swapping, setSwapping] = useState(false);

  function selectScreen(nextIdx: number) {
    if (nextIdx === activeIdx) return;
    setSwapping(true);
    window.setTimeout(() => {
      setActiveIdx(nextIdx);
      setSwapping(false);
    }, 110);
  }

  const current = TV_SCREENS[activeIdx];

  return (
    <div className="relative">
      {/* Moldura física minimalista da Smart TV (sem brilho neon) */}
      <div className="wihub-tv-bezel relative rounded-[14px] p-[6px] sm:p-[8px]">
        <div className="relative aspect-[16/9] overflow-hidden rounded-[8px] bg-[#050809]">
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img
            src={current.src}
            alt={current.label}
            data-swapping={swapping}
            className="wihub-swap-stage h-full w-full object-cover block"
          />
          <div
            aria-hidden="true"
            className="pointer-events-none absolute inset-0 bg-gradient-to-tr from-transparent via-white/[0.015] to-white/[0.055]"
          />
        </div>
      </div>

      {/* Pés discretos em alumínio escuro */}
      <svg viewBox="0 0 600 30" fill="none" className="mx-auto -mt-[1px] w-[90%] select-none">
        <ellipse cx="300" cy="24" rx="240" ry="5" fill="rgba(0,0,0,0.68)" />
        <path d="M98 1L68 23H80L108 3H98Z" fill="#27302f" />
        <path d="M502 1L532 23H520L492 3H502Z" fill="#27302f" />
      </svg>

      {/* Navegação aberta estilo Guia do App: texto limpo + traço Lima deslizante (ZERO pílulas) */}
      <div className="mt-4 border-b border-[#f7f5ea]/10">
        <div className="grid grid-cols-2 sm:grid-cols-4 gap-2">
          {TV_SCREENS.map((s, idx) => {
            const active = idx === activeIdx;
            return (
              <button
                key={s.id}
                type="button"
                onClick={() => selectScreen(idx)}
                className={`relative py-2.5 text-left text-[13px] font-medium transition-colors cursor-pointer ${
                  active ? "text-[#f7f5ea]" : "text-[#f7f5ea]/46 hover:text-[#f7f5ea]/80"
                }`}
              >
                <span>{s.label}</span>
                <span
                  className="absolute inset-x-0 -bottom-[1px] h-[2px] bg-[#ddf477] origin-left transition-transform duration-200 ease-[cubic-bezier(0.23,1,0.32,1)]"
                  style={{ transform: active ? "scaleX(1)" : "scaleX(0)" }}
                />
              </button>
            );
          })}
        </div>
      </div>

      <p className="mt-3 text-[13px] text-[#f7f5ea]/56 min-h-[20px]">{current.caption}</p>
    </div>
  );
}

const ATMOSPHERES = [
  {
    id: "night_lencois",
    title: "Lençóis sob o Luar",
    period: "Noite · 18h–06h",
    src: "/images/wallpapers/night_lencois.webp",
  },
  {
    id: "night_spiral",
    title: "Espiral Petróleo",
    period: "Noite · Arquitetônico",
    src: "/images/wallpapers/night_spiral.webp",
  },
  {
    id: "night_ginkgo",
    title: "Ginkgo ao Luar",
    period: "Noite · Orgânico",
    src: "/images/wallpapers/night_ginkgo.webp",
  },
  {
    id: "day_ribbon_lime",
    title: "Onda Cristalina",
    period: "Dia · 06h–18h",
    src: "/images/wallpapers/day_ribbon_lime.webp",
  },
] as const;

export function AtmosphereGallery() {
  const [selected, setSelected] = useState(0);
  const current = ATMOSPHERES[selected];

  return (
    <div className="grid gap-10 lg:grid-cols-[0.82fr_1.18fr] items-end">
      <div className="space-y-6">
        <div className="wihub-kicker">
          <span className="wihub-dot" />
          <span>Atmosfera Dia & Noite</span>
        </div>

        <h2 className="wihub-heading text-[28px] sm:text-[36px] font-bold text-[#f7f5ea]">
          Respira com a luz da sua sala.
        </h2>

        <p className="text-[15px] leading-[1.65] text-[#f7f5ea]/64">
          Nada de grades poluídas ou anúncios piscando. O WiHub alterna automaticamente entre
          fotografias claras durante o dia e tons profundos à noite — ou aceita qualquer foto sua
          enviada pelo celular.
        </p>

        {/* Lista editorial limpa separada por hairlines (sem caixas) */}
        <div className="pt-2 divide-y divide-[#f7f5ea]/10 border-y border-[#f7f5ea]/10">
          {ATMOSPHERES.map((item, idx) => {
            const isCurrent = idx === selected;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => setSelected(idx)}
                className="w-full py-3.5 flex items-center justify-between text-left cursor-pointer group"
              >
                <span
                  className={`text-[14.5px] font-medium transition-colors ${
                    isCurrent ? "text-[#ddf477]" : "text-[#f7f5ea]/72 group-hover:text-[#f7f5ea]"
                  }`}
                >
                  {item.title}
                </span>
                <span className="text-[12px] text-[#f7f5ea]/40">{item.period}</span>
              </button>
            );
          })}
        </div>
      </div>

      {/* Preview fotográfico aberto sem borda de card */}
      <div className="relative aspect-[16/9] overflow-hidden rounded-[12px] bg-[#0a1214]">
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img
          key={current.src}
          src={current.src}
          alt={current.title}
          className="h-full w-full object-cover wihub-art-enter"
        />
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 bg-gradient-to-t from-[#060a0c]/80 via-transparent to-transparent"
        />
        <div className="absolute bottom-4 left-5 right-5 flex items-baseline justify-between text-xs text-[#f7f5ea]/75">
          <span className="font-medium text-[#f7f5ea]">{current.title}</span>
          <span className="text-[#f7f5ea]/55">{current.period}</span>
        </div>
      </div>
    </div>
  );
}
