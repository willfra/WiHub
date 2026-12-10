"use client";

import { useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { AuthForm } from "./AuthForm";
import { EditorialSplitLayout } from "./EditorialSplitLayout";

interface ActivateTvClientProps {
  initialCode: string;
  userEmail: string | null;
}

interface LimitDevice {
  id: string;
  device_name: string;
  last_seen_at: string;
}

const CITY_PRESETS = [
  { name: "São Paulo", lat: -23.5505, lon: -46.6333 },
  { name: "Rio de Janeiro", lat: -22.9068, lon: -43.1729 },
  { name: "Curitiba", lat: -25.4284, lon: -49.2733 },
  { name: "Cascavel", lat: -24.9555, lon: -53.4552 },
  { name: "Belo Horizonte", lat: -19.9167, lon: -43.9345 },
  { name: "Porto Alegre", lat: -30.0346, lon: -51.2177 },
  { name: "Brasília", lat: -15.7939, lon: -47.8828 },
  { name: "Salvador", lat: -12.9714, lon: -38.5014 },
  { name: "Fortaleza", lat: -3.7319, lon: -38.5267 },
  { name: "Recife", lat: -8.0476, lon: -34.877 },
];

const WALLPAPER_SWATCHES = [
  {
    id: "auto",
    label: "Automático (Dia & Noite)",
    short: "Automático",
    preview: "/images/wallpapers/night_lencois.webp",
  },
  {
    id: "night_spiral",
    label: "Espiral Petróleo",
    short: "Espiral",
    preview: "/images/wallpapers/night_spiral.webp",
  },
  {
    id: "night_coast",
    label: "Litoral sob a Lua",
    short: "Litoral",
    preview: "/images/wallpapers/night_coast.webp",
  },
  {
    id: "night_leaf",
    label: "Folha ao Luar",
    short: "Folha",
    preview: "/images/wallpapers/night_leaf.webp",
  },
  {
    id: "night_ginkgo",
    label: "Ginkgo ao Luar",
    short: "Ginkgo",
    preview: "/images/wallpapers/night_ginkgo.webp",
  },
  {
    id: "day_ribbon_lime",
    label: "Onda Cristalina",
    short: "Cristal",
    preview: "/images/wallpapers/day_ribbon_lime.webp",
  },
] as const;

function formatPairingInput(raw: string): string {
  const clean = raw.toUpperCase().replace(/[^A-Z0-9]/g, "");
  if (/^\d{1,4}$/.test(clean)) {
    return clean.length === 4 ? `WIH-${clean}` : clean;
  }
  if (clean.startsWith("WIH")) {
    const rest = clean.slice(3, 7);
    return rest.length > 0 ? `WIH-${rest}` : "WIH";
  }
  return raw.toUpperCase().slice(0, 8);
}

export function ActivateTvClient({ initialCode, userEmail }: ActivateTvClientProps) {
  const router = useRouter();
  const [code, setCode] = useState(() => (initialCode ? formatPairingInput(initialCode) : ""));
  const [cityName, setCityName] = useState("São Paulo");
  const [wallpaperId, setWallpaperId] = useState<string>("auto");
  const [showAdvancedM3u, setShowAdvancedM3u] = useState(false);
  const [m3uUrl, setM3uUrl] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [limitDevices, setLimitDevices] = useState<LimitDevice[] | null>(null);
  const [done, setDone] = useState<{ deviceName: string; trialGranted: boolean } | null>(null);

  const activeSwatch =
    WALLPAPER_SWATCHES.find((w) => w.id === wallpaperId) ?? WALLPAPER_SWATCHES[0];

  const normalizedCheck = /^WIH-\d{4}$/.test(code) || /^\d{4}$/.test(code);

  // Estado 1: Usuário ainda não autenticado — mantém o código salvo e usa a mesma lateral viva
  if (!userEmail) {
    const nextUrl = code ? `/ativar?code=${encodeURIComponent(code)}` : "/ativar";
    return (
      <EditorialSplitLayout
        wallpaperSrc={activeSwatch.preview}
        wallpaperLabel={activeSwatch.label}
        activeNav="ativar"
        isLoggedIn={false}
        asideContent={
          <div className="space-y-3">
            <div className="wihub-kicker">
              <span className="wihub-dot" />
              <span>Pareamento da TV</span>
            </div>
            {code ? (
              <>
                <p className="wihub-tabular text-[34px] sm:text-[40px] font-extrabold tracking-[0.14em] text-[#ddf477]">
                  {code}
                </p>
                <p className="text-[14.5px] leading-[1.6] text-[#f7f5ea]/72">
                  Código reconhecido. Entre na sua conta ao lado para vincular esta TV e iniciar
                  seus 30 dias grátis.
                </p>
              </>
            ) : (
              <>
                <h2 className="wihub-heading text-[26px] sm:text-[30px] font-bold text-[#f7f5ea]">
                  Conecte sua TV pelo celular.
                </h2>
                <p className="text-[14px] leading-[1.6] text-[#f7f5ea]/68">
                  Primeiro entre com Google ou e-mail; no passo seguinte você confirma o código
                  WIH-XXXX exibido na TV.
                </p>
              </>
            )}
          </div>
        }
      >
        <AuthForm
          nextPath={nextUrl}
          eyebrow="Passo 1 de 2 · Sua conta"
          heading="Entre para ativar sua TV"
          onAuthenticated={() => {
            router.refresh();
          }}
        />
      </EditorialSplitLayout>
    );
  }

  async function submitActivation(replaceDeviceId?: string) {
    setError("");
    const formattedCode = /^\d{4}$/.test(code.trim()) ? `WIH-${code.trim()}` : code.trim();
    if (!/^WIH-\d{4}$/.test(formattedCode)) {
      setError("Informe os 4 números do código exibido na TV (ex.: WIH-4829).");
      return;
    }

    setLoading(true);
    try {
      const preset = CITY_PRESETS.find(
        (c) => c.name.toLowerCase() === cityName.trim().toLowerCase()
      );
      const res = await fetch("/api/pair/approve", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          userCode: formattedCode,
          replaceDeviceId,
          initialConfig: {
            cityName: cityName.trim() || "São Paulo",
            latitude: preset?.lat ?? null,
            longitude: preset?.lon ?? null,
            wallpaperId,
            m3uUrl: m3uUrl.trim(),
          },
        }),
      });
      const data = (await res.json()) as {
        ok?: boolean;
        error?: string;
        code?: string;
        deviceName?: string;
        trialGranted?: boolean;
        devices?: LimitDevice[];
      };
      if (res.status === 409 && data.code === "DEVICE_LIMIT_REACHED" && data.devices) {
        setLimitDevices(data.devices);
        setError(data.error || "Limite de 3 TVs atingido.");
        return;
      }
      if (!res.ok) {
        setError(data.error || "Não foi possível conectar a TV.");
        return;
      }
      setLimitDevices(null);
      setDone({
        deviceName: data.deviceName || "Android TV",
        trialGranted: Boolean(data.trialGranted),
      });
    } catch {
      setError("Falha de conexão. Verifique sua internet e tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  return (
    <EditorialSplitLayout
      wallpaperSrc={activeSwatch.preview}
      wallpaperLabel={activeSwatch.label}
      activeNav="ativar"
      isLoggedIn={true}
      asideContent={
        <div className="space-y-4">
          {/* Simulação viva e sutil do topo direito da TV com a cidade escolhida */}
          <div className="inline-flex items-center gap-3 border-b border-[#f7f5ea]/15 pb-2.5 text-[13px] text-[#f7f5ea]/85">
            <span className="wihub-tabular font-semibold">21:45</span>
            <span className="text-[#f7f5ea]/30">·</span>
            <span>22 °C {cityName.trim() || "São Paulo"}</span>
          </div>

          <h2 className="wihub-heading text-[26px] sm:text-[30px] font-bold text-[#f7f5ea]">
            Prévia da sua tela inicial.
          </h2>
          <p className="text-[14px] leading-[1.6] text-[#f7f5ea]/68">
            Ao tocar em conectar, a cidade do clima e o papel de parede escolhidos já abrem prontos
            na sua TV.
          </p>
        </div>
      }
    >
      {done ? (
        <div className="space-y-7 wihub-enter-1">
          <div className="flex h-11 w-11 items-center justify-center rounded-full bg-[#ddf477] text-[#081413]">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.8" className="h-5 w-5">
              <path strokeLinecap="round" strokeLinejoin="round" d="m5 13 4 4L19 7" />
            </svg>
          </div>

          <div className="space-y-2.5">
            <div className="wihub-kicker">
              <span className="wihub-dot" />
              <span>Pareamento concluído</span>
            </div>
            <h1 className="wihub-heading text-[32px] font-bold text-[#f7f5ea]">
              {done.deviceName} conectada.
            </h1>
            <p className="text-[15px] leading-[1.65] text-[#f7f5ea]/68">
              Vinculada à conta <strong className="text-[#f7f5ea]">{userEmail}</strong>.{" "}
              {done.trialGranted
                ? "Seus 30 dias grátis já começaram — olhe para a tela da sua TV."
                : "Suas preferências já foram enviadas automaticamente para a TV."}
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-6 pt-2">
            <Link href="/conta" className="wihub-btn-primary px-6 py-3.5 text-[14.5px]">
              Ver minha conta
            </Link>
            <Link href="/apoiar" className="wihub-link-arrow text-[14px]">
              <span>Conhecer o apoio mensal</span>
              <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
              </svg>
            </Link>
          </div>
        </div>
      ) : (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitActivation();
          }}
          className="space-y-8"
        >
          <div className="space-y-2.5 wihub-enter-1">
            <div className="wihub-kicker">
              <span className="wihub-dot" />
              <span>Conta · {userEmail}</span>
            </div>
            <h1 className="wihub-heading text-[30px] sm:text-[36px] font-bold text-[#f7f5ea]">
              Ativar e personalizar TV
            </h1>
          </div>

          {/* 1. Código WIH-XXXX aberto em tipografia grande */}
          <div className="wihub-enter-2">
            <div className="flex items-center justify-between">
              <label htmlFor="tv-code" className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                Código exibido na TV
              </label>
              {normalizedCheck && (
                <span className="text-[11.5px] text-[#ddf477]">Código pronto</span>
              )}
            </div>
            <input
              id="tv-code"
              type="text"
              required
              placeholder="WIH-4829"
              value={code}
              onChange={(e) => {
                setCode(formatPairingInput(e.target.value));
                if (error) setError("");
              }}
              className="wihub-input-line wihub-tabular mt-1 text-[30px] font-extrabold tracking-[0.2em] uppercase"
            />
          </div>

          {/* 2. Cidade do Clima com atalhos limpos sem caixas */}
          <div className="space-y-2.5 wihub-enter-3">
            <label htmlFor="tv-city" className="block text-[12.5px] font-medium text-[#f7f5ea]/66">
              Cidade do clima na tela inicial
            </label>
            <input
              id="tv-city"
              list="wihub-cities"
              value={cityName}
              onChange={(e) => setCityName(e.target.value)}
              placeholder="Ex.: São Paulo"
              className="wihub-input-line"
            />
            <datalist id="wihub-cities">
              {CITY_PRESETS.map((c) => (
                <option key={c.name} value={c.name} />
              ))}
            </datalist>
            <div className="flex flex-wrap gap-x-3.5 gap-y-1 pt-0.5 text-[12px] text-[#f7f5ea]/44">
              {["São Paulo", "Rio de Janeiro", "Curitiba", "Cascavel", "Belo Horizonte"].map((c) => (
                <button
                  key={c}
                  type="button"
                  onClick={() => setCityName(c)}
                  className={`cursor-pointer transition-colors ${
                    cityName === c ? "text-[#ddf477]" : "hover:text-[#f7f5ea]/80"
                  }`}
                >
                  {c}
                </button>
              ))}
            </div>
          </div>

          {/* 3. Swatches fotográficos reais do papel de parede (atualiza a lateral ao vivo!) */}
          <div className="space-y-3 wihub-enter-3">
            <div className="flex items-baseline justify-between">
              <span className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                Papel de parede inicial
              </span>
              <span className="text-[12px] text-[#f7f5ea]/46">{activeSwatch.label}</span>
            </div>

            <div className="grid grid-cols-3 sm:grid-cols-6 gap-2.5">
              {WALLPAPER_SWATCHES.map((w) => {
                const selected = w.id === wallpaperId;
                return (
                  <button
                    key={w.id}
                    type="button"
                    onClick={() => setWallpaperId(w.id)}
                    className="group text-left cursor-pointer focus:outline-none"
                  >
                    <div
                      className={`relative aspect-[16/10] overflow-hidden rounded-[6px] transition-transform duration-150 ease-[cubic-bezier(0.23,1,0.32,1)] group-active:scale-95 ${
                        selected
                          ? "ring-2 ring-[#ddf477] ring-offset-2 ring-offset-[#060a0c]"
                          : "opacity-65 hover:opacity-100"
                      }`}
                    >
                      {/* eslint-disable-next-line @next/next/no-img-element */}
                      <img src={w.preview} alt={w.label} className="h-full w-full object-cover block" />
                    </div>
                    <span
                      className={`mt-1.5 block truncate text-[11px] ${
                        selected ? "text-[#ddf477] font-semibold" : "text-[#f7f5ea]/48"
                      }`}
                    >
                      {w.short}
                    </span>
                  </button>
                );
              })}
            </div>
          </div>

          {/* 4. Lista M3U opcional recolhida por padrão (Edição por Subtração) */}
          <div className="border-t border-[#f7f5ea]/10 pt-4 wihub-enter-4">
            {!showAdvancedM3u ? (
              <button
                type="button"
                onClick={() => setShowAdvancedM3u(true)}
                className="text-[13px] text-[#f7f5ea]/52 hover:text-[#f7f5ea] transition-colors cursor-pointer"
              >
                + Adicionar lista própria de canais M3U (opcional)
              </button>
            ) : (
              <div className="space-y-1.5">
                <label htmlFor="tv-m3u" className="block text-[12.5px] font-medium text-[#f7f5ea]/66">
                  URL da lista M3U (opcional — o WiHub já inclui canais abertos)
                </label>
                <input
                  id="tv-m3u"
                  type="url"
                  placeholder="https://..."
                  value={m3uUrl}
                  onChange={(e) => setM3uUrl(e.target.value)}
                  className="wihub-input-line text-sm"
                />
              </div>
            )}
          </div>

          <div className="wihub-enter-4">
            <button
              type="submit"
              disabled={loading || !code.trim()}
              className="wihub-btn-primary w-full py-3.5 text-[15px]"
            >
              {loading ? "Conectando TV..." : "Conectar TV e começar"}
            </button>
          </div>

          {error && (
            <div role="alert" className="space-y-4 border-l-2 border-[#ff8a8a] pl-4">
              <p className="text-[13.5px] text-[#ff9e9e]">{error}</p>

              {limitDevices && limitDevices.length > 0 && (
                <div className="space-y-2 pt-1">
                  <p className="text-[12.5px] font-semibold text-[#f7f5ea]">
                    Escolha qual TV antiga deseja substituir:
                  </p>
                  <div className="divide-y divide-[#f7f5ea]/10 border-y border-[#f7f5ea]/10">
                    {limitDevices.map((d) => (
                      <div key={d.id} className="flex items-center justify-between py-3 gap-4">
                        <div>
                          <div className="text-[14px] font-medium text-[#f7f5ea]">{d.device_name}</div>
                          <div className="text-[12px] text-[#f7f5ea]/46">
                            Último acesso em {new Date(d.last_seen_at).toLocaleDateString("pt-BR")}
                          </div>
                        </div>
                        <button
                          type="button"
                          disabled={loading}
                          onClick={() => void submitActivation(d.id)}
                          className="text-[13px] font-semibold text-[#ddf477] hover:underline cursor-pointer shrink-0"
                        >
                          Substituir →
                        </button>
                      </div>
                    ))}
                  </div>
                </div>
              )}
            </div>
          )}
        </form>
      )}
    </EditorialSplitLayout>
  );
}
