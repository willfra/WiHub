import Link from "next/link";

const CLAUSES = [
  {
    num: "01",
    title: "Licença de uso pessoal",
    body: "O WiHub é um aplicativo proprietário de tela inicial e central de mídia para Android TV. O uso pessoal do APK oficial é permitido em até 3 dispositivos simultâneos vinculados à conta do usuário.",
  },
  {
    num: "02",
    title: "Período gratuito e apoio voluntário",
    body: "Contas e dispositivos elegíveis recebem 30 dias gratuitos na primeira instalação, sem exigência de cartão. Encerrado o período ativo, aplica-se uma carência de 7 dias; após essa data, a zona de streaming aguarda novo apoio mensal a partir de R$ 1,00 (PIX ou Cartão), mantendo-se a tela inicial de aplicativos e entradas HDMI sempre desbloqueada.",
  },
  {
    num: "03",
    title: "Renovação automática opcional",
    body: "Quando habilitada voluntariamente pelo usuário em pagamentos no cartão (a partir de R$ 5,00), a cobrança mensal pode ser cancelada a qualquer momento com um clique em Minha conta, preservando integralmente os dias já concedidos.",
  },
  {
    num: "04",
    title: "Propriedade intelectual",
    body: "É vedada a redistribuição comercial, revenda, engenharia reversa ou modificação não autorizada do aplicativo ou do portal WiHub. Todos os direitos reservados.",
  },
];

export default function TermosPage() {
  return (
    <div className="mx-auto max-w-[1040px] px-6 py-12 sm:px-10 lg:py-16">
      <div className="grid gap-12 lg:grid-cols-[260px_1fr] lg:gap-16 items-start">
        <div className="lg:sticky lg:top-24 space-y-4 wihub-enter-1">
          <div className="wihub-kicker">
            <span className="wihub-dot" />
            <span>Legal</span>
          </div>
          <h1 className="wihub-heading text-[32px] font-bold text-[#f7f5ea]">Termos de Uso</h1>
          <nav className="pt-2 flex flex-col gap-2 text-[13.5px]">
            <span className="font-semibold text-[#ddf477]">Termos de Uso</span>
            <Link href="/privacidade" className="text-[#f7f5ea]/52 hover:text-[#f7f5ea]">
              Política de Privacidade
            </Link>
          </nav>
        </div>

        <div className="divide-y divide-[#f7f5ea]/10 border-t border-[#f7f5ea]/10 wihub-enter-2">
          {CLAUSES.map((c) => (
            <section key={c.num} className="py-8 first:pt-6">
              <span className="wihub-tabular text-[12px] font-semibold tracking-[0.12em] text-[#ddf477]">
                {c.num}
              </span>
              <h2 className="mt-2 text-[18px] font-bold text-[#f7f5ea]">{c.title}</h2>
              <p className="mt-2.5 text-[14.5px] leading-[1.7] text-[#f7f5ea]/68">{c.body}</p>
            </section>
          ))}
        </div>
      </div>
    </div>
  );
}
