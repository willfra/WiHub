import Link from "next/link";
import QRCode from "qrcode";
import { getAppBaseUrl } from "@/lib/db";
import { Reveal } from "@/components/MotionPrimitives";
import { AtmosphereGallery, HomeTvShowcase } from "@/components/HomeStageClient";

export const dynamic = "force-dynamic";

export default async function HomePage() {
  const activateUrl = `${getAppBaseUrl()}/ativar`;
  const qrDataUrl = await QRCode.toDataURL(activateUrl, {
    width: 240,
    margin: 1,
    color: {
      dark: "#060a0c",
      light: "#f7f5ea",
    },
  });

  return (
    <div className="relative">
      {/* Fotografia real do WiHub suavemente dissolvida ao fundo (zero neon, zero formas artificiais) */}
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-x-0 top-0 h-[680px] overflow-hidden opacity-32"
      >
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img
          src="/images/wallpapers/night_spiral.webp"
          alt=""
          className="h-full w-full object-cover object-right-top wihub-feather-ambient"
        />
      </div>

      {/* ================= 1. DOBRA INICIAL ================= */}
      <section className="relative mx-auto max-w-[1160px] px-6 pt-8 pb-20 sm:px-10 lg:pt-14 lg:pb-28">
        <div className="grid items-start gap-12 lg:grid-cols-[0.88fr_1.12fr] lg:gap-14">
          {/* Texto e chamada principal */}
          <div className="pt-2 lg:pt-6">
            <div className="wihub-kicker wihub-enter-1">
              <span className="wihub-dot" />
              <span>Android TV · 30 dias grátis sem cartão</span>
            </div>

            <h1 className="wihub-display wihub-enter-2 mt-5 text-[36px] sm:text-[46px] lg:text-[50px] font-bold text-[#f7f5ea]">
              Filmes, séries, estreias e TV ao vivo em uma tela inicial{" "}
              <span className="text-[#ddf477]">leve de verdade.</span>
            </h1>

            <p className="wihub-enter-3 mt-6 max-w-[440px] text-[15.5px] leading-[1.65] text-[#f7f5ea]/66">
              Um mês inteiro livre na primeira instalação. Depois, sem mensalidade imposta: você
              apoia com o valor que fizer sentido para você, a partir de{" "}
              <strong className="font-semibold text-[#f7f5ea]">R$ 1,00</strong> via PIX ou Cartão.
            </p>

            <div className="wihub-enter-4 mt-8 flex flex-wrap items-center gap-6">
              <Link href="/ativar" className="wihub-btn-primary px-6 py-3.5 text-[14.5px]">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" className="h-[18px] w-[18px]">
                  <rect x="3" y="3" width="7" height="7" rx="1" />
                  <rect x="14" y="3" width="7" height="7" rx="1" />
                  <rect x="3" y="14" width="7" height="7" rx="1" />
                  <path strokeLinecap="round" d="M14 14h3v3h-3zM19 14h2M14 19h2M19 19h2v2h-2z" />
                </svg>
                <span>Ativar minha TV</span>
              </Link>

              <Link href="/entrar" className="wihub-link-arrow text-[14.5px]">
                <span>Entrar na minha conta</span>
                <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                  <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
                </svg>
              </Link>
            </div>

            {/* Fatos objetivos em linha editorial aberta (sem ícones enfeitados, sem pílulas) */}
            <dl className="wihub-enter-4 mt-11 grid grid-cols-2 gap-6 border-t border-[#f7f5ea]/10 pt-6 max-w-[420px]">
              <div>
                <dt className="wihub-tabular text-[20px] font-bold text-[#f7f5ea]">Até 3 TVs</dt>
                <dd className="mt-0.5 text-[12.5px] text-[#f7f5ea]/50">sincronizadas na mesma conta</dd>
              </div>
              <div>
                <dt className="wihub-tabular text-[20px] font-bold text-[#f7f5ea]">100% livre</dt>
                <dd className="mt-0.5 text-[12.5px] text-[#f7f5ea]/50">nos seus apps e entradas HDMI</dd>
              </div>
            </dl>
          </div>

          {/* Palco interativo da TV com troca real entre as 4 telas do WiHub */}
          <div className="wihub-enter-3">
            <HomeTvShowcase />
          </div>
        </div>
      </section>

      {/* ================= 2. TRÊS DECISÕES DE PRODUTO (SEM CAIXAS) ================= */}
      <section className="mx-auto max-w-[1160px] px-6 py-16 sm:px-10 lg:py-24 border-t border-[#f7f5ea]/10">
        <Reveal>
          <div className="grid gap-12 md:grid-cols-3 md:gap-0 md:divide-x md:divide-[#f7f5ea]/10">
            <div className="md:pr-10">
              <span className="wihub-tabular text-[12px] font-semibold tracking-[0.14em] text-[#ddf477]">
                01
              </span>
              <h2 className="wihub-heading mt-3 text-[22px] font-bold text-[#f7f5ea]">
                Zero digitação no controle
              </h2>
              <p className="mt-3 text-[14.5px] leading-[1.65] text-[#f7f5ea]/64">
                Escaneie o QR Code exibido na TV, entre com Google ou código por e-mail e defina
                sua cidade do clima e papel de parede em segundos pelo celular.
              </p>
              <p className="mt-5 text-[12.5px] font-medium text-[#f7f5ea]/42">
                Pareamento instantâneo via código WIH-XXXX
              </p>
            </div>

            <div className="md:px-10">
              <span className="wihub-tabular text-[12px] font-semibold tracking-[0.14em] text-[#ddf477]">
                02
              </span>
              <h2 className="wihub-heading mt-3 text-[22px] font-bold text-[#f7f5ea]">
                Valor aberto, transparência real
              </h2>
              <p className="mt-3 text-[14.5px] leading-[1.65] text-[#f7f5ea]/64">
                Não existem botões de preço sugerido nem pacotes confusos. Mostramos seu uso real
                dos últimos 30 dias e você decide quanto contribuir a partir de R$ 1,00.
              </p>
              <p className="mt-5 text-[12.5px] font-medium text-[#f7f5ea]/42">
                PIX imediato · Cartão avulso ou renovação opcional
              </p>
            </div>

            <div className="md:pl-10">
              <span className="wihub-tabular text-[12px] font-semibold tracking-[0.14em] text-[#ddf477]">
                03
              </span>
              <h2 className="wihub-heading mt-3 text-[22px] font-bold text-[#f7f5ea]">
                Sua TV nunca trava
              </h2>
              <p className="mt-3 text-[14.5px] leading-[1.65] text-[#f7f5ea]/64">
                Se esquecer de renovar, você ainda conta com 7 dias de aviso discreto. Mesmo depois
                disso, seus aplicativos instalados, clima e entradas HDMI continuam livres para sempre.
              </p>
              <p className="mt-5 text-[12.5px] font-medium text-[#f7f5ea]/42">
                Validação criptográfica offline por até 72 horas
              </p>
            </div>
          </div>
        </Reveal>
      </section>

      {/* ================= 3. GALERIA DIA & NOITE ================= */}
      <section className="mx-auto max-w-[1160px] px-6 py-16 sm:px-10 lg:py-24 border-t border-[#f7f5ea]/10">
        <Reveal>
          <AtmosphereGallery />
        </Reveal>
      </section>

      {/* ================= 4. HORIZONTE FINAL DE ATIVAÇÃO (SEM BANNER ENCAIXOTADO) ================= */}
      <section className="relative overflow-hidden py-20 lg:py-28 border-t border-[#f7f5ea]/10">
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 opacity-38 wihub-feather-horizon"
        >
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img
            src="/images/wallpapers/night_coast.webp"
            alt=""
            className="h-full w-full object-cover"
          />
          <div className="absolute inset-0 bg-gradient-to-r from-[#060a0c] via-[#060a0c]/75 to-[#060a0c]/50" />
        </div>

        <Reveal className="relative z-10 mx-auto max-w-[1160px] px-6 sm:px-10">
          <div className="flex flex-col items-start justify-between gap-12 md:flex-row md:items-center">
            <div className="max-w-[520px]">
              <div className="wihub-kicker">
                <span className="wihub-dot" />
                <span>Comece agora</span>
              </div>
              <h2 className="wihub-heading mt-4 text-[30px] sm:text-[38px] font-bold text-[#f7f5ea]">
                Abra o WiHub na TV e conecte em menos de um minuto.
              </h2>
              <p className="mt-3 text-[15px] leading-[1.6] text-[#f7f5ea]/66">
                Já está com o código <strong className="text-[#f7f5ea] font-semibold">WIH-XXXX</strong>{" "}
                aberto na tela da sala? Continue direto pelo botão abaixo ou aponte a câmera do celular.
              </p>
              <div className="mt-7 flex flex-wrap items-center gap-6">
                <Link href="/ativar" className="wihub-btn-primary px-6 py-3.5 text-[14.5px]">
                  Digitar código da TV
                </Link>
                <Link href="/apoiar" className="wihub-link-arrow text-[14px]">
                  <span>Conhecer o apoio mensal</span>
                  <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                    <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
                  </svg>
                </Link>
              </div>
            </div>

            {/* QR Code limpo, sem caixa externa em volta */}
            <Link href="/ativar" className="group flex items-center gap-5">
              <div className="h-[132px] w-[132px] shrink-0 overflow-hidden rounded-[12px] bg-[#f7f5ea] p-2 transition-transform duration-200 ease-[cubic-bezier(0.23,1,0.32,1)] group-hover:scale-[1.03]">
                {/* eslint-disable-next-line @next/next/no-img-element */}
                <img
                  src={qrDataUrl}
                  alt="QR Code para abrir a página de ativação do WiHub"
                  className="h-full w-full block"
                />
              </div>
              <div className="max-w-[160px] space-y-1">
                <p className="text-[13px] font-semibold text-[#f7f5ea]">Ativar pelo celular</p>
                <p className="text-[12px] leading-relaxed text-[#f7f5ea]/52">
                  Escaneie para abrir a ativação direto no navegador do telefone.
                </p>
              </div>
            </Link>
          </div>
        </Reveal>
      </section>
    </div>
  );
}
