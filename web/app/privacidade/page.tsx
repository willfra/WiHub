import Link from "next/link";

const SECTIONS = [
  {
    num: "01",
    title: "Conta e identificação de dispositivos",
    body: "Para operar sua conta e liberar até 3 TVs simultâneas, armazenamos seu endereço de e-mail, nome opcional (quando autenticado via Google), metadados básicos do aparelho (modelo, versão do aplicativo e data do último acesso) e um hash criptográfico irreversível (SHA-256) do identificador da TV para evitar duplicidade do teste gratuito.",
  },
  {
    num: "02",
    title: "Sincronização em nuvem entre suas TVs",
    body: "Para que você possa continuar de onde parou em qualquer TV vinculada à sua conta, sincronizamos seu progresso de reprodução, favoritos, lista de assistir depois, lembretes de estreias, preferências de interface/clima e fontes cadastradas. Quando você envia uma foto própria como papel de parede pelo celular, o arquivo fica armazenado apenas de forma temporária até ser entregue à TV (ou expirado automaticamente em até 7 dias).",
  },
  {
    num: "03",
    title: "Diagnósticos técnicos 100% first-party",
    body: "Para manter o aplicativo rápido até em Smart TVs de 1 GB de RAM, identificar travamentos, falhas de reprodução e títulos sem fontes disponíveis, coletamos diagnósticos técnicos diretamente em nossos próprios servidores — sem SDKs de publicidade nem rastreadores de terceiros. URLs privadas de listas IPTV ou add-ons pessoais nunca são enviadas: apenas nomes de domínio públicos (ou o marcador anônimo custom_host) são registrados. Você pode desativar o envio de diagnósticos a qualquer momento em Ajustes na sua TV.",
  },
  {
    num: "04",
    title: "Segurança em pagamentos",
    body: "Transações via PIX e Cartão de Crédito são processadas diretamente pelo provedor homologado (Mercado Pago). Dados sensíveis de cartão e CVV são tokenizados no navegador e jamais são armazenados nos servidores do WiHub. Mantemos apenas registros transacionais necessários para validar o período ativo e cumprir obrigações fiscais/auditoria.",
  },
  {
    num: "05",
    title: "Sessões, cookies essenciais e retenção",
    body: "Utilizamos exclusivamente um cookie estritamente necessário (HttpOnly) para manter sua sessão autenticada no navegador, sem scripts publicitários ou rastreadores de marketing de terceiros. Logs técnicos brutos de diagnóstico e telemetria são expurgados automaticamente após 60 dias (90 dias para relatórios de crash), preservando-se apenas métricas estatísticas agregadas e anônimas.",
  },
  {
    num: "06",
    title: "Seus direitos (LGPD) e contato",
    body: "Não comercializamos nem compartilhamos seus dados pessoais com terceiros. Em conformidade com a Lei Geral de Proteção de Dados (Lei nº 13.709/2018), você pode solicitar acesso, correção, revogação de dispositivos ou exclusão definitiva da sua conta e dos dados sincronizados pelo e-mail privacidade@wihub.app.",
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
          <p className="text-[12.5px] leading-relaxed text-[#f7f5ea]/48">
            Transparência sobre sincronização em nuvem, diagnósticos técnicos first-party e retenção de dados.
          </p>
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
