"use client";

import { useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { AuthForm } from "./AuthForm";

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
  { name: "Belo Horizonte", lat: -19.9167, lon: -43.9345 },
  { name: "Curitiba", lat: -25.4284, lon: -49.2733 },
  { name: "Cascavel", lat: -24.9555, lon: -53.4552 },
  { name: "Porto Alegre", lat: -30.0346, lon: -51.2177 },
  { name: "Brasília", lat: -15.7939, lon: -47.8828 },
  { name: "Salvador", lat: -12.9714, lon: -38.5014 },
  { name: "Fortaleza", lat: -3.7319, lon: -38.5267 },
  { name: "Recife", lat: -8.0476, lon: -34.877 },
];

const WALLPAPER_OPTIONS = [
  { id: "auto", label: "Automático (Dia / Noite)" },
  { id: "night_glass_discs", label: "Discos de Vidro (Noite)" },
  { id: "night_lencois", label: "Dunas Noturnas (Noite)" },
  { id: "night_coast", label: "Costa Noturna (Noite)" },
  { id: "day_lencois", label: "Dunas Claras (Dia)" },
  { id: "day_silk_wave", label: "Ondas de Seda (Dia)" },
];

export function ActivateTvClient({ initialCode, userEmail }: ActivateTvClientProps) {
  const router = useRouter();
  const [code, setCode] = useState(initialCode);
  const [cityName, setCityName] = useState("São Paulo");
  const [wallpaperId, setWallpaperId] = useState("auto");
  const [m3uUrl, setM3uUrl] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [limitDevices, setLimitDevices] = useState<LimitDevice[] | null>(null);
  const [done, setDone] = useState<{ deviceName: string; trialGranted: boolean } | null>(null);

  if (!userEmail) {
    const nextUrl = code ? `/ativar?code=${encodeURIComponent(code)}` : "/ativar";
    return (
      <div className="mx-auto max-w-md space-y-4">
        <div className="wihub-card p-5 text-center space-y-1">
          <p className="text-xs font-bold uppercase tracking-wider text-[#ddf477]">Ativação da TV</p>
          <h1 className="text-xl font-extrabold">Entre para conectar sua TV</h1>
          {code && (
            <p className="text-sm text-[#f7f5ea]/75">
              Código detectado: <strong className="text-[#ddf477] tracking-wider">{code}</strong>
            </p>
          )}
        </div>
        <AuthForm
          nextPath={nextUrl}
          onAuthenticated={() => {
            router.refresh();
          }}
        />
      </div>
    );
  }

  async function submitActivation(replaceDeviceId?: string) {
    setError("");
    setLoading(true);
    try {
      const preset = CITY_PRESETS.find((c) => c.name.toLowerCase() === cityName.trim().toLowerCase());
      const res = await fetch("/api/pair/approve", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          userCode: code,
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
        setError(data.error || "Limite de TVs atingido.");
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
      setError("Erro de conexão. Tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  if (done) {
    return (
      <div className="wihub-card mx-auto max-w-md p-8 text-center space-y-5">
        <div className="mx-auto flex h-16 w-16 items-center justify-center rounded-full bg-[#ddf477] text-[#081413] text-3xl font-black">
          ✓
        </div>
        <div className="space-y-2">
          <h1 className="text-2xl font-black text-[#f7f5ea]">TV conectada!</h1>
          <p className="text-sm text-[#f7f5ea]/75">
            <strong>{done.deviceName}</strong> foi vinculada à conta <strong>{userEmail}</strong>.
            {done.trialGranted
              ? " Seus 30 dias grátis já começaram — olhe para a tela da TV!"
              : " As configurações foram enviadas automaticamente para a sua TV."}
          </p>
        </div>
        <div className="flex flex-col gap-2.5 pt-2">
          <Link href="/conta" className="wihub-btn-primary w-full py-3 text-sm">
            Ir para Minha conta
          </Link>
          <Link href="/apoiar" className="wihub-btn-ghost w-full py-3 text-sm">
            Conhecer o apoio mensal
          </Link>
        </div>
      </div>
    );
  }

  return (
    <div className="wihub-card mx-auto max-w-lg p-6 sm:p-8 space-y-6">
      <div className="space-y-1">
        <p className="text-xs font-bold uppercase tracking-wider text-[#ddf477]">Conta: {userEmail}</p>
        <h1 className="text-2xl font-black">Ativar e configurar sua TV</h1>
        <p className="text-sm text-[#f7f5ea]/70">
          Confirme o código exibido na TV e personalize o visual inicial antes de conectar.
        </p>
      </div>

      <form
        onSubmit={(e) => {
          e.preventDefault();
          submitActivation();
        }}
        className="space-y-4"
      >
        <label className="block text-xs font-semibold text-[#f7f5ea]/80">
          Código exibido na TV
          <input
            type="text"
            required
            placeholder="WIH-4829"
            value={code}
            onChange={(e) => setCode(e.target.value.toUpperCase())}
            className="wihub-input mt-1.5 text-center text-xl font-extrabold tracking-[0.25em] uppercase"
          />
        </label>

        <div className="grid gap-4 sm:grid-cols-2">
          <label className="block text-xs font-semibold text-[#f7f5ea]/80">
            Cidade (Clima na TV)
            <input
              list="wihub-cities"
              value={cityName}
              onChange={(e) => setCityName(e.target.value)}
              placeholder="Ex.: São Paulo"
              className="wihub-input mt-1.5 text-sm"
            />
            <datalist id="wihub-cities">
              {CITY_PRESETS.map((c) => (
                <option key={c.name} value={c.name} />
              ))}
            </datalist>
          </label>

          <label className="block text-xs font-semibold text-[#f7f5ea]/80">
            Papel de parede inicial
            <select
              value={wallpaperId}
              onChange={(e) => setWallpaperId(e.target.value)}
              className="wihub-input mt-1.5 text-sm"
            >
              {WALLPAPER_OPTIONS.map((w) => (
                <option key={w.id} value={w.id} className="bg-[#081413]">
                  {w.label}
                </option>
              ))}
            </select>
          </label>
        </div>

        <label className="block text-xs font-semibold text-[#f7f5ea]/80">
          Lista de canais IPTV (M3U — opcional)
          <input
            type="url"
            placeholder="https://... (pode adicionar depois)"
            value={m3uUrl}
            onChange={(e) => setM3uUrl(e.target.value)}
            className="wihub-input mt-1.5 text-sm"
          />
        </label>

        <button type="submit" disabled={loading || !code.trim()} className="wihub-btn-primary w-full py-3.5 text-sm">
          {loading ? "Conectando TV..." : "Conectar TV e começar"}
        </button>
      </form>

      {error && (
        <div className="rounded-xl border border-red-400/35 bg-red-500/15 p-3.5 text-xs text-red-200 space-y-3">
          <p>{error}</p>
          {limitDevices && limitDevices.length > 0 && (
            <div className="space-y-2 pt-1">
              <p className="font-semibold text-[#f7f5ea]">Escolha uma TV antiga para substituir:</p>
              {limitDevices.map((d) => (
                <div
                  key={d.id}
                  className="flex items-center justify-between rounded-lg bg-[#081413]/70 px-3 py-2"
                >
                  <div>
                    <div className="font-semibold text-[#f7f5ea]">{d.device_name}</div>
                    <div className="text-[11px] text-[#f7f5ea]/55">
                      Último acesso: {new Date(d.last_seen_at).toLocaleDateString("pt-BR")}
                    </div>
                  </div>
                  <button
                    type="button"
                    disabled={loading}
                    onClick={() => submitActivation(d.id)}
                    className="rounded-lg bg-[#ddf477] px-3 py-1.5 text-xs font-bold text-[#081413]"
                  >
                    Substituir
                  </button>
                </div>
              ))}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
