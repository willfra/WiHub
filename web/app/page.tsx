import Link from "next/link";
import QRCode from "qrcode";
import { getAppBaseUrl } from "@/lib/db";

export const dynamic = "force-dynamic";

function QrMiniIcon({ className = "h-4 w-4" }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.1" className={className}>
      <rect x="3" y="3" width="7" height="7" rx="1.2" />
      <rect x="14" y="3" width="7" height="7" rx="1.2" />
      <rect x="3" y="14" width="7" height="7" rx="1.2" />
      <path strokeLinecap="round" d="M14 14h3v3h-3zM19 14h2M14 19h2M19 19h2v2h-2z" />
    </svg>
  );
}

export default async function HomePage() {
  const activateUrl = `${getAppBaseUrl()}/ativar`;
  const qrDataUrl = await QRCode.toDataURL(activateUrl, {
    width: 240,
    margin: 1,
    color: {
      dark: "#071211",
      light: "#f7f5ea",
    },
  });

  return (
    <div className="relative overflow-x-clip">
      {/* Onda orgânica 3D Lima no canto superior direito (atrás da TV) */}
      <svg
        aria-hidden="true"
        viewBox="0 0 640 540"
        fill="none"
        className="pointer-events-none absolute -top-28 -right-24 w-[440px] sm:w-[560px] lg:w-[640px] opacity-95 select-none"
      >
        <defs>
          <linearGradient id="wihubHeroLimeRibbon" x1="80" y1="40" x2="540" y2="460" gradientUnits="userSpaceOnUse">
            <stop offset="0%" stopColor="#ddf477" />
            <stop offset="52%" stopColor="#a8de4c" />
            <stop offset="100%" stopColor="#1b5848" stopOpacity="0.2" />
          </linearGradient>
          <filter id="wihubRibbonGlow" x="-20%" y="-20%" width="140%" height="140%">
            <feGaussianBlur stdDeviation="24" result="blur" />
            <feMerge>
              <feMergeNode in="blur" />
              <feMergeNode in="SourceGraphic" />
            </feMerge>
          </filter>
        </defs>
        <path
          d="M270 -60C220 95 360 155 465 110C555 72 625 130 615 245C604 370 480 415 355 410C225 405 170 475 190 540"
          stroke="url(#wihubHeroLimeRibbon)"
          strokeWidth="92"
          strokeLinecap="round"
          filter="url(#wihubRibbonGlow)"
          opacity="0.88"
        />
      </svg>

      {/* ================= HERO ================= */}
      <section className="relative mx-auto max-w-[1120px] px-5 pt-6 pb-16 sm:px-8 lg:pt-12 lg:pb-24">
        <div className="grid items-center gap-12 lg:grid-cols-[0.94fr_1.12fr] lg:gap-10">
          {/* Coluna Esquerda: Headline, subtítulo, CTAs e selo de confiança */}
          <div className="relative z-10">
            <h1 className="text-[36px] sm:text-[44px] lg:text-[48px] font-extrabold leading-[1.08] tracking-[-0.03em] text-[#f7f5ea]">
              Filmes, séries,
              <br />
              estreias e TV ao vivo
              <br />
              em uma tela inicial
              <br />
              <span className="text-[#ddf477]">leve para sua Android TV.</span>
            </h1>

            <p className="mt-5 max-w-[435px] text-[15px] leading-[1.62] text-[#f7f5ea]/75">
              Comece grátis por 30 dias sem cadastrar cartão. Depois, você escolhe quanto deseja
              contribuir por mês — qualquer valor a partir de{" "}
              <strong className="font-semibold text-[#f7f5ea]">R$ 1,00</strong> via PIX ou Cartão.
            </p>

            <div className="mt-7 flex flex-wrap items-center gap-3.5">
              <Link
                href="/ativar"
                className="wihub-btn-primary inline-flex items-center justify-center gap-2.5 px-6 py-3.5 text-[14.5px]"
              >
                <QrMiniIcon className="h-[18px] w-[18px]" />
                <span>Ativar minha TV</span>
              </Link>

              <Link
                href="/entrar"
                className="wihub-btn-ghost inline-flex items-center justify-center px-6 py-3.5 text-[14.5px] font-medium"
              >
                Criar conta ou entrar
              </Link>
            </div>

            <div className="mt-5 flex items-center gap-2 text-[12.5px] text-[#f7f5ea]/65">
              <svg viewBox="0 0 24 24" fill="none" stroke="#ddf477" strokeWidth="1.9" className="h-4 w-4 shrink-0">
                <path
                  strokeLinecap="round"
                  strokeLinejoin="round"
                  d="M12 3 4.5 6v5.5c0 4.6 3.1 8.6 7.5 9.8 4.4-1.2 7.5-5.2 7.5-9.8V6L12 3Z"
                />
                <path strokeLinecap="round" strokeLinejoin="round" d="m9.2 12.1 2 2 3.8-4" />
              </svg>
              <span>1 mês grátis na 1ª instalação · Até 3 TVs por conta</span>
            </div>
          </div>

          {/* Coluna Direita: Mockup realista da Smart TV com o screenshot oficial da Home */}
          <div className="relative z-10">
            {/* Brilho verde-petróleo difuso sob a TV */}
            <div
              aria-hidden="true"
              className="pointer-events-none absolute -inset-6 rounded-full bg-radial from-[#1e5c4d]/40 via-[#0d2824]/15 to-transparent blur-2xl"
            />

            <div className="relative mx-auto max-w-[600px]">
              {/* Moldura metálica ultrafina da TV */}
              <div className="wihub-tv-frame relative rounded-[16px] p-[7px] sm:p-[9px]">
                <div className="relative overflow-hidden rounded-[9px] bg-[#060f0e] aspect-[16/9]">
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img
                    src="/images/tv-home-launcher.png"
                    alt="Tela inicial do WiHub na Android TV"
                    className="h-full w-full object-cover block"
                  />
                  {/* Reflexo vítreo diagonal muito sutil */}
                  <div
                    aria-hidden="true"
                    className="pointer-events-none absolute inset-0 bg-gradient-to-tr from-transparent via-white/[0.025] to-white/[0.07]"
                  />
                </div>
                {/* Indicador LED sutil na base */}
                <div className="mx-auto mt-1 h-[2.5px] w-7 rounded-full bg-[#f7f5ea]/25" />
              </div>

              {/* Pés duplos metálicos em V + sombra realista */}
              <svg viewBox="0 0 600 42" fill="none" className="mx-auto -mt-[2px] w-[92%] select-none">
                <ellipse cx="300" cy="34" rx="255" ry="7" fill="rgba(0,0,0,0.62)" />
                <path d="M96 2L62 31H76L108 4H96Z" fill="url(#tvLegGrad)" />
                <path d="M504 2L538 31H524L492 4H504Z" fill="url(#tvLegGrad)" />
                <defs>
                  <linearGradient id="tvLegGrad" x1="0" y1="2" x2="0" y2="31" gradientUnits="userSpaceOnUse">
                    <stop offset="0%" stopColor="#3b4644" />
                    <stop offset="100%" stopColor="#141a19" />
                  </linearGradient>
                </defs>
              </svg>
            </div>
          </div>
        </div>
      </section>

      {/* ================= 3 PASSOS / PILARES ================= */}
      <section className="relative mx-auto max-w-[1120px] px-5 py-8 sm:px-8 lg:py-12">
        <div className="grid gap-8 md:grid-cols-3 lg:gap-9">
          {/* Pilar 1: Sem digitar na TV */}
          <div className="flex flex-col">
            <div className="flex items-center gap-3">
              <span className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-[#ddf477]/75 bg-[#ddf477]/10 text-sm font-extrabold text-[#ddf477]">
                1
              </span>
              <h2 className="text-[20px] font-extrabold tracking-tight text-[#f7f5ea]">
                Sem digitar <span className="text-[#ddf477]">na TV</span>
              </h2>
            </div>

            <p className="mt-3 text-[13.5px] leading-[1.6] text-[#f7f5ea]/70">
              Escaneie o QR Code na TV com o celular, entre com Google ou código por e-mail e defina
              sua cidade e papel de parede em segundos.
            </p>

            {/* Cartão visual: TV com QR ao fundo + Celular "TV ativada!" */}
            <div className="relative mt-5 h-[196px] overflow-hidden rounded-[20px] border border-[#f7f5ea]/10 bg-gradient-to-br from-[#132928] via-[#0c1a19] to-[#081211]">
              {/* TV desfocada ao fundo com QR */}
              <div className="absolute left-3 top-4 h-[126px] w-[72%] rounded-xl border border-white/10 bg-[#0b191d]/90 p-3 shadow-lg">
                <div className="flex items-center gap-3 h-full">
                  <div className="h-[74px] w-[74px] shrink-0 rounded-lg bg-[#f7f5ea]/85 p-1.5 blur-[0.7px] opacity-85">
                    {/* eslint-disable-next-line @next/next/no-img-element */}
                    <img src={qrDataUrl} alt="" className="h-full w-full" />
                  </div>
                  <div className="space-y-2 opacity-45">
                    <div className="h-2.5 w-20 rounded bg-white/50" />
                    <div className="h-2 w-24 rounded bg-white/30" />
                    <div className="h-3.5 w-16 rounded bg-[#ddf477]/70" />
                  </div>
                </div>
              </div>

              {/* Celular em primeiro plano confirmando ativação */}
              <div className="wihub-phone-frame absolute right-5 -bottom-6 w-[114px] rotate-[-10deg] rounded-[20px] p-[4px]">
                <div className="flex flex-col items-center rounded-[16px] bg-gradient-to-b from-[#0d1f1d] to-[#06100f] px-3 pt-4 pb-8 text-center">
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src="/images/wihub-mark.webp" alt="" className="h-6 w-auto" />
                  <div className="mt-3 flex h-8 w-8 items-center justify-center rounded-full bg-[#f7f5ea] text-[#081413] shadow-md">
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="3.2" className="h-4 w-4">
                      <path strokeLinecap="round" strokeLinejoin="round" d="m5 13 4 4L19 7" />
                    </svg>
                  </div>
                  <span className="mt-2 text-[10.5px] font-bold text-[#f7f5ea]">TV ativada!</span>
                </div>
              </div>

              {/* Faíscas lima de celebração */}
              <svg viewBox="0 0 36 36" fill="none" className="absolute right-2.5 top-9 h-7 w-7">
                <path d="M6 12L14 6" stroke="#ddf477" strokeWidth="2.4" strokeLinecap="round" />
                <path d="M12 20L24 17" stroke="#ddf477" strokeWidth="2.4" strokeLinecap="round" />
                <path d="M14 28L23 30" stroke="#ddf477" strokeWidth="2.4" strokeLinecap="round" />
              </svg>
            </div>
          </div>

          {/* Pilar 2: Preço justo de verdade */}
          <div className="flex flex-col">
            <div className="flex items-center gap-3">
              <span className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-[#ddf477]/75 bg-[#ddf477]/10 text-sm font-extrabold text-[#ddf477]">
                2
              </span>
              <h2 className="text-[20px] font-extrabold tracking-tight text-[#f7f5ea]">
                Preço justo <span className="text-[#ddf477]">de verdade</span>
              </h2>
            </div>

            <p className="mt-3 text-[13.5px] leading-[1.6] text-[#f7f5ea]/70">
              Sem planos abusivos. Após os 30 dias grátis, apoie com o valor que fizer sentido para
              você a partir de R$ 1,00 via PIX ou Cartão.
            </p>

            {/* Cartão visual: Vidro "A partir de R$ 1,00 por mês" + PIX / Visa / Mastercard */}
            <div className="relative mt-5 flex h-[196px] items-center justify-center overflow-hidden rounded-[20px] border border-[#f7f5ea]/10 bg-gradient-to-b from-[#16201f] via-[#131d1b] to-[#26231a] p-4">
              {/* Horizonte quente sutil */}
              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-x-0 bottom-0 h-20 bg-gradient-to-t from-[#5e4d34]/40 via-[#383327]/20 to-transparent"
              />

              <div className="relative z-10 flex items-stretch gap-2.5">
                <div className="flex flex-col justify-center rounded-2xl border border-white/15 bg-white/[0.08] px-5 py-4 backdrop-blur-md shadow-xl">
                  <span className="text-[11px] font-medium text-[#f7f5ea]/70">A partir de</span>
                  <span className="mt-1 text-[30px] font-black leading-none tracking-tight text-[#f7f5ea]">
                    <span className="text-[17px] font-bold mr-1">R$</span>1,00
                  </span>
                  <span className="mt-1.5 text-[11px] font-medium text-[#f7f5ea]/65">por mês</span>
                </div>

                <div className="flex flex-col items-center justify-center gap-3 rounded-2xl border border-white/10 bg-[#081211]/88 px-3.5 py-3 shadow-xl">
                  {/* Ícone PIX */}
                  <svg viewBox="0 0 32 32" className="h-6 w-6" fill="#32BCAD" aria-label="PIX">
                    <path d="M16 3.5a3.2 3.2 0 0 1 2.26.94l4.15 4.15-3.22 3.22a4.5 4.5 0 0 1-6.38 0L9.59 8.59l4.15-4.15A3.2 3.2 0 0 1 16 3.5Zm-7.41 6.09 3.22 3.22a4.5 4.5 0 0 1 0 6.38l-3.22 3.22-4.15-4.15a3.2 3.2 0 0 1 0-4.52l4.15-4.15Zm14.82 0 4.15 4.15a3.2 3.2 0 0 1 0 4.52l-4.15 4.15-3.22-3.22a4.5 4.5 0 0 1 0-6.38l3.22-3.22ZM19.19 20.19l3.22 3.22-4.15 4.15a3.2 3.2 0 0 1-4.52 0l-4.15-4.15 3.22-3.22a4.5 4.5 0 0 1 6.38 0Z" />
                  </svg>

                  {/* VISA */}
                  <span className="text-[11px] font-black italic tracking-wider text-[#f7f5ea]/90">
                    VISA
                  </span>

                  {/* Mastercard */}
                  <svg viewBox="0 0 36 22" className="h-4 w-7" aria-label="Cartão">
                    <circle cx="13" cy="11" r="8.5" fill="#EB001B" />
                    <circle cx="23" cy="11" r="8.5" fill="#F79E1B" fillOpacity="0.9" />
                  </svg>
                </div>
              </div>
            </div>
          </div>

          {/* Pilar 3: Sua TV nunca trava */}
          <div className="flex flex-col">
            <div className="flex items-center gap-3">
              <span className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-[#ddf477]/75 bg-[#ddf477]/10 text-sm font-extrabold text-[#ddf477]">
                3
              </span>
              <h2 className="text-[20px] font-extrabold tracking-tight text-[#f7f5ea]">
                Sua TV <span className="text-[#ddf477]">nunca trava</span>
              </h2>
            </div>

            <p className="mt-3 text-[13.5px] leading-[1.6] text-[#f7f5ea]/70">
              Mesmo se esquecer de renovar, você tem 7 dias de aviso amigável e sua tela inicial com
              apps e entradas HDMI continua 100% livre.
            </p>

            {/* Cartão visual: Tela da TV com Apps + selo "Sempre livre" */}
            <div className="relative mt-5 flex h-[196px] flex-col items-center justify-center overflow-hidden rounded-[20px] border border-[#f7f5ea]/10 bg-gradient-to-br from-[#141724] via-[#0d141b] to-[#081010] px-5">
              {/* Moldura interna sutil da TV */}
              <div className="w-full rounded-2xl border border-white/10 bg-[#0d151d]/85 px-4 py-5 shadow-inner">
                <div className="flex items-center justify-center gap-3">
                  {/* App Vídeo */}
                  <div className="flex h-12 w-14 items-center justify-center rounded-xl bg-[#f7f5ea] shadow-md">
                    <div className="flex h-7 w-9 items-center justify-center rounded-md bg-[#ff1e1e]">
                      <svg viewBox="0 0 24 24" fill="white" className="h-3.5 w-3.5 ml-0.5">
                        <path d="M8 5v14l11-7z" />
                      </svg>
                    </div>
                  </div>

                  {/* App Loja */}
                  <div className="flex h-12 w-14 items-center justify-center rounded-xl bg-[#f7f5ea] shadow-md">
                    <svg viewBox="0 0 24 24" className="h-7 w-7">
                      <path d="M4 3.5v17l9.2-8.5L4 3.5Z" fill="#00C853" />
                      <path d="M13.2 12 4 3.5l12.4 6.7-3.2 1.8Z" fill="#29B6F6" />
                      <path d="M13.2 12 4 20.5l12.4-6.7-3.2-1.8Z" fill="#FF5252" />
                      <path d="M16.4 10.2 20 12l-3.6 1.8L13.2 12l3.2-1.8Z" fill="#FFD600" />
                    </svg>
                  </div>

                  {/* Mais apps */}
                  <div className="flex h-12 w-14 items-center justify-center rounded-xl border border-white/10 bg-[#23323b] text-2xl font-light text-[#f7f5ea]/80 shadow-md">
                    +
                  </div>
                </div>

                <div className="mt-4 flex items-center justify-center gap-2">
                  <span className="flex h-5 w-5 items-center justify-center rounded-full bg-[#ddf477] text-[#081413]">
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="3.2" className="h-3 w-3">
                      <path strokeLinecap="round" strokeLinejoin="round" d="m5 13 4 4L19 7" />
                    </svg>
                  </span>
                  <span className="text-[14px] font-bold text-[#f7f5ea]">Sempre livre</span>
                </div>
              </div>
            </div>
          </div>
        </div>
      </section>

      {/* ================= BANNER CTA INFERIOR ================= */}
      <section className="relative mx-auto max-w-[1120px] px-5 pt-10 pb-8 sm:px-8 lg:pt-14">
        <div className="relative overflow-hidden rounded-[28px] border border-[#f7f5ea]/12 bg-gradient-to-br from-[#0e2220]/95 via-[#0a1716]/95 to-[#06100f]/95 px-7 py-9 sm:px-11 sm:py-11 shadow-[0_28px_70px_-20px_rgba(0,0,0,0.8)]">
          {/* Curvas orgânicas internas verde-lima */}
          <div
            aria-hidden="true"
            className="pointer-events-none absolute left-[42%] -bottom-24 h-72 w-72 rounded-full bg-[#3f7a44]/35 blur-3xl"
          />
          <svg
            aria-hidden="true"
            viewBox="0 0 500 320"
            fill="none"
            className="pointer-events-none absolute left-[34%] bottom-0 h-full w-[440px] opacity-55"
          >
            <path
              d="M40 320C95 190 215 170 300 235C360 280 430 230 470 110"
              stroke="url(#ctaWaveGrad)"
              strokeWidth="72"
              strokeLinecap="round"
            />
            <defs>
              <linearGradient id="ctaWaveGrad" x1="40" y1="320" x2="470" y2="110" gradientUnits="userSpaceOnUse">
                <stop offset="0%" stopColor="#1b5446" />
                <stop offset="65%" stopColor="#6ea83b" />
                <stop offset="100%" stopColor="#ddf477" stopOpacity="0.25" />
              </linearGradient>
            </defs>
          </svg>

          <div className="relative z-10 grid items-center gap-9 lg:grid-cols-[1.12fr_auto_auto]">
            {/* Esquerda: Título + subtítulo + botão */}
            <div>
              <h2 className="text-[28px] sm:text-[34px] font-extrabold leading-[1.12] tracking-[-0.025em] text-[#f7f5ea]">
                Ative agora e aproveite
                <br />
                tudo o que a <span className="text-[#ddf477]">WiHub</span> tem
                <br />
                para você.
              </h2>

              <p className="mt-3.5 text-[15px] text-[#f7f5ea]/70">
                É rápido, simples e gratuito por 30 dias.
              </p>

              <Link
                href="/ativar"
                className="wihub-btn-primary mt-7 inline-flex items-center gap-2.5 px-6 py-3.5 text-[14.5px]"
              >
                <QrMiniIcon className="h-[18px] w-[18px]" />
                <span>Ativar minha TV</span>
              </Link>
            </div>

            {/* Centro: Celular inclinado com marca WiHub */}
            <div className="mx-auto hidden sm:block">
              <div className="wihub-phone-frame relative w-[184px] -rotate-[5deg] rounded-[30px] p-[6px]">
                <div className="relative overflow-hidden rounded-[24px] bg-gradient-to-b from-[#0b1b19] via-[#081413] to-[#112a21] px-5 pt-4 pb-10 min-h-[256px] flex flex-col items-center justify-center">
                  {/* Dynamic Island */}
                  <div className="absolute top-2.5 h-3.5 w-14 rounded-full bg-black/90" />

                  {/* Onda lima no fundo da tela do celular */}
                  <svg
                    aria-hidden="true"
                    viewBox="0 0 200 110"
                    fill="none"
                    className="pointer-events-none absolute inset-x-0 bottom-0 w-full"
                  >
                    <path
                      d="M-15 110C25 45 78 30 120 75C150 105 185 88 215 48V115H-15V110Z"
                      fill="url(#phoneScreenWave)"
                    />
                    <defs>
                      <linearGradient id="phoneScreenWave" x1="0" y1="30" x2="200" y2="110" gradientUnits="userSpaceOnUse">
                        <stop offset="0%" stopColor="#9ed94a" stopOpacity="0.85" />
                        <stop offset="100%" stopColor="#173e34" stopOpacity="0.65" />
                      </linearGradient>
                    </defs>
                  </svg>

                  <div className="relative z-10 flex flex-col items-center -mt-5">
                    {/* eslint-disable-next-line @next/next/no-img-element */}
                    <img src="/images/wihub-mark.webp" alt="WiHub" className="h-11 w-auto" />
                    <span className="mt-2.5 text-[18px] font-extrabold tracking-tight text-[#f7f5ea]">
                      WiHub
                    </span>
                  </div>
                </div>
              </div>
            </div>

            {/* Direita: Painel QR Code funcional */}
            <div className="relative mx-auto lg:mx-0">
              {/* Faíscas lima no canto superior direito */}
              <svg viewBox="0 0 36 36" fill="none" className="absolute -right-4 -top-4 h-8 w-8">
                <path d="M6 16L13 5" stroke="#ddf477" strokeWidth="2.4" strokeLinecap="round" />
                <path d="M14 21L26 15" stroke="#ddf477" strokeWidth="2.4" strokeLinecap="round" />
                <path d="M18 28L29 29" stroke="#ddf477" strokeWidth="2.4" strokeLinecap="round" />
              </svg>

              <Link
                href="/ativar"
                className="group block w-[212px] rounded-2xl border border-[#f7f5ea]/10 bg-[#06100f]/80 p-4 text-center backdrop-blur-md transition hover:border-[#ddf477]/45"
              >
                <div className="mx-auto w-[144px] overflow-hidden rounded-xl bg-[#f7f5ea] p-2 shadow-lg transition-transform duration-200 group-hover:scale-[1.03]">
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img
                    src={qrDataUrl}
                    alt="QR Code para ativar sua TV no WiHub"
                    className="h-full w-full block"
                  />
                </div>
                <p className="mt-3 text-[12px] leading-snug text-[#f7f5ea]/75">
                  Aponte a câmera do seu celular para o QR Code da TV
                </p>
              </Link>
            </div>
          </div>
        </div>
      </section>
    </div>
  );
}
