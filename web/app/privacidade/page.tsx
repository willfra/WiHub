import Link from "next/link";

const SECTIONS = [
  {
    num: "01",
    title: "Coleta mínima de dados",
    body: "Armazenamos apenas o essencial para operar sua conta e liberar até 3 TVs: seu endereço de e-mail, nome opcional (quando autenticado via Google) e um hash criptográfico irreversível (SHA-256) do identificador do aparelho para evitar duplicidade do teste gratuito.",
  },
  {
    num: "02",
    title: "Uso agregado e transparência",
    body: "Para exibir o resumo mensal de economia na sua própria conta, sincronizamos apenas três contadores agregados dos últimos 30 dias (quantidade de títulos, minutos totais e sessões de TV ao vivo). Não comercializamos nem compartilhamos dados pessoais com terceiros.",
  },
  {
    num: "03",
    title: "Segurança em pagamentos",
    body: "Transações via PIX e Cartão de Crédito são processadas diretamente pelo provedor homologado (Mercado Pago). Dados sensíveis de cartão e CVV são tokenizados no navegador e jamais são armazenados nos servidores do WiHub.",
  },
  {
    num: "04",
    title: "Sessões e cookies essenciais",
    body: "Utilizamos exclusivamente um cookie estritamente necessário (HttpOnly) para manter sua sessão autenticada no navegador, sem scripts publicitários ou rastreadores de marketing de terceiros (em conformidade com a LGPD).",
  },
];

export default function PrivacidadePage() {
  return (
    <div className="mx-auto max-w-[1040px] px-6 py-12 sm:px-10 lg:py-16">
      <div className="grid gap-12 lg:grid-cols-[260px_1fr] lg:gap-16 items-start">
        <div className="lg:sticky lg:top-24 space-y-4 wihub-enter-1">
          <div className="wihub-kicker">
            <span className="wihub-dot" />
            <span>Legal · LGPD</span>
          </div>
          <h1 className="wihub-heading text-[32px] font-bold text-[#f7f5ea]">Privacidade</h1>
          <nav className="pt-2 flex flex-col gap-2 text-[13.5px]">
            <Link href="/termos" className="text-[#f7f5ea]/52 hover:text-[#f7f5ea]">
              Termos de Uso
            </Link>
            <span className="font-semibold text-[#ddf477]">Política de Privacidade</span>
          </nav>
        </div>

        <div className="divide-y divide-[#f7f5ea]/10 border-t border-[#f7f5ea]/10 wihub-enter-2">
          {SECTIONS.map((s) => (
            <section key={s.num} className="py-8 first:pt-6">
              <span className="wihub-tabular text-[12px] font-semibold tracking-[0.12em] text-[#ddf477]">
                {s.num}
              </span>
              <h2 className="mt-2 text-[18px] font-bold text-[#f7f5ea]">{s.title}</h2>
              <p className="mt-2.5 text-[14.5px] leading-[1.7] text-[#f7f5ea]/68">{s.body}</p>
            </section>
          ))}
        </div>
      </div>
    </div>
  );
}
