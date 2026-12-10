import Link from "next/link";

export default function AjudaPage() {
  return (
    <div className="mx-auto max-w-3xl px-5 py-10 sm:px-8 space-y-6">
      <div className="space-y-2">
        <p className="text-xs font-bold uppercase tracking-wider text-[#ddf477]">Central de ajuda</p>
        <h1 className="text-3xl font-extrabold tracking-tight">Como usar o WiHub na sua TV</h1>
      </div>

      <div className="wihub-card p-6 space-y-5 text-sm leading-relaxed text-[#f7f5ea]/80">
        <div>
          <h2 className="text-base font-bold text-[#f7f5ea]">1. Como ativar minha TV?</h2>
          <p className="mt-1">
            Ao abrir o WiHub na Android TV pela primeira vez, um QR Code e um código no formato{" "}
            <strong className="text-[#ddf477]">WIH-1234</strong> aparecem na tela. Aponte a câmera
            do celular (ou acesse <Link href="/ativar" className="text-[#ddf477] underline">/ativar</Link>),
            entre com sua conta, escolha sua cidade e papel de parede e clique em{" "}
            <strong>Conectar TV</strong>.
          </p>
        </div>

        <div>
          <h2 className="text-base font-bold text-[#f7f5ea]">2. Como funciona o mês grátis e o apoio mensal?</h2>
          <p className="mt-1">
            A primeira instalação ganha <strong>30 dias grátis</strong> sem pedir cartão. Após esse
            período, há ainda <strong>7 dias de carência amigável</strong> com um aviso discreto.
            Você pode apoiar com qualquer valor a partir de <strong>R$ 1,00</strong> via PIX ou
            Cartão de Crédito (avulso ou renovação automática opcional a partir de R$ 5,00).
          </p>
        </div>

        <div>
          <h2 className="text-base font-bold text-[#f7f5ea]">3. Quantas TVs posso conectar?</h2>
          <p className="mt-1">
            Cada conta permite até <strong>3 TVs ativas simultaneamente</strong>. Você pode
            desvincular ou substituir TVs antigas a qualquer momento em{" "}
            <Link href="/conta" className="text-[#ddf477] underline">Minha conta</Link>.
          </p>
        </div>

        <div>
          <h2 className="text-base font-bold text-[#f7f5ea]">4. Se eu esquecer de renovar, minha TV trava?</h2>
          <p className="mt-1">
            Nunca. A tela inicial do WiHub (papel de parede, relógio, clima, entradas HDMI/consoles
            e todos os seus aplicativos instalados) permanece <strong>100% livre</strong>. Apenas a
            zona de streaming e TV ao vivo fica pausada até você renovar seu apoio.
          </p>
        </div>
      </div>

      <div className="flex flex-wrap gap-3">
        <Link href="/ativar" className="wihub-btn-primary px-5 py-3 text-sm">
          Ativar minha TV
        </Link>
        <Link href="/apoiar" className="wihub-btn-ghost px-5 py-3 text-sm">
          Ir para Apoio mensal
        </Link>
      </div>
    </div>
  );
}
