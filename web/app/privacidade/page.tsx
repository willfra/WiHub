export default function PrivacidadePage() {
  return (
    <div className="mx-auto max-w-3xl px-5 py-10 sm:px-8 space-y-6">
      <div className="space-y-2">
        <p className="text-xs font-bold uppercase tracking-wider text-[#ddf477]">Legal</p>
        <h1 className="text-3xl font-extrabold tracking-tight">Política de Privacidade</h1>
      </div>

      <div className="wihub-card p-6 space-y-4 text-sm leading-relaxed text-[#f7f5ea]/80">
        <p>
          O WiHub coleta apenas os dados mínimos necessários para autenticar sua conta, parear até
          3 TVs e liberar seu período de apoio mensal.
        </p>
        <p>
          <strong>Dados armazenados:</strong> endereço de e-mail, nome opcional (quando autenticado
          via Google), identificador criptografado (hash SHA-256 irreversível) do dispositivo para
          controle do período gratuito, histórico de apoios confirmados e contadores agregados de
          uso nos últimos 30 dias (quantidade de títulos e minutos assistidos — nunca vendemos ou
          compartilhamos seu histórico).
        </p>
        <p>
          <strong>Pagamentos:</strong> transações via PIX e Cartão de Crédito são processadas
          diretamente pelo provedor de pagamentos (Mercado Pago). O WiHub nunca armazena números de
          cartão ou CVV em seus servidores.
        </p>
      </div>
    </div>
  );
}
