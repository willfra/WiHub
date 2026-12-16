"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { AuthForm } from "./AuthForm";
import { BrandWordmark, EditorialSplitLayout } from "./EditorialSplitLayout";
import type { AccessState, TrialDenialReason } from "@/lib/entitlement";
import {
  DEFAULT_TV_PREFERENCES,
  MAX_ADDON_URLS,
  type TvPreferences,
} from "@/lib/preferences";
import {
  ALL_FIXED_WALLPAPERS,
  AUTO_WALLPAPER_OPTION,
  DAY_WALLPAPERS,
  findWallpaperOption,
  NIGHT_WALLPAPERS,
} from "@/lib/wallpapers";

interface ActivateTvClientProps {
  initialCode: string;
  userEmail: string | null;
  initialSavedPreferences?: TvPreferences | null;
}

interface LimitDevice {
  id: string;
  device_name: string;
  last_seen_at: string;
}

interface CitySuggestion {
  id: string;
  name: string;
  admin1?: string;
  country?: string;
  latitude: number;
  longitude: number;
}

interface ApprovalDoneState {
  deviceName: string;
  trialGranted: boolean;
  trialDenialReason: TrialDenialReason | null;
  entitlementStatus: AccessState;
  daysRemaining: number;
  appliedConfig: TvPreferences | null;
}

type WizardStep = "clima" | "visual" | "conteudo";
type WallpaperFilter = "night" | "day" | "all";

const CITY_PRESETS = [
  { name: "São Paulo", lat: -23.5505, lon: -46.6333 },
  { name: "Rio de Janeiro", lat: -22.9068, lon: -43.1729 },
  { name: "Curitiba", lat: -25.4284, lon: -49.2733 },
  { name: "Cascavel", lat: -24.9555, lon: -53.4552 },
  { name: "Belo Horizonte", lat: -19.9167, lon: -43.9345 },
  { name: "Porto Alegre", lat: -30.0346, lon: -51.2177 },
  { name: "Brasília", lat: -15.7939, lon: -47.8828 },
  { name: "Salvador", lat: -12.9714, lon: -38.5014 },
];

const UI_SCALE_OPTIONS = [
  { percent: 90, label: "90%", title: "Compacta", hint: "Mais conteúdo visível na tela" },
  { percent: 100, label: "100%", title: "Padrão", hint: "Equilíbrio ideal para a sala" },
  { percent: 110, label: "110%", title: "Ampliada", hint: "Textos e cartões maiores" },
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

function closestScalePreset(percent: number): number {
  if (percent <= 95) return 90;
  if (percent >= 105) return 110;
  return 100;
}

export function ActivateTvClient({
  initialCode,
  userEmail,
  initialSavedPreferences = null,
}: ActivateTvClientProps) {
  const router = useRouter();
  const [code, setCode] = useState(() => (initialCode ? formatPairingInput(initialCode) : ""));
  const [step, setStep] = useState<WizardStep>("clima");

  // Saved account preferences state
  const [savedPrefs, setSavedPrefs] = useState<TvPreferences | null>(initialSavedPreferences);
  const [hasAppliedInitialSaved, setHasAppliedInitialSaved] = useState<boolean>(
    Boolean(initialSavedPreferences)
  );

  // Step 1: Clima
  const [weatherAuto, setWeatherAuto] = useState<boolean>(
    initialSavedPreferences ? initialSavedPreferences.weatherAuto : true
  );
  const [weatherCity, setWeatherCity] = useState<string>(
    initialSavedPreferences?.weatherCity ?? ""
  );
  const [weatherLat, setWeatherLat] = useState<number | null>(
    initialSavedPreferences?.weatherLat ?? null
  );
  const [weatherLon, setWeatherLon] = useState<number | null>(
    initialSavedPreferences?.weatherLon ?? null
  );
  const [cityQuery, setCityQuery] = useState<string>(initialSavedPreferences?.weatherCity ?? "");
  const [citySuggestions, setCitySuggestions] = useState<CitySuggestion[]>([]);
  const [searchingCity, setSearchingCity] = useState(false);
  const [showSuggestions, setShowSuggestions] = useState(false);
  const skipNextSearchRef = useRef<boolean>(Boolean(initialSavedPreferences?.weatherCity));

  // Step 2: Visual
  const [wallpaperId, setWallpaperId] = useState<string>(
    initialSavedPreferences?.wallpaperId ?? "auto"
  );
  const [wallpaperFilter, setWallpaperFilter] = useState<WallpaperFilter>("night");
  const [uiScalePercent, setUiScalePercent] = useState<number>(
    initialSavedPreferences ? closestScalePreset(initialSavedPreferences.uiScalePercent) : 100
  );

  // Step 3: Conteúdo (opcional)
  const [m3uName, setM3uName] = useState<string>(initialSavedPreferences?.m3uName ?? "");
  const [m3uUrl, setM3uUrl] = useState<string>(initialSavedPreferences?.m3uUrl ?? "");
  const [epgUrl, setEpgUrl] = useState<string>(initialSavedPreferences?.epgUrl ?? "");
  const [addonUrls, setAddonUrls] = useState<string[]>(initialSavedPreferences?.addonUrls ?? []);
  const [addonInput, setAddonInput] = useState<string>("");
  const [addonError, setAddonError] = useState<string>("");

  // Submission state
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [limitDevices, setLimitDevices] = useState<LimitDevice[] | null>(null);
  const [done, setDone] = useState<ApprovalDoneState | null>(null);

  function applyPreferencesToForm(prefs: TvPreferences) {
    setWeatherAuto(prefs.weatherAuto);
    setWeatherCity(prefs.weatherCity);
    setWeatherLat(prefs.weatherLat);
    setWeatherLon(prefs.weatherLon);
    skipNextSearchRef.current = Boolean(prefs.weatherCity);
    setCityQuery(prefs.weatherCity);
    setWallpaperId(prefs.wallpaperId || "auto");
    setUiScalePercent(closestScalePreset(prefs.uiScalePercent || 100));
    setM3uName(prefs.m3uName || "");
    setM3uUrl(prefs.m3uUrl || "");
    setEpgUrl(prefs.epgUrl || "");
    setAddonUrls(Array.isArray(prefs.addonUrls) ? prefs.addonUrls : []);
  }

  // Hydrate saved preferences from /api/account/summary after client-side sign-in
  useEffect(() => {
    if (!userEmail || hasAppliedInitialSaved) return;
    let cancelled = false;
    (async () => {
      try {
        const res = await fetch("/api/account/summary", { cache: "no-store" });
        if (!res.ok) return;
        const data = (await res.json()) as { savedPreferences?: TvPreferences | null };
        if (cancelled) return;
        if (data.savedPreferences) {
          setSavedPrefs(data.savedPreferences);
          applyPreferencesToForm(data.savedPreferences);
        }
        setHasAppliedInitialSaved(true);
      } catch {
        // Silent fallback — defaults remain usable
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [userEmail, hasAppliedInitialSaved]);

  // Debounced city autocomplete via Open-Meteo Geocoding API
  useEffect(() => {
    if (weatherAuto) {
      setCitySuggestions([]);
      setSearchingCity(false);
      return;
    }

    if (skipNextSearchRef.current) {
      skipNextSearchRef.current = false;
      return;
    }

    const q = cityQuery.trim();
    if (q.length < 2) {
      setCitySuggestions([]);
      setSearchingCity(false);
      return;
    }

    const controller = new AbortController();
    const timer = setTimeout(async () => {
      setSearchingCity(true);
      try {
        const url = `https://geocoding-api.open-meteo.com/v1/search?name=${encodeURIComponent(
          q
        )}&count=6&language=pt&format=json`;
        const res = await fetch(url, { signal: controller.signal });
        if (!res.ok) {
          setCitySuggestions([]);
          return;
        }
        const json = (await res.json()) as {
          results?: Array<{
            id?: number;
            name?: string;
            admin1?: string;
            country?: string;
            latitude?: number;
            longitude?: number;
          }>;
        };
        const mapped: CitySuggestion[] = (json.results ?? [])
          .filter(
            (r): r is Required<Pick<typeof r, "name" | "latitude" | "longitude">> & typeof r =>
              typeof r.name === "string" &&
              typeof r.latitude === "number" &&
              Number.isFinite(r.latitude) &&
              typeof r.longitude === "number" &&
              Number.isFinite(r.longitude)
          )
          .map((r, idx) => ({
            id: String(r.id ?? `${r.name}-${idx}`),
            name: r.name,
            admin1: r.admin1,
            country: r.country,
            latitude: Number(r.latitude.toFixed(6)),
            longitude: Number(r.longitude.toFixed(6)),
          }));
        setCitySuggestions(mapped);
        setShowSuggestions(true);
      } catch {
        // Ignore aborted or network errors
      } finally {
        setSearchingCity(false);
      }
    }, 260);

    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [cityQuery, weatherAuto]);

  const activeSwatch = findWallpaperOption(wallpaperId);
  const normalizedCheck = /^WIH-\d{4}$/.test(code) || /^\d{4}$/.test(code);
  const filteredWallpapers =
    wallpaperFilter === "night"
      ? NIGHT_WALLPAPERS
      : wallpaperFilter === "day"
      ? DAY_WALLPAPERS
      : ALL_FIXED_WALLPAPERS;

  // Estado 1: Usuário ainda não autenticado — mantém fundo day_ribbon_lime + painel Fluent
  if (!userEmail) {
    const nextUrl = code ? `/ativar?code=${encodeURIComponent(code)}` : "/ativar";
    return (
      <div className="relative min-h-dvh w-full overflow-hidden">
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img
          src="/images/wallpapers/day_ribbon_lime.webp"
          alt=""
          className="fixed inset-0 h-full w-full object-cover select-none wihub-art-enter"
        />

        <div className="hidden lg:block fixed left-12 top-11 z-10 drop-shadow-[0_4px_20px_rgba(4,12,11,0.45)]">
          <BrandWordmark size="lg" />
        </div>

        <div className="relative z-20 ml-auto flex min-h-dvh w-full flex-col justify-between px-7 py-10 sm:px-12 lg:w-[470px] xl:w-[510px] lg:px-14 lg:py-12 wihub-fluent-panel">
          <div className="relative z-10 lg:hidden">
            <BrandWordmark size="lg" />
          </div>

          <div className="relative z-10 my-auto w-full max-w-[380px] mx-auto py-8">
            <AuthForm
              nextPath={nextUrl}
              tvCodeHint={code || undefined}
              onAuthenticated={() => {
                router.refresh();
              }}
            />
          </div>

          <div className="relative z-10 h-2" />
        </div>
      </div>
    );
  }

  function handleSelectCitySuggestion(item: CitySuggestion) {
    skipNextSearchRef.current = true;
    setWeatherAuto(false);
    setWeatherCity(item.name);
    setCityQuery(item.name);
    setWeatherLat(item.latitude);
    setWeatherLon(item.longitude);
    setCitySuggestions([]);
    setShowSuggestions(false);
  }

  function handleSelectPresetCity(preset: (typeof CITY_PRESETS)[number]) {
    skipNextSearchRef.current = true;
    setWeatherAuto(false);
    setWeatherCity(preset.name);
    setCityQuery(preset.name);
    setWeatherLat(preset.lat);
    setWeatherLon(preset.lon);
    setCitySuggestions([]);
    setShowSuggestions(false);
  }

  function handleAddAddon() {
    setAddonError("");
    const trimmed = addonInput.trim();
    if (!trimmed) return;
    if (!/^https?:\/\/\S+$/i.test(trimmed)) {
      setAddonError("Informe uma URL válida iniciando com http:// ou https://");
      return;
    }
    if (addonUrls.length >= MAX_ADDON_URLS) {
      setAddonError(`Limite máximo de ${MAX_ADDON_URLS} fontes extras atingido.`);
      return;
    }
    if (addonUrls.some((u) => u.toLowerCase() === trimmed.toLowerCase())) {
      setAddonError("Esta fonte já foi adicionada.");
      return;
    }
    setAddonUrls((prev) => [...prev, trimmed]);
    setAddonInput("");
  }

  function handleRemoveAddon(urlToRemove: string) {
    setAddonUrls((prev) => prev.filter((u) => u !== urlToRemove));
    setAddonError("");
  }

  function buildPayloadFromForm() {
    const trimmedCity = weatherAuto ? "" : (weatherCity || cityQuery).trim();
    const preset = !weatherAuto
      ? CITY_PRESETS.find((c) => c.name.toLowerCase() === trimmedCity.toLowerCase())
      : undefined;
    const resolvedLat = weatherAuto ? null : weatherLat ?? preset?.lat ?? null;
    const resolvedLon = weatherAuto ? null : weatherLon ?? preset?.lon ?? null;
    const wallMode: "auto" | "fixed" = wallpaperId === "auto" ? "auto" : "fixed";

    return {
      weatherCity: trimmedCity,
      weatherLat: resolvedLat,
      weatherLon: resolvedLon,
      weatherAuto,
      wallpaperMode: wallMode,
      wallpaperId,
      uiScalePercent,
      m3uUrl: m3uUrl.trim(),
      m3uName: m3uName.trim(),
      epgUrl: epgUrl.trim(),
      addonUrls,
      // Legacy aliases for backward compatibility
      cityName: trimmedCity,
      latitude: resolvedLat,
      longitude: resolvedLon,
    };
  }

  async function submitActivation(options?: {
    replaceDeviceId?: string;
    quickMode?: "saved" | "defaults";
  }) {
    setError("");
    const formattedCode = /^\d{4}$/.test(code.trim()) ? `WIH-${code.trim()}` : code.trim();
    if (!/^WIH-\d{4}$/.test(formattedCode)) {
      setError("Informe os 4 números do código exibido na TV (ex.: WIH-4829).");
      return;
    }

    setLoading(true);
    try {
      const useSaved = options?.quickMode === "saved";
      const initialConfig =
        options?.quickMode === "saved"
          ? savedPrefs ?? undefined
          : options?.quickMode === "defaults"
          ? DEFAULT_TV_PREFERENCES
          : buildPayloadFromForm();

      const res = await fetch("/api/pair/approve", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          userCode: formattedCode,
          replaceDeviceId: options?.replaceDeviceId,
          useSavedPreferences: useSaved,
          initialConfig,
        }),
      });
      const data = (await res.json()) as {
        ok?: boolean;
        error?: string;
        code?: string;
        deviceName?: string;
        trialGranted?: boolean;
        trialDenialReason?: TrialDenialReason | null;
        entitlementStatus?: AccessState;
        daysRemaining?: number;
        savedPreferences?: TvPreferences | null;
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
      if (data.savedPreferences) {
        setSavedPrefs(data.savedPreferences);
      }
      setDone({
        deviceName: data.deviceName || "Android TV",
        trialGranted: Boolean(data.trialGranted),
        trialDenialReason: data.trialDenialReason ?? null,
        entitlementStatus: data.entitlementStatus ?? (data.trialGranted ? "TRIAL" : "STREAMING_PAUSED"),
        daysRemaining: Number(data.daysRemaining ?? 0),
        appliedConfig: data.savedPreferences ?? null,
      });
    } catch {
      setError("Falha de conexão. Verifique sua internet e tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  const previewWeatherLabel = weatherAuto
    ? "Localização automática"
    : (weatherCity || cityQuery).trim() || "São Paulo";

  const extraContentCount = (m3uUrl.trim() ? 1 : 0) + addonUrls.length;

  return (
    <EditorialSplitLayout
      wallpaperSrc={activeSwatch.preview}
      wallpaperLabel={activeSwatch.label}
      activeNav="ativar"
      isLoggedIn={true}
      asideContent={
        <div className="space-y-4">
          <div className="inline-flex flex-wrap items-center gap-2.5 border-b border-[#f7f5ea]/15 pb-2.5 text-[13px] text-[#f7f5ea]/85">
            <span className="wihub-tabular font-semibold">21:45</span>
            <span className="text-[#f7f5ea]/30">·</span>
            <span>{weatherAuto ? "22 °C · Auto" : `22 °C ${previewWeatherLabel}`}</span>
            <span className="text-[#f7f5ea]/30">·</span>
            <span className="wihub-tabular text-[#ddf477]/90">Escala {uiScalePercent}%</span>
          </div>

          <h2 className="wihub-heading text-[26px] sm:text-[30px] font-bold text-[#f7f5ea]">
            Prévia da sua tela inicial.
          </h2>
          <p className="text-[14px] leading-[1.6] text-[#f7f5ea]/68">
            Suas escolhas ficam salvas na sua conta e são aplicadas automaticamente nesta TV — e
            restauradas sempre que você reinstalar ou adicionar outra TV.
          </p>
        </div>
      }
    >
      {done ? (
        <ConfirmationView done={done} userEmail={userEmail} />
      ) : (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitActivation();
          }}
          className="space-y-7"
        >
          {/* Cabeçalho */}
          <div className="space-y-2 wihub-enter-1">
            <div className="wihub-kicker">
              <span className="wihub-dot" />
              <span>Conta · {userEmail}</span>
            </div>
            <h1 className="wihub-heading text-[28px] sm:text-[34px] font-bold text-[#f7f5ea]">
              Ativar e configurar TV
            </h1>
          </div>

          {/* Banner de preferências salvas na conta */}
          {savedPrefs && (
            <div className="flex flex-col gap-3 rounded-[10px] border border-[#ddf477]/25 bg-[#ddf477]/[0.06] px-4 py-3.5 wihub-enter-1">
              <div className="flex items-start gap-2.5">
                <span className="mt-1.5 h-2 w-2 shrink-0 rounded-full bg-[#ddf477]" />
                <p className="text-[13px] leading-[1.5] text-[#f7f5ea]/88">
                  <strong className="text-[#f7f5ea]">Preferências da sua conta carregadas</strong> — você
                  pode ajustar abaixo ou conectar agora em 1 clique.
                </p>
              </div>
              <button
                type="button"
                disabled={loading || !normalizedCheck}
                onClick={() => void submitActivation({ quickMode: "saved" })}
                className="wihub-btn-primary w-full py-2.5 text-[13.5px]"
              >
                {loading ? "Conectando TV..." : "Conectar agora com preferências salvas"}
              </button>
            </div>
          )}

          {/* Código WIH-XXXX */}
          <div className="wihub-enter-2">
            <div className="flex items-center justify-between">
              <label htmlFor="tv-code" className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                Código exibido na TV
              </label>
              {normalizedCheck && (
                <span className="text-[11.5px] font-medium text-[#ddf477]">Código pronto</span>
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
            {!savedPrefs && (
              <div className="mt-2.5 flex items-center justify-between gap-3 text-[12px] text-[#f7f5ea]/48">
                <span>Quer pular a personalização?</span>
                <button
                  type="button"
                  disabled={loading || !normalizedCheck}
                  onClick={() => void submitActivation({ quickMode: "defaults" })}
                  className="font-semibold text-[#ddf477] hover:underline disabled:opacity-40 disabled:no-underline cursor-pointer"
                >
                  Conectar rápido com padrões →
                </button>
              </div>
            )}
          </div>

          {/* Navegação do Wizard (3 etapas limpas) */}
          <div className="wihub-enter-3">
            <div
              role="tablist"
              aria-label="Etapas de configuração"
              className="grid grid-cols-3 border-b border-[#f7f5ea]/12"
            >
              {(
                [
                  { id: "clima", num: "1", label: "Clima" },
                  { id: "visual", num: "2", label: "Visual" },
                  {
                    id: "conteudo",
                    num: "3",
                    label: extraContentCount > 0 ? `Conteúdo (${extraContentCount})` : "Conteúdo",
                  },
                ] as const
              ).map((tab) => {
                const active = step === tab.id;
                return (
                  <button
                    key={tab.id}
                    type="button"
                    role="tab"
                    aria-selected={active}
                    onClick={() => setStep(tab.id)}
                    className={`relative pb-3 pt-1 text-left text-[13px] font-semibold transition-colors cursor-pointer ${
                      active ? "text-[#f7f5ea]" : "text-[#f7f5ea]/45 hover:text-[#f7f5ea]/80"
                    }`}
                  >
                    <span className={`mr-1.5 wihub-tabular ${active ? "text-[#ddf477]" : ""}`}>
                      {tab.num}.
                    </span>
                    {tab.label}
                    {active && (
                      <span className="absolute inset-x-0 -bottom-px h-[2px] bg-[#ddf477]" />
                    )}
                  </button>
                );
              })}
            </div>

            {/* ETAPA 1: CLIMA */}
            {step === "clima" && (
              <div className="space-y-5 pt-5">
                <div className="flex items-center justify-between gap-4">
                  <div>
                    <p className="text-[14px] font-semibold text-[#f7f5ea]">
                      Detectar localização automaticamente na TV
                    </p>
                    <p className="text-[12.5px] text-[#f7f5ea]/50">
                      Usa o IP/rede da TV para exibir a previsão sem precisar escolher cidade.
                    </p>
                  </div>
                  <label className="wihub-switch" aria-label="Detectar localização automaticamente na TV">
                    <input
                      type="checkbox"
                      checked={weatherAuto}
                      onChange={(e) => {
                        const next = e.target.checked;
                        setWeatherAuto(next);
                        if (!next && !cityQuery.trim()) {
                          setCityQuery("São Paulo");
                          setWeatherCity("São Paulo");
                          setWeatherLat(-23.5505);
                          setWeatherLon(-46.6333);
                          skipNextSearchRef.current = true;
                        }
                      }}
                    />
                    <span className="wihub-switch-track" />
                  </label>
                </div>

                {!weatherAuto && (
                  <div className="space-y-3">
                    <div className="relative">
                      <label htmlFor="tv-city" className="block text-[12.5px] font-medium text-[#f7f5ea]/66">
                        Buscar cidade (autocomplete)
                      </label>
                      <input
                        id="tv-city"
                        type="text"
                        autoComplete="off"
                        value={cityQuery}
                        onFocus={() => {
                          if (citySuggestions.length > 0) setShowSuggestions(true);
                        }}
                        onBlur={() => {
                          setTimeout(() => setShowSuggestions(false), 160);
                        }}
                        onChange={(e) => {
                          const val = e.target.value;
                          setCityQuery(val);
                          setWeatherCity(val);
                          // Clear stale coords until user picks a suggestion or server geocodes
                          setWeatherLat(null);
                          setWeatherLon(null);
                        }}
                        placeholder="Digite sua cidade (ex.: Cascavel, Florianópolis...)"
                        className="wihub-input-line"
                      />

                      {searchingCity && (
                        <span className="absolute right-0 bottom-3 text-[11.5px] text-[#f7f5ea]/45">
                          Buscando...
                        </span>
                      )}

                      {showSuggestions && citySuggestions.length > 0 && (
                        <ul
                          role="listbox"
                          className="mt-1.5 max-h-56 overflow-y-auto rounded-[10px] border border-[#f7f5ea]/14 bg-[#0b1315] py-1 shadow-xl"
                        >
                          {citySuggestions.map((item) => (
                            <li key={item.id}>
                              <button
                                type="button"
                                onMouseDown={(e) => e.preventDefault()}
                                onClick={() => handleSelectCitySuggestion(item)}
                                className="flex w-full items-center justify-between gap-3 px-3.5 py-2.5 text-left transition-colors hover:bg-[#f7f5ea]/[0.07] cursor-pointer"
                              >
                                <span className="text-[13.5px] font-medium text-[#f7f5ea]">
                                  {item.name}
                                  {item.admin1 ? (
                                    <span className="text-[#f7f5ea]/55 font-normal">
                                      , {item.admin1}
                                    </span>
                                  ) : null}
                                </span>
                                <span className="shrink-0 text-[11.5px] text-[#f7f5ea]/40">
                                  {item.country || ""}
                                </span>
                              </button>
                            </li>
                          ))}
                        </ul>
                      )}
                    </div>

                    <div className="flex items-center justify-between text-[11.5px] text-[#f7f5ea]/48">
                      {weatherLat !== null && weatherLon !== null ? (
                        <span className="text-[#ddf477]/90 wihub-tabular">
                          Coordenadas confirmadas · {weatherLat.toFixed(2)}, {weatherLon.toFixed(2)}
                        </span>
                      ) : cityQuery.trim().length >= 2 ? (
                        <span>Selecione uma sugestão acima ou buscaremos ao conectar.</span>
                      ) : (
                        <span>Escolha uma cidade ou use um atalho abaixo.</span>
                      )}
                    </div>

                    <div className="flex flex-wrap gap-x-3.5 gap-y-1.5 pt-0.5 text-[12px] text-[#f7f5ea]/46">
                      {CITY_PRESETS.map((c) => {
                        const selected =
                          weatherCity.trim().toLowerCase() === c.name.toLowerCase() &&
                          weatherLat !== null;
                        return (
                          <button
                            key={c.name}
                            type="button"
                            onClick={() => handleSelectPresetCity(c)}
                            className={`cursor-pointer transition-colors ${
                              selected ? "text-[#ddf477] font-semibold" : "hover:text-[#f7f5ea]/85"
                            }`}
                          >
                            {c.name}
                          </button>
                        );
                      })}
                    </div>
                  </div>
                )}

                <div className="flex justify-end pt-1">
                  <button
                    type="button"
                    onClick={() => setStep("visual")}
                    className="wihub-link-arrow text-[13.5px] cursor-pointer"
                  >
                    <span>Próximo: Visual</span>
                    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                      <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
                    </svg>
                  </button>
                </div>
              </div>
            )}

            {/* ETAPA 2: VISUAL (Papel de parede completo + Escala da UI) */}
            {step === "visual" && (
              <div className="space-y-6 pt-5">
                {/* Papel de parede */}
                <div className="space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <span className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                      Papel de parede inicial
                    </span>
                    <span className="text-[12px] text-[#f7f5ea]/48 truncate">
                      {activeSwatch.label}
                    </span>
                  </div>

                  {/* Opção Automática destacada */}
                  <button
                    type="button"
                    onClick={() => setWallpaperId("auto")}
                    className={`flex w-full items-center justify-between gap-3 rounded-[10px] border px-3.5 py-2.5 text-left transition-colors cursor-pointer ${
                      wallpaperId === "auto"
                        ? "border-[#ddf477] bg-[#ddf477]/[0.08]"
                        : "border-[#f7f5ea]/12 bg-[#f7f5ea]/[0.02] hover:border-[#f7f5ea]/25"
                    }`}
                  >
                    <div className="flex items-center gap-3 min-w-0">
                      <div className="h-9 w-14 shrink-0 overflow-hidden rounded-[6px]">
                        {/* eslint-disable-next-line @next/next/no-img-element */}
                        <img
                          src={AUTO_WALLPAPER_OPTION.preview}
                          alt={AUTO_WALLPAPER_OPTION.label}
                          className="h-full w-full object-cover block"
                        />
                      </div>
                      <div className="min-w-0">
                        <div className="text-[13.5px] font-semibold text-[#f7f5ea]">
                          Automático (Dia & Noite)
                        </div>
                        <div className="text-[11.5px] text-[#f7f5ea]/52">
                          Alterna entre os 19 papéis de parede conforme o horário
                        </div>
                      </div>
                    </div>
                    {wallpaperId === "auto" && (
                      <span className="shrink-0 text-[11.5px] font-semibold text-[#ddf477]">
                        Ativo
                      </span>
                    )}
                  </button>

                  {/* Filtro Dia / Noite / Todos */}
                  <div className="flex items-center gap-4 text-[12px] text-[#f7f5ea]/50">
                    {(
                      [
                        { id: "night", label: `Noite (${NIGHT_WALLPAPERS.length})` },
                        { id: "day", label: `Dia (${DAY_WALLPAPERS.length})` },
                        { id: "all", label: `Todos (${ALL_FIXED_WALLPAPERS.length})` },
                      ] as const
                    ).map((f) => (
                      <button
                        key={f.id}
                        type="button"
                        onClick={() => setWallpaperFilter(f.id)}
                        className={`cursor-pointer transition-colors ${
                          wallpaperFilter === f.id
                            ? "text-[#ddf477] font-semibold"
                            : "hover:text-[#f7f5ea]/85"
                        }`}
                      >
                        {f.label}
                      </button>
                    ))}
                  </div>

                  {/* Grade de swatches com todos os IDs reais do WallpaperCatalog.kt */}
                  <div className="grid grid-cols-3 sm:grid-cols-4 gap-2.5 max-h-[260px] overflow-y-auto pr-1">
                    {filteredWallpapers.map((w) => {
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
                                : "opacity-70 hover:opacity-100"
                            }`}
                          >
                            {/* eslint-disable-next-line @next/next/no-img-element */}
                            <img
                              src={w.preview}
                              alt={w.label}
                              loading="lazy"
                              className="h-full w-full object-cover block"
                            />
                          </div>
                          <span
                            className={`mt-1.5 block truncate text-[11px] ${
                              selected ? "text-[#ddf477] font-semibold" : "text-[#f7f5ea]/52"
                            }`}
                          >
                            {w.short}
                          </span>
                        </button>
                      );
                    })}
                  </div>
                </div>

                {/* Escala da Interface */}
                <div className="space-y-2.5 border-t border-[#f7f5ea]/10 pt-4">
                  <span className="block text-[12.5px] font-medium text-[#f7f5ea]/66">
                    Tamanho da interface na TV
                  </span>
                  <div className="grid grid-cols-3 gap-2.5">
                    {UI_SCALE_OPTIONS.map((opt) => {
                      const selected = uiScalePercent === opt.percent;
                      return (
                        <button
                          key={opt.percent}
                          type="button"
                          onClick={() => setUiScalePercent(opt.percent)}
                          className={`rounded-[10px] border px-3 py-2.5 text-left transition-colors cursor-pointer ${
                            selected
                              ? "border-[#ddf477] bg-[#ddf477]/[0.09]"
                              : "border-[#f7f5ea]/12 bg-[#f7f5ea]/[0.02] hover:border-[#f7f5ea]/25"
                          }`}
                        >
                          <div
                            className={`wihub-tabular text-[15px] font-bold ${
                              selected ? "text-[#ddf477]" : "text-[#f7f5ea]"
                            }`}
                          >
                            {opt.label}
                          </div>
                          <div className="text-[12px] font-medium text-[#f7f5ea]/82">{opt.title}</div>
                          <div className="mt-0.5 text-[10.5px] leading-[1.35] text-[#f7f5ea]/45">
                            {opt.hint}
                          </div>
                        </button>
                      );
                    })}
                  </div>
                </div>

                <div className="flex items-center justify-between pt-1">
                  <button
                    type="button"
                    onClick={() => setStep("clima")}
                    className="text-[13px] text-[#f7f5ea]/55 hover:text-[#f7f5ea] transition-colors cursor-pointer"
                  >
                    ← Clima
                  </button>
                  <button
                    type="button"
                    onClick={() => setStep("conteudo")}
                    className="wihub-link-arrow text-[13.5px] cursor-pointer"
                  >
                    <span>Opcional: Conteúdo</span>
                    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                      <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
                    </svg>
                  </button>
                </div>
              </div>
            )}

            {/* ETAPA 3: CONTEÚDO OPCIONAL (IPTV + Add-ons) */}
            {step === "conteudo" && (
              <div className="space-y-5 pt-5">
                <p className="text-[12.5px] leading-[1.55] text-[#f7f5ea]/58">
                  Esta etapa é totalmente opcional — o WiHub já vem com canais abertos do Brasil e
                  fontes padrão prontas para assistir.
                </p>

                {/* Lista IPTV */}
                <div className="space-y-3.5">
                  <div className="text-[12px] font-semibold uppercase tracking-[0.08em] text-[#f7f5ea]/50">
                    Lista IPTV própria (M3U)
                  </div>
                  <div>
                    <label htmlFor="tv-m3u-name" className="block text-[12px] text-[#f7f5ea]/60">
                      Nome da lista (opcional)
                    </label>
                    <input
                      id="tv-m3u-name"
                      type="text"
                      maxLength={80}
                      placeholder="Ex.: Minha lista IPTV"
                      value={m3uName}
                      onChange={(e) => setM3uName(e.target.value)}
                      className="wihub-input-line text-sm"
                    />
                  </div>
                  <div>
                    <label htmlFor="tv-m3u" className="block text-[12px] text-[#f7f5ea]/60">
                      URL M3U / M3U8
                    </label>
                    <input
                      id="tv-m3u"
                      type="url"
                      placeholder="https://exemplo.com/lista.m3u"
                      value={m3uUrl}
                      onChange={(e) => setM3uUrl(e.target.value)}
                      className="wihub-input-line text-sm"
                    />
                  </div>
                  <div>
                    <label htmlFor="tv-epg" className="block text-[12px] text-[#f7f5ea]/60">
                      URL do guia EPG XMLTV (opcional)
                    </label>
                    <input
                      id="tv-epg"
                      type="url"
                      placeholder="https://exemplo.com/epg.xml"
                      value={epgUrl}
                      onChange={(e) => setEpgUrl(e.target.value)}
                      className="wihub-input-line text-sm"
                    />
                  </div>
                </div>

                {/* Add-ons extras */}
                <div className="space-y-3 border-t border-[#f7f5ea]/10 pt-4">
                  <div className="flex items-center justify-between">
                    <span className="text-[12px] font-semibold uppercase tracking-[0.08em] text-[#f7f5ea]/50">
                      Fontes / Add-ons extras
                    </span>
                    <span className="wihub-tabular text-[11.5px] text-[#f7f5ea]/42">
                      {addonUrls.length}/{MAX_ADDON_URLS}
                    </span>
                  </div>

                  <div className="flex items-end gap-2.5">
                    <input
                      id="tv-addon-input"
                      type="url"
                      placeholder="https://.../manifest.json"
                      value={addonInput}
                      onChange={(e) => {
                        setAddonInput(e.target.value);
                        if (addonError) setAddonError("");
                      }}
                      onKeyDown={(e) => {
                        if (e.key === "Enter") {
                          e.preventDefault();
                          handleAddAddon();
                        }
                      }}
                      className="wihub-input-line text-sm"
                    />
                    <button
                      type="button"
                      onClick={handleAddAddon}
                      disabled={!addonInput.trim() || addonUrls.length >= MAX_ADDON_URLS}
                      className="wihub-btn-ghost shrink-0 px-3.5 py-2 text-[12.5px]"
                    >
                      Adicionar
                    </button>
                  </div>

                  {addonError && <p className="text-[12px] text-[#ff9e9e]">{addonError}</p>}

                  {addonUrls.length > 0 && (
                    <ul className="divide-y divide-[#f7f5ea]/10 border-y border-[#f7f5ea]/10">
                      {addonUrls.map((url) => (
                        <li key={url} className="flex items-center justify-between gap-3 py-2 text-[12.5px]">
                          <span className="truncate text-[#f7f5ea]/78">{url}</span>
                          <button
                            type="button"
                            onClick={() => handleRemoveAddon(url)}
                            aria-label={`Remover ${url}`}
                            className="shrink-0 text-[#f7f5ea]/45 hover:text-[#ff9e9e] transition-colors cursor-pointer px-1"
                          >
                            Remover
                          </button>
                        </li>
                      ))}
                    </ul>
                  )}
                </div>

                <div className="flex justify-start pt-1">
                  <button
                    type="button"
                    onClick={() => setStep("visual")}
                    className="text-[13px] text-[#f7f5ea]/55 hover:text-[#f7f5ea] transition-colors cursor-pointer"
                  >
                    ← Visual
                  </button>
                </div>
              </div>
            )}
          </div>

          {/* Botão principal de conexão */}
          <div className="space-y-2.5 pt-1 wihub-enter-4">
            <button
              type="submit"
              disabled={loading || !code.trim()}
              className="wihub-btn-primary w-full py-3.5 text-[15px]"
            >
              {loading ? "Conectando TV..." : "Conectar TV e aplicar preferências"}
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
                          onClick={() => void submitActivation({ replaceDeviceId: d.id })}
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

function ConfirmationView({
  done,
  userEmail,
}: {
  done: ApprovalDoneState;
  userEmail: string;
}) {
  const isTrialDenied =
    !done.trialGranted &&
    (done.trialDenialReason === "account_used" || done.trialDenialReason === "device_used");
  const isAlreadyActive = !done.trialGranted && done.trialDenialReason === "already_active";

  const kickerText = done.trialGranted
    ? "30 dias grátis ativados"
    : isAlreadyActive
    ? "Assinatura ativa"
    : done.trialDenialReason === "device_used"
    ? "TV já avaliada anteriormente"
    : "Período de teste já utilizado";

  const appliedWallpaper = done.appliedConfig
    ? findWallpaperOption(done.appliedConfig.wallpaperId)
    : null;

  return (
    <div className="space-y-7 wihub-enter-1">
      <div
        className={`flex h-11 w-11 items-center justify-center rounded-full ${
          isTrialDenied
            ? "bg-[#f4c95d]/20 text-[#f4c95d] ring-1 ring-[#f4c95d]/40"
            : "bg-[#ddf477] text-[#081413]"
        }`}
      >
        {isTrialDenied ? (
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.4" className="h-5 w-5">
            <path strokeLinecap="round" strokeLinejoin="round" d="M12 9v4m0 4h.01M10.29 3.86 1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0Z" />
          </svg>
        ) : (
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.8" className="h-5 w-5">
            <path strokeLinecap="round" strokeLinejoin="round" d="m5 13 4 4L19 7" />
          </svg>
        )}
      </div>

      <div className="space-y-2.5">
        <div className="wihub-kicker">
          <span
            className="wihub-dot"
            style={isTrialDenied ? { backgroundColor: "#f4c95d" } : undefined}
          />
          <span>{kickerText}</span>
        </div>
        <h1 className="wihub-heading text-[30px] sm:text-[32px] font-bold text-[#f7f5ea]">
          {done.deviceName} conectada.
        </h1>

        {done.trialGranted && (
          <p className="text-[15px] leading-[1.65] text-[#f7f5ea]/72">
            Vinculada à conta <strong className="text-[#f7f5ea]">{userEmail}</strong>. Seus{" "}
            <strong className="text-[#ddf477]">30 dias grátis de avaliação</strong> já começaram —
            suas preferências foram salvas na conta e aplicadas automaticamente na TV.
          </p>
        )}

        {isAlreadyActive && (
          <p className="text-[15px] leading-[1.65] text-[#f7f5ea]/72">
            Vinculada à conta <strong className="text-[#f7f5ea]">{userEmail}</strong>. Sua conta já
            possui acesso ativo
            {done.entitlementStatus === "EXEMPT"
              ? " (acesso vitalício)"
              : done.daysRemaining > 0
              ? ` (${done.daysRemaining} dias restantes)`
              : ""}
            . Suas preferências já foram sincronizadas com a TV.
          </p>
        )}

        {done.trialDenialReason === "account_used" && (
          <div className="space-y-3 pt-1">
            <p className="text-[15px] leading-[1.65] text-[#f7f5ea]/75">
              TV vinculada à conta <strong className="text-[#f7f5ea]">{userEmail}</strong> e
              preferências enviadas. Porém, <strong className="text-[#f4c95d]">esta conta já utilizou o período de teste gratuito de 30 dias</strong>.
            </p>
            <p className="text-[13.5px] leading-[1.6] text-[#f7f5ea]/60">
              A tela inicial (Launcher, clima, apps e HDMI) continua gratuita. Para liberar filmes,
              séries e TV ao vivo agora, apoie com qualquer valor a partir de R$ 1,00.
            </p>
          </div>
        )}

        {done.trialDenialReason === "device_used" && (
          <div className="space-y-3 pt-1">
            <p className="text-[15px] leading-[1.65] text-[#f7f5ea]/75">
              TV vinculada à conta <strong className="text-[#f7f5ea]">{userEmail}</strong> e
              preferências enviadas. Porém, <strong className="text-[#f4c95d]">esta TV já utilizou os 30 dias de teste gratuito em outra conta</strong>.
            </p>
            <p className="text-[13.5px] leading-[1.6] text-[#f7f5ea]/60">
              A tela inicial (Launcher) continua gratuita. Para liberar o streaming nesta TV agora,
              apoie o projeto com qualquer valor a partir de R$ 1,00.
            </p>
          </div>
        )}
      </div>

      {/* Resumo objetivo das preferências salvas */}
      {done.appliedConfig && (
        <div className="border-y border-[#f7f5ea]/10 py-3.5 text-[12.5px] text-[#f7f5ea]/65 space-y-1.5">
          <div className="flex justify-between gap-4">
            <span className="text-[#f7f5ea]/45">Clima</span>
            <span className="text-[#f7f5ea]/90">
              {done.appliedConfig.weatherAuto
                ? "Detecção automática"
                : done.appliedConfig.weatherCity || "Padrão"}
            </span>
          </div>
          <div className="flex justify-between gap-4">
            <span className="text-[#f7f5ea]/45">Papel de parede</span>
            <span className="text-[#f7f5ea]/90">{appliedWallpaper?.label ?? "Automático"}</span>
          </div>
          <div className="flex justify-between gap-4">
            <span className="text-[#f7f5ea]/45">Escala da UI</span>
            <span className="wihub-tabular text-[#f7f5ea]/90">
              {done.appliedConfig.uiScalePercent}%
            </span>
          </div>
          {(done.appliedConfig.m3uUrl || done.appliedConfig.addonUrls.length > 0) && (
            <div className="flex justify-between gap-4">
              <span className="text-[#f7f5ea]/45">Conteúdo extra</span>
              <span className="text-[#f7f5ea]/90">
                {[
                  done.appliedConfig.m3uUrl ? "Lista M3U" : null,
                  done.appliedConfig.addonUrls.length > 0
                    ? `${done.appliedConfig.addonUrls.length} fonte(s)`
                    : null,
                ]
                  .filter(Boolean)
                  .join(" · ")}
              </span>
            </div>
          )}
        </div>
      )}

      <div className="flex flex-wrap items-center gap-5 pt-1">
        {isTrialDenied ? (
          <>
            <Link href="/apoiar" className="wihub-btn-primary px-6 py-3.5 text-[14.5px]">
              Apoiar agora e liberar streaming
            </Link>
            <Link href="/conta" className="wihub-link-arrow text-[14px]">
              <span>Ver minha conta</span>
              <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
              </svg>
            </Link>
          </>
        ) : (
          <>
            <Link href="/conta" className="wihub-btn-primary px-6 py-3.5 text-[14.5px]">
              Ver minha conta
            </Link>
            <Link href="/apoiar" className="wihub-link-arrow text-[14px]">
              <span>Conhecer o apoio mensal</span>
              <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
              </svg>
            </Link>
          </>
        )}
      </div>
    </div>
  );
}
