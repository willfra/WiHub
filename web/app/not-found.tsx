import Link from "next/link";

export default function NotFound() {
  return (
    <div className="mx-auto max-w-md px-5 py-20 text-center space-y-5">
      <p className="text-xs font-bold uppercase tracking-widest text-[#ddf477]">404</p>
      <h1 className="text-3xl font-extrabold text-[#f7f5ea]">Página não encontrada</h1>
      <p className="text-sm text-[#f7f5ea]/70">
        O endereço que você procurou não existe ou foi movido.
      </p>
      <div className="pt-2">
        <Link href="/" className="wihub-btn-primary inline-flex px-6 py-3 text-sm">
          Voltar ao início
        </Link>
      </div>
    </div>
  );
}
