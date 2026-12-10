"use client";

import { useState } from "react";
import Link from "next/link";

const FAQ_ITEMS = [
  {
    q: "Como ativo o WiHub na minha Android TV?",
    a: "Ao abrir o WiHub na TV pela primeira vez, um QR Code e um código no formato WIH-1234 aparecem na tela. Aponte a câmera do celular (ou abra /ativar), entre com Google ou código por e-mail, escolha sua cidade e papel de parede e toque em Conectar TV.",
  },
  {
    q: "Como funcionam os 30 dias grátis e o apoio mensal?",
    a: "A primeira instalação libera 30 dias completos sem pedir cartão. Após esse prazo, você ainda tem 7 dias de aviso discreto na TV. Para renovar por +30 dias, você escolhe livremente qualquer valor a partir de R$ 1,00 via PIX ou Cartão (se apoiar antes de vencer, os dias acumulam).",
  },
  {
    q: "Quantas TVs posso usar na mesma conta?",
    a: "Até 3 TVs simultaneamente na mesma conta (por exemplo: sala, quarto e casa de praia). Você pode desvincular uma TV antiga com um clique em Minha conta ou durante a própria ativação.",
  },
  {
    q: "Se o período vencer ou a internet cair, minha TV trava?",
    a: "Nunca. Primeiro, o app possui validação criptográfica offline por até 72 horas para quedas temporárias de internet. Segundo, mesmo após o fim dos 7 dias de carência, toda a Página 1 (papel de parede, relógio, clima, entradas HDMI/consoles e todos os seus aplicativos instalados) continua 100% livre.",
  },
  {
    q: "Como cancelo a renovação automática no cartão?",
    a: "Se você ativou opcionalmente a renovação automática (disponível para valores a partir de R$ 5,00), basta entrar em Minha conta e clicar em Cancelar renovação. Não há multa nem burocracia, e os dias já pagos permanecem ativos até o fim do ciclo.",
  },
];

export default function AjudaPage() {
  const [openIdx, setOpenIdx] = useState<number>(0);

  return (
    <div className="mx-auto max-w-[1040px] px-6 py-12 sm:px-10 lg:py-16">
      <div className="grid gap-12 lg:grid-cols-[300px_1fr] lg:gap-16 items-start">
        {/* Coluna esquerda fixa */}
        <div className="lg:sticky lg:top-24 space-y-5 wihub-enter-1">
          <div className="wihub-kicker">
            <span className="wihub-dot" />
            <span>Central de ajuda</span>
          </div>
          <h1 className="wihub-heading text-[32px] sm:text-[36px] font-bold text-[#f7f5ea]">
            Dúvidas frequentes
          </h1>
          <p className="text-[14.5px] leading-[1.6] text-[#f7f5ea]/60">
            Respostas diretas sobre pareamento, período gratuito, privacidade e funcionamento
            offline na sua Android TV.
          </p>
          <div className="pt-2 flex flex-col items-start gap-3">
            <Link href="/ativar" className="wihub-link-arrow text-[14px]">
              <span>Ativar uma TV agora</span>
              <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
              </svg>
            </Link>
            <Link href="/conta" className="wihub-link-arrow text-[14px]">
              <span>Gerenciar minha conta</span>
              <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
              </svg>
            </Link>
          </div>
        </div>

        {/* Acordeão aberto separado apenas por hairlines (ZERO caixas) */}
        <div className="divide-y divide-[#f7f5ea]/10 border-y border-[#f7f5ea]/10 wihub-enter-2">
          {FAQ_ITEMS.map((item, idx) => {
            const expanded = openIdx === idx;
            return (
              <div key={item.q}>
                <button
                  type="button"
                  aria-expanded={expanded}
                  onClick={() => setOpenIdx(expanded ? -1 : idx)}
                  className="flex w-full items-center justify-between gap-6 py-5 text-left cursor-pointer group"
                >
                  <span
                    className={`text-[16.5px] font-semibold transition-colors ${
                      expanded ? "text-[#ddf477]" : "text-[#f7f5ea] group-hover:text-[#ddf477]"
                    }`}
                  >
                    {item.q}
                  </span>
                  <svg
                    viewBox="0 0 20 20"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.8"
                    className={`h-4 w-4 shrink-0 text-[#f7f5ea]/50 transition-transform duration-200 ease-[cubic-bezier(0.23,1,0.32,1)] ${
                      expanded ? "rotate-45 text-[#ddf477]" : ""
                    }`}
                  >
                    <path strokeLinecap="round" d="M10 4v12M4 10h12" />
                  </svg>
                </button>

                <div
                  className="grid transition-[grid-template-rows,opacity] duration-200 ease-[cubic-bezier(0.23,1,0.32,1)]"
                  style={{
                    gridTemplateRows: expanded ? "1fr" : "0fr",
                    opacity: expanded ? 1 : 0,
                  }}
                >
                  <div className="overflow-hidden">
                    <p className="pb-6 pr-8 text-[14.5px] leading-[1.7] text-[#f7f5ea]/68">
                      {item.a}
                    </p>
                  </div>
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
}
