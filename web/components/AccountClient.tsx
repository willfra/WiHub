"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import {
  MAX_ADDONS,
  MAX_PLAYLISTS,
  type AddonPreference,
  type PlaylistPreference,
  type TvPreferences,
} from "@/lib/preferences";
import type { DeviceWallpaperMeta } from "@/lib/deviceWallpapers";
import {
  ALL_FIXED_WALLPAPERS,
  AUTO_WALLPAPER_OPTION,
  DAY_WALLPAPERS,
  findWallpaperOption,
  NIGHT_WALLPAPERS,
} from "@/lib/wallpapers";
import { compressWallpaperForTv } from "@/lib/imageResize";

interface AccountDeviceItem {
  id: string;
  device_name: string;
  app_version: string;
  last_seen_at: string;
  wallpaper: DeviceWallpaperMeta;
}

interface AccountClientProps {
  userEmail: string;
  statusLabel: string;
  daysRemaining: number;
  graceDaysRemaining: number;
  activeUntilIso: string | null;
  autoRenewEnabled: boolean;
  autoRenewAmountCents: number | null;
  maxDevices: number;
  initialPreferences: TvPreferences;
  devices: AccountDeviceItem[];
  payments: Array<{
    id: string;
    method: string;
    amount_cents: number;
    status: string;
    days_granted: number;
    created_at: string;
  }>;
}

interface CitySuggestion {
  id: string;
  name: string;
  admin1?: string;
  country?: string;
  latitude: number;
  longitude: number;
}

type PrefsTab = "clima" | "visual" | "iptv" | "fontes";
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

export function AccountClient(props: AccountClientProps) {
  const router = useRouter();
  const [devices, setDevices] = useState<AccountDeviceItem[]>(props.devices);
  const [autoRenew, setAutoRenew] = useState(props.autoRenewEnabled);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [confirmUnlinkId, setConfirmUnlinkId] = useState<string | null>(null);

  // Per-device wallpaper editor state
  const [editingDeviceId, setEditingDeviceId] = useState<string | null>(null);
  const [deviceWallFilter, setDeviceWallFilter] = useState<WallpaperFilter>("night");
  const [deviceWallBusy, setDeviceWallBusy] = useState(false);
  const [deviceWallNotice, setDeviceWallNotice] = useState<{
    deviceId: string;
    type: "ok" | "error";
    text: string;
  } | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  // Account-wide synced preferences state
  const [prefsTab, setPrefsTab] = useState<PrefsTab>("clima");
  const [showWeather, setShowWeather] = useState<boolean>(props.initialPreferences.showWeather);
  const [weatherAuto, setWeatherAuto] = useState<boolean>(props.initialPreferences.weatherAuto);
  const [weatherCity, setWeatherCity] = useState<string>(props.initialPreferences.weatherCity);
  const [weatherLat, setWeatherLat] = useState<number | null>(props.initialPreferences.weatherLat);
  const [weatherLon, setWeatherLon] = useState<number | null>(props.initialPreferences.weatherLon);
  const [cityQuery, setCityQuery] = useState<string>(props.initialPreferences.weatherCity);
  const [citySuggestions, setCitySuggestions] = useState<CitySuggestion[]>([]);
  const [searchingCity, setSearchingCity] = useState(false);
  const [showSuggestions, setShowSuggestions] = useState(false);
  const skipNextSearchRef = useRef<boolean>(Boolean(props.initialPreferences.weatherCity));

  const [accountWallId, setAccountWallId] = useState<string>(
    props.initialPreferences.wallpaperId || "auto"
  );
  const [accountWallFilter, setAccountWallFilter] = useState<WallpaperFilter>("night");

  const [playlists, setPlaylists] = useState<PlaylistPreference[]>(
    props.initialPreferences.playlists ?? []
  );
  const [newPlName, setNewPlName] = useState("");
  const [newPlM3u, setNewPlM3u] = useState("");
  const [newPlEpg, setNewPlEpg] = useState("");
  const [plError, setPlError] = useState("");

  const [addons, setAddons] = useState<AddonPreference[]>(props.initialPreferences.addons ?? []);
  const [newAddonName, setNewAddonName] = useState("");
  const [newAddonUrl, setNewAddonUrl] = useState("");
  const [addonError, setAddonError] = useState("");

  const [savingPrefs, setSavingPrefs] = useState(false);
  const [prefsStatus, setPrefsStatus] = useState<{ type: "ok" | "error"; text: string } | null>(
    null
  );

  // Debounced city autocomplete via Open-Meteo
  useEffect(() => {
    if (weatherAuto || !showWeather) {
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
        // Ignore aborts
      } finally {
        setSearchingCity(false);
      }
    }, 260);

    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [cityQuery, weatherAuto, showWeather]);

  async function unlinkDevice(id: string) {
    setBusyId(id);
    try {
      const res = await fetch(`/api/account/devices/${id}`, { method: "DELETE" });
      if (res.ok) {
        setDevices((prev) => prev.filter((d) => d.id !== id));
        setConfirmUnlinkId(null);
        if (editingDeviceId === id) setEditingDeviceId(null);
      }
    } finally {
      setBusyId(null);
    }
  }

  async function cancelAutoRenew() {
    setBusyId("cancel-sub");
    try {
      const res = await fetch("/api/account/subscription/cancel", { method: "POST" });
      if (res.ok) setAutoRenew(false);
    } finally {
      setBusyId(null);
    }
  }

  async function handleLogout() {
    await fetch("/api/auth/logout", { method: "POST" });
    router.push("/");
    router.refresh();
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

  function handleAddPlaylist() {
    setPlError("");
    const m3u = newPlM3u.trim();
    const epg = newPlEpg.trim();
    const name = newPlName.trim();
    if (!/^https?:\/\/\S+$/i.test(m3u)) {
      setPlError("Informe uma URL M3U/M3U8 válida iniciando com http:// ou https://");
      return;
    }
    if (epg && !/^https?:\/\/\S+$/i.test(epg)) {
      setPlError("A URL do guia EPG deve iniciar com http:// ou https://");
      return;
    }
    if (playlists.length >= MAX_PLAYLISTS) {
      setPlError(`Limite máximo de ${MAX_PLAYLISTS} listas atingido.`);
      return;
    }
    if (playlists.some((p) => p.m3uUrl.toLowerCase() === m3u.toLowerCase())) {
      setPlError("Esta lista M3U já foi adicionada.");
      return;
    }
    setPlaylists((prev) => [
      ...prev,
      { name: name || `Minha lista ${prev.length + 1}`, m3uUrl: m3u, epgUrl: epg },
    ]);
    setNewPlName("");
    setNewPlM3u("");
    setNewPlEpg("");
  }

  function handleAddAddon() {
    setAddonError("");
    const url = newAddonUrl.trim();
    const name = newAddonName.trim();
    if (!/^https?:\/\/\S+$/i.test(url)) {
      setAddonError("Informe uma URL manifest.json válida iniciando com http:// ou https://");
      return;
    }
    if (addons.length >= MAX_ADDONS) {
      setAddonError(`Limite máximo de ${MAX_ADDONS} fontes atingido.`);
      return;
    }
    if (addons.some((a) => a.manifestUrl.toLowerCase() === url.toLowerCase())) {
      setAddonError("Esta fonte já foi adicionada.");
      return;
    }
    let derivedName = name;
    if (!derivedName) {
      try {
        derivedName = new URL(url).hostname.replace(/^www\./i, "");
      } catch {
        derivedName = "Fonte personalizada";
      }
    }
    setAddons((prev) => [...prev, { name: derivedName, manifestUrl: url, enabled: true }]);
    setNewAddonName("");
    setNewAddonUrl("");
  }

  async function saveAccountPreferences() {
    setSavingPrefs(true);
    setPrefsStatus(null);
    try {
      const trimmedCity = weatherAuto ? "" : (weatherCity || cityQuery).trim();
      const preset = !weatherAuto
        ? CITY_PRESETS.find((c) => c.name.toLowerCase() === trimmedCity.toLowerCase())
        : undefined;
      const resolvedLat = weatherAuto ? null : weatherLat ?? preset?.lat ?? null;
      const resolvedLon = weatherAuto ? null : weatherLon ?? preset?.lon ?? null;

      const res = await fetch("/api/account/preferences", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          showWeather,
          weatherAuto,
          weatherCity: trimmedCity,
          weatherLat: resolvedLat,
          weatherLon: resolvedLon,
          wallpaperMode: accountWallId === "auto" ? "auto" : "fixed",
          wallpaperId: accountWallId,
          playlists,
          addons,
        }),
      });
      const data = (await res.json()) as {
        ok?: boolean;
        error?: string;
        preferences?: TvPreferences;
      };
      if (!res.ok) {
        setPrefsStatus({
          type: "error",
          text: data.error || "Não foi possível salvar as preferências.",
        });
        return;
      }
      if (data.preferences) {
        setWeatherCity(data.preferences.weatherCity);
        setCityQuery(data.preferences.weatherCity);
        setWeatherLat(data.preferences.weatherLat);
        setWeatherLon(data.preferences.weatherLon);
        setPlaylists(data.preferences.playlists);
        setAddons(data.preferences.addons);
      }
      setPrefsStatus({
        type: "ok",
        text: "Configurações salvas! Seus dispositivos sincronizarão automaticamente.",
      });
    } catch {
      setPrefsStatus({ type: "error", text: "Falha de conexão ao salvar." });
    } finally {
      setSavingPrefs(false);
    }
  }

  async function updateDeviceBuiltInWallpaper(
    deviceId: string,
    mode: "inherit" | "auto" | "fixed",
    wallpaperId: string
  ) {
    setDeviceWallBusy(true);
    setDeviceWallNotice(null);
    try {
      const res = await fetch(`/api/account/devices/${deviceId}/wallpaper`, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ mode, wallpaperId }),
      });
      const data = (await res.json()) as {
        ok?: boolean;
        error?: string;
        wallpaper?: DeviceWallpaperMeta;
      };
      if (!res.ok || !data.wallpaper) {
        setDeviceWallNotice({
          deviceId,
          type: "error",
          text: data.error || "Erro ao atualizar papel de parede.",
        });
        return;
      }
      setDevices((prev) =>
        prev.map((d) => (d.id === deviceId ? { ...d, wallpaper: data.wallpaper! } : d))
      );
      setDeviceWallNotice({
        deviceId,
        type: "ok",
        text: "Papel de parede atualizado para este dispositivo!",
      });
    } catch {
      setDeviceWallNotice({
        deviceId,
        type: "error",
        text: "Falha de rede ao salvar papel de parede.",
      });
    } finally {
      setDeviceWallBusy(false);
    }
  }

  async function handleCustomPhotoSelected(deviceId: string, file: File | null) {
    if (!file) return;
    setDeviceWallBusy(true);
    setDeviceWallNotice(null);
    try {
      const resized = await compressWallpaperForTv(file);
      URL.revokeObjectURL(resized.previewUrl);

      const form = new FormData();
      const ext = resized.mime === "image/webp" ? "webp" : "jpg";
      form.append("file", resized.blob, `wallpaper.${ext}`);

      const res = await fetch(`/api/account/devices/${deviceId}/wallpaper`, {
        method: "PUT",
        body: form,
      });
      const data = (await res.json()) as {
        ok?: boolean;
        error?: string;
        wallpaper?: DeviceWallpaperMeta;
      };
      if (!res.ok || !data.wallpaper) {
        setDeviceWallNotice({
          deviceId,
          type: "error",
          text: data.error || "Não foi possível enviar a imagem.",
        });
        return;
      }
      setDevices((prev) =>
        prev.map((d) => (d.id === deviceId ? { ...d, wallpaper: data.wallpaper! } : d))
      );
      setDeviceWallNotice({
        deviceId,
        type: "ok",
        text: `Foto otimizada (${Math.round(
          resized.blob.size / 1024
        )} KB) enviada! Assim que esta TV conectar, ela salva localmente e limpa o servidor.`,
      });
    } catch (err) {
      setDeviceWallNotice({
        deviceId,
        type: "error",
        text: err instanceof Error ? err.message : "Erro ao processar a foto.",
      });
    } finally {
      setDeviceWallBusy(false);
      if (fileInputRef.current) fileInputRef.current.value = "";
    }
  }

  function describeDeviceWallpaper(w: DeviceWallpaperMeta): {
    label: string;
    badge?: string;
    preview?: string;
  } {
    if (w.mode === "custom") {
      if (w.hasPendingImage) {
        return {
          label: "Foto personalizada",
          badge: "Aguardando a TV receber...",
          preview: `/api/account/devices/${w.deviceId}/wallpaper?preview=1&t=${encodeURIComponent(
            w.pendingTransferId ?? ""
          )}`,
        };
      }
      return {
        label: "Foto personalizada",
        badge: "Salva localmente nesta TV",
      };
    }
    if (w.mode === "inherit") {
      const acct = findWallpaperOption(accountWallId);
      return {
        label: `Padrão da conta (${acct.short})`,
        preview: acct.preview,
      };
    }
    if (w.mode === "auto") {
      return {
        label: AUTO_WALLPAPER_OPTION.label,
        preview: AUTO_WALLPAPER_OPTION.preview,
      };
    }
    const fixed = findWallpaperOption(w.wallpaperId);
    return {
      label: fixed.label,
      preview: fixed.preview,
    };
  }

  const headlineText =
    props.daysRemaining >= 9000
      ? "Acesso vitalício liberado"
      : props.daysRemaining > 0
      ? `${props.daysRemaining} ${props.daysRemaining === 1 ? "dia ativo" : "dias ativos"}`
      : props.graceDaysRemaining > 0
      ? `${props.graceDaysRemaining} ${
          props.graceDaysRemaining === 1 ? "dia de carência" : "dias de carência"
        }`
      : "Streaming aguardando apoio";

  const filteredAccountWalls =
    accountWallFilter === "night"
      ? NIGHT_WALLPAPERS
      : accountWallFilter === "day"
      ? DAY_WALLPAPERS
      : ALL_FIXED_WALLPAPERS;

  const filteredDeviceWalls =
    deviceWallFilter === "night"
      ? NIGHT_WALLPAPERS
      : deviceWallFilter === "day"
      ? DAY_WALLPAPERS
      : ALL_FIXED_WALLPAPERS;

  return (
    <div className="relative">
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-x-0 -top-16 h-[380px] overflow-hidden opacity-35"
      >
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img
          src="/images/wallpapers/night_silk_wave.webp"
          alt=""
          className="h-full w-full object-cover wihub-feather-ambient"
        />
      </div>

      <div className="relative mx-auto max-w-[1040px] px-6 pt-8 pb-16 sm:px-10">
        {/* ================= CABEÇALHO EDITORIAL ABERTO ================= */}
        <section className="pb-12 wihub-enter-1">
          <div className="flex flex-wrap items-center justify-between gap-4">
            <div className="wihub-kicker">
              <span className="wihub-dot" />
              <span>{props.statusLabel}</span>
            </div>

            <button
              type="button"
              onClick={() => void handleLogout()}
              className="text-[13px] font-medium text-[#f7f5ea]/48 hover:text-[#f7f5ea] transition-colors cursor-pointer"
            >
              Sair da conta
            </button>
          </div>

          <h1 className="wihub-display wihub-tabular mt-4 text-[36px] sm:text-[48px] font-bold text-[#f7f5ea]">
            {headlineText}
          </h1>

          <p className="mt-2 text-[15px] text-[#f7f5ea]/60">
            {props.userEmail}
            {props.activeUntilIso && props.daysRemaining < 9000 && (
              <>
                {" "}
                · válido até{" "}
                <span className="wihub-tabular text-[#f7f5ea]/82">
                  {new Date(props.activeUntilIso).toLocaleDateString("pt-BR")}
                </span>
              </>
            )}
          </p>

          <div className="mt-8 flex flex-wrap items-center gap-6">
            <Link href="/apoiar" className="wihub-btn-primary px-6 py-3.5 text-[14.5px]">
              Apoiar +30 dias
            </Link>
            <Link href="/ativar" className="wihub-link-arrow text-[14.5px]">
              <span>Conectar nova TV</span>
              <svg
                viewBox="0 0 20 20"
                fill="none"
                stroke="currentColor"
                strokeWidth="1.8"
                className="h-4 w-4"
              >
                <path
                  strokeLinecap="round"
                  strokeLinejoin="round"
                  d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5"
                />
              </svg>
            </Link>
          </div>
        </section>

        {/* ================= CONFIGURAÇÕES SINCRONIZADAS DA CONTA ================= */}
        <section className="grid gap-6 border-t border-[#f7f5ea]/10 py-10 lg:grid-cols-[260px_1fr] wihub-enter-2">
          <div className="space-y-2">
            <h2 className="text-[13px] font-semibold uppercase tracking-[0.09em] text-[#f7f5ea]/55">
              Configurações da conta
            </h2>
            <p className="text-[13px] leading-[1.55] text-[#f7f5ea]/46">
              Clima, listas de TV ao vivo, fontes de streaming, favoritos, assistidos e continuar
              assistindo sincronizam automaticamente em todos os seus dispositivos.
            </p>
            <p className="text-[12px] leading-[1.5] text-[#f7f5ea]/36">
              Escala da interface e apps ocultos continuam independentes em cada aparelho.
            </p>
          </div>

          <div className="space-y-6">
            <div
              role="tablist"
              aria-label="Seções de configuração da conta"
              className="flex flex-wrap gap-x-6 gap-y-2 border-b border-[#f7f5ea]/12"
            >
              {(
                [
                  { id: "clima", label: "Clima" },
                  { id: "visual", label: "Fundo padrão" },
                  {
                    id: "iptv",
                    label: playlists.length > 0 ? `TV ao vivo (${playlists.length})` : "TV ao vivo",
                  },
                  {
                    id: "fontes",
                    label: addons.length > 0 ? `Fontes (${addons.length})` : "Fontes",
                  },
                ] as const
              ).map((tab) => {
                const active = prefsTab === tab.id;
                return (
                  <button
                    key={tab.id}
                    type="button"
                    role="tab"
                    aria-selected={active}
                    onClick={() => setPrefsTab(tab.id)}
                    className={`relative pb-3 text-[13.5px] font-semibold transition-colors cursor-pointer ${
                      active ? "text-[#f7f5ea]" : "text-[#f7f5ea]/45 hover:text-[#f7f5ea]/80"
                    }`}
                  >
                    {tab.label}
                    {active && (
                      <span className="absolute inset-x-0 -bottom-px h-[2px] bg-[#ddf477]" />
                    )}
                  </button>
                );
              })}
            </div>

            {/* ABA 1: CLIMA */}
            {prefsTab === "clima" && (
              <div className="space-y-5">
                <div className="flex items-center justify-between gap-4">
                  <div>
                    <p className="text-[14.5px] font-semibold text-[#f7f5ea]">
                      Mostrar clima na tela inicial
                    </p>
                    <p className="text-[12.5px] text-[#f7f5ea]/48">
                      Exibe temperatura e condição atual ao lado do relógio.
                    </p>
                  </div>
                  <label className="wihub-switch" aria-label="Mostrar clima na tela inicial">
                    <input
                      type="checkbox"
                      checked={showWeather}
                      onChange={(e) => setShowWeather(e.target.checked)}
                    />
                    <span className="wihub-switch-track" />
                  </label>
                </div>

                {showWeather && (
                  <>
                    <div className="flex items-center justify-between gap-4 border-t border-[#f7f5ea]/8 pt-4">
                      <div>
                        <p className="text-[14.5px] font-semibold text-[#f7f5ea]">
                          Detectar localização automaticamente
                        </p>
                        <p className="text-[12.5px] text-[#f7f5ea]/48">
                          Usa a rede/IP do dispositivo para buscar a previsão automaticamente.
                        </p>
                      </div>
                      <label className="wihub-switch" aria-label="Detectar localização automaticamente">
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
                      <div className="space-y-3 pt-1">
                        <div className="relative">
                          <label
                            htmlFor="acct-city"
                            className="block text-[12.5px] font-medium text-[#f7f5ea]/65"
                          >
                            Cidade fixa
                          </label>
                          <input
                            id="acct-city"
                            type="text"
                            autoComplete="off"
                            value={cityQuery}
                            onFocus={() => {
                              if (citySuggestions.length > 0) setShowSuggestions(true);
                            }}
                            onBlur={() => setTimeout(() => setShowSuggestions(false), 160)}
                            onChange={(e) => {
                              const val = e.target.value;
                              setCityQuery(val);
                              setWeatherCity(val);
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
                                    className="flex w-full items-center justify-between gap-3 px-3.5 py-2.5 text-left hover:bg-[#f7f5ea]/[0.07] cursor-pointer"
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

                        <div className="flex flex-wrap gap-x-3.5 gap-y-1.5 text-[12px] text-[#f7f5ea]/48">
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
                                  selected
                                    ? "text-[#ddf477] font-semibold"
                                    : "hover:text-[#f7f5ea]/85"
                                }`}
                              >
                                {c.name}
                              </button>
                            );
                          })}
                        </div>
                      </div>
                    )}
                  </>
                )}
              </div>
            )}

            {/* ABA 2: PAPEL DE PAREDE PADRÃO DA CONTA */}
            {prefsTab === "visual" && (
              <div className="space-y-4">
                <p className="text-[13px] text-[#f7f5ea]/56">
                  Usado por dispositivos configurados para herdar o padrão da conta. Para enviar
                  uma foto personalizada para uma TV específica, use o botão{" "}
                  <strong className="text-[#f7f5ea]">Papel de parede</strong> em{" "}
                  <strong className="text-[#f7f5ea]">TVs conectadas</strong> abaixo.
                </p>

                <button
                  type="button"
                  onClick={() => setAccountWallId("auto")}
                  className={`flex w-full items-center justify-between gap-3 rounded-[10px] border px-3.5 py-2.5 text-left transition-colors cursor-pointer ${
                    accountWallId === "auto"
                      ? "border-[#ddf477] bg-[#ddf477]/[0.08]"
                      : "border-[#f7f5ea]/12 bg-[#f7f5ea]/[0.02] hover:border-[#f7f5ea]/25"
                  }`}
                >
                  <div className="flex items-center gap-3">
                    <div className="h-9 w-14 shrink-0 overflow-hidden rounded-[6px]">
                      {/* eslint-disable-next-line @next/next/no-img-element */}
                      <img
                        src={AUTO_WALLPAPER_OPTION.preview}
                        alt={AUTO_WALLPAPER_OPTION.label}
                        className="h-full w-full object-cover block"
                      />
                    </div>
                    <div>
                      <div className="text-[13.5px] font-semibold text-[#f7f5ea]">
                        Automático (Dia & Noite)
                      </div>
                      <div className="text-[11.5px] text-[#f7f5ea]/50">
                        Alterna automaticamente conforme o horário do dia
                      </div>
                    </div>
                  </div>
                  {accountWallId === "auto" && (
                    <span className="text-[11.5px] font-semibold text-[#ddf477]">Ativo</span>
                  )}
                </button>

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
                      onClick={() => setAccountWallFilter(f.id)}
                      className={`cursor-pointer transition-colors ${
                        accountWallFilter === f.id
                          ? "text-[#ddf477] font-semibold"
                          : "hover:text-[#f7f5ea]/85"
                      }`}
                    >
                      {f.label}
                    </button>
                  ))}
                </div>

                <div className="grid grid-cols-3 sm:grid-cols-5 gap-2.5 max-h-[250px] overflow-y-auto pr-1">
                  {filteredAccountWalls.map((w) => {
                    const selected = w.id === accountWallId;
                    return (
                      <button
                        key={w.id}
                        type="button"
                        onClick={() => setAccountWallId(w.id)}
                        className="group text-left cursor-pointer"
                      >
                        <div
                          className={`aspect-[16/10] overflow-hidden rounded-[6px] ${
                            selected
                              ? "ring-2 ring-[#ddf477] ring-offset-2 ring-offset-[#060a0c]"
                              : "opacity-72 hover:opacity-100"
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
                          className={`mt-1 block truncate text-[11px] ${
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
            )}

            {/* ABA 3: TV AO VIVO (PLAYLISTS M3U + EPG) */}
            {prefsTab === "iptv" && (
              <div className="space-y-4">
                <p className="text-[13px] text-[#f7f5ea]/56">
                  Adicione suas listas IPTV (M3U/M3U8) e guias de programação (EPG XMLTV). Se ficar
                  vazio, o WiHub mantém os canais abertos padrão do Brasil.
                </p>

                {playlists.length > 0 && (
                  <div className="divide-y divide-[#f7f5ea]/10 rounded-[10px] border border-[#f7f5ea]/10 bg-[#f7f5ea]/[0.02]">
                    {playlists.map((pl, idx) => (
                      <div
                        key={pl.m3uUrl}
                        className="flex items-start justify-between gap-3 px-4 py-3"
                      >
                        <div className="min-w-0">
                          <p className="text-[14px] font-semibold text-[#f7f5ea] truncate">
                            {pl.name}
                          </p>
                          <p className="text-[11.5px] text-[#f7f5ea]/48 truncate">{pl.m3uUrl}</p>
                          {pl.epgUrl && (
                            <p className="text-[11px] text-[#ddf477]/75 truncate">
                              EPG: {pl.epgUrl}
                            </p>
                          )}
                        </div>
                        <button
                          type="button"
                          onClick={() =>
                            setPlaylists((prev) => prev.filter((_, i) => i !== idx))
                          }
                          className="shrink-0 text-[12px] font-medium text-[#ff8a8a] hover:opacity-80 cursor-pointer"
                        >
                          Remover
                        </button>
                      </div>
                    ))}
                  </div>
                )}

                <div className="space-y-3 rounded-[10px] border border-[#f7f5ea]/10 bg-[#f7f5ea]/[0.02] p-4">
                  <p className="text-[12px] font-semibold uppercase tracking-[0.07em] text-[#f7f5ea]/52">
                    Adicionar lista M3U
                  </p>
                  <div className="grid gap-3 sm:grid-cols-2">
                    <input
                      type="text"
                      maxLength={80}
                      placeholder="Nome (ex.: Minha IPTV)"
                      value={newPlName}
                      onChange={(e) => setNewPlName(e.target.value)}
                      className="wihub-input-line text-sm"
                    />
                    <input
                      type="url"
                      placeholder="https://.../lista.m3u"
                      value={newPlM3u}
                      onChange={(e) => {
                        setNewPlM3u(e.target.value);
                        if (plError) setPlError("");
                      }}
                      className="wihub-input-line text-sm"
                    />
                  </div>
                  <div className="flex flex-col sm:flex-row sm:items-end gap-3">
                    <input
                      type="url"
                      placeholder="URL do guia EPG XMLTV (opcional)"
                      value={newPlEpg}
                      onChange={(e) => setNewPlEpg(e.target.value)}
                      className="wihub-input-line text-sm flex-1"
                    />
                    <button
                      type="button"
                      onClick={handleAddPlaylist}
                      className="shrink-0 rounded-full border border-[#ddf477]/45 px-4 py-2 text-[12.5px] font-semibold text-[#ddf477] hover:bg-[#ddf477]/10 transition-colors cursor-pointer"
                    >
                      + Adicionar lista
                    </button>
                  </div>
                  {plError && <p className="text-[12px] text-[#ff8a8a]">{plError}</p>}
                </div>
              </div>
            )}

            {/* ABA 4: FONTES DE STREAMING (ADD-ONS) */}
            {prefsTab === "fontes" && (
              <div className="space-y-4">
                <p className="text-[13px] text-[#f7f5ea]/56">
                  Adicione URLs de fontes compatíveis (<code className="text-[#f7f5ea]/80">manifest.json</code>) para sincronizar em todas as suas TVs.
                </p>

                {addons.length > 0 && (
                  <div className="divide-y divide-[#f7f5ea]/10 rounded-[10px] border border-[#f7f5ea]/10 bg-[#f7f5ea]/[0.02]">
                    {addons.map((ad, idx) => (
                      <div
                        key={ad.manifestUrl}
                        className="flex items-center justify-between gap-3 px-4 py-3"
                      >
                        <div className="min-w-0">
                          <p className="text-[14px] font-semibold text-[#f7f5ea] truncate">
                            {ad.name}
                          </p>
                          <p className="text-[11.5px] text-[#f7f5ea]/48 truncate">
                            {ad.manifestUrl}
                          </p>
                        </div>
                        <div className="flex items-center gap-3 shrink-0">
                          <button
                            type="button"
                            onClick={() =>
                              setAddons((prev) =>
                                prev.map((item, i) =>
                                  i === idx ? { ...item, enabled: !item.enabled } : item
                                )
                              )
                            }
                            className={`text-[12px] font-medium cursor-pointer ${
                              ad.enabled ? "text-[#ddf477]" : "text-[#f7f5ea]/40"
                            }`}
                          >
                            {ad.enabled ? "Ativa" : "Desativada"}
                          </button>
                          <button
                            type="button"
                            onClick={() =>
                              setAddons((prev) => prev.filter((_, i) => i !== idx))
                            }
                            className="text-[12px] font-medium text-[#ff8a8a] hover:opacity-80 cursor-pointer"
                          >
                            Remover
                          </button>
                        </div>
                      </div>
                    ))}
                  </div>
                )}

                <div className="space-y-3 rounded-[10px] border border-[#f7f5ea]/10 bg-[#f7f5ea]/[0.02] p-4">
                  <p className="text-[12px] font-semibold uppercase tracking-[0.07em] text-[#f7f5ea]/52">
                    Adicionar fonte HTTP
                  </p>
                  <div className="grid gap-3 sm:grid-cols-[1fr_2fr_auto] items-end">
                    <input
                      type="text"
                      maxLength={80}
                      placeholder="Nome (opcional)"
                      value={newAddonName}
                      onChange={(e) => setNewAddonName(e.target.value)}
                      className="wihub-input-line text-sm"
                    />
                    <input
                      type="url"
                      placeholder="https://.../manifest.json"
                      value={newAddonUrl}
                      onChange={(e) => {
                        setNewAddonUrl(e.target.value);
                        if (addonError) setAddonError("");
                      }}
                      className="wihub-input-line text-sm"
                    />
                    <button
                      type="button"
                      onClick={handleAddAddon}
                      className="shrink-0 rounded-full border border-[#ddf477]/45 px-4 py-2 text-[12.5px] font-semibold text-[#ddf477] hover:bg-[#ddf477]/10 transition-colors cursor-pointer"
                    >
                      + Adicionar
                    </button>
                  </div>
                  {addonError && <p className="text-[12px] text-[#ff8a8a]">{addonError}</p>}
                </div>
              </div>
            )}

            {/* Barra de salvamento */}
            <div className="flex flex-wrap items-center justify-between gap-4 border-t border-[#f7f5ea]/10 pt-5">
              <div className="text-[13px]">
                {prefsStatus && (
                  <span
                    className={
                      prefsStatus.type === "ok" ? "text-[#ddf477]" : "text-[#ff8a8a]"
                    }
                  >
                    {prefsStatus.text}
                  </span>
                )}
              </div>
              <button
                type="button"
                disabled={savingPrefs}
                onClick={() => void saveAccountPreferences()}
                className="wihub-btn-primary px-6 py-2.5 text-[13.5px]"
              >
                {savingPrefs ? "Salvando..." : "Salvar configurações da conta"}
              </button>
            </div>
          </div>
        </section>

        {/* ================= RENOVAÇÃO AUTOMÁTICA (SE ATIVA) ================= */}
        {autoRenew && props.autoRenewAmountCents && (
          <section className="grid gap-6 border-t border-[#f7f5ea]/10 py-10 lg:grid-cols-[260px_1fr] wihub-enter-2">
            <div>
              <h2 className="text-[13px] font-semibold uppercase tracking-[0.09em] text-[#f7f5ea]/55">
                Renovação mensal
              </h2>
            </div>
            <div className="flex flex-wrap items-center justify-between gap-4">
              <div>
                <p className="text-[15.5px] font-semibold text-[#f7f5ea]">
                  Ativa no cartão ·{" "}
                  <span className="wihub-tabular text-[#ddf477]">
                    {(props.autoRenewAmountCents / 100).toLocaleString("pt-BR", {
                      style: "currency",
                      currency: "BRL",
                    })}
                  </span>{" "}
                  por mês
                </p>
                <p className="mt-0.5 text-[13px] text-[#f7f5ea]/52">
                  Se cancelar, você continua usando normalmente todos os dias já liberados.
                </p>
              </div>

              <button
                type="button"
                disabled={busyId === "cancel-sub"}
                onClick={() => void cancelAutoRenew()}
                className="text-[13.5px] font-medium text-[#ff8a8a] hover:opacity-80 transition-opacity cursor-pointer"
              >
                {busyId === "cancel-sub" ? "Cancelando..." : "Cancelar renovação"}
              </button>
            </div>
          </section>
        )}

        {/* ================= DISPOSITIVOS VINCULADOS + PAPEL DE PAREDE POR TV ================= */}
        <section className="grid gap-6 border-t border-[#f7f5ea]/10 py-10 lg:grid-cols-[260px_1fr] wihub-enter-2">
          <div className="space-y-1.5">
            <h2 className="text-[13px] font-semibold uppercase tracking-[0.09em] text-[#f7f5ea]/55">
              TVs conectadas
            </h2>
            <p className="wihub-tabular text-[13px] text-[#f7f5ea]/42">
              {devices.length} de {props.maxDevices} utilizadas
            </p>
            <p className="text-[12px] leading-[1.5] text-[#f7f5ea]/36 pt-1">
              Você pode enviar uma foto diferente para cada TV — a imagem é entregue e salva
              localmente no aparelho.
            </p>
          </div>

          <div>
            {devices.length === 0 ? (
              <div className="space-y-3">
                <p className="text-[15px] text-[#f7f5ea]/62">
                  Nenhuma TV vinculada a esta conta no momento.
                </p>
                <Link href="/ativar" className="wihub-link-arrow text-[14px]">
                  <span>Digitar código WIH-XXXX da TV</span>
                  <svg
                    viewBox="0 0 20 20"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.8"
                    className="h-4 w-4"
                  >
                    <path
                      strokeLinecap="round"
                      strokeLinejoin="round"
                      d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5"
                    />
                  </svg>
                </Link>
              </div>
            ) : (
              <div className="divide-y divide-[#f7f5ea]/10 border-b border-[#f7f5ea]/10">
                {devices.map((d) => {
                  const armed = confirmUnlinkId === d.id;
                  const isEditingWall = editingDeviceId === d.id;
                  const wallInfo = describeDeviceWallpaper(d.wallpaper);
                  const notice =
                    deviceWallNotice?.deviceId === d.id ? deviceWallNotice : null;

                  return (
                    <div key={d.id} className="py-4 first:pt-0">
                      <div className="flex flex-wrap items-center justify-between gap-4">
                        <div className="flex items-center gap-3.5 min-w-0">
                          <div className="h-10 w-16 shrink-0 overflow-hidden rounded-[6px] border border-[#f7f5ea]/12 bg-[#0d191c] flex items-center justify-center">
                            {wallInfo.preview ? (
                              /* eslint-disable-next-line @next/next/no-img-element */
                              <img
                                src={wallInfo.preview}
                                alt=""
                                className="h-full w-full object-cover block"
                              />
                            ) : (
                              <span className="text-[10px] font-semibold uppercase text-[#ddf477]/80">
                                Foto
                              </span>
                            )}
                          </div>
                          <div className="min-w-0">
                            <p className="text-[15.5px] font-medium text-[#f7f5ea] truncate">
                              {d.device_name}
                            </p>
                            <p className="wihub-tabular mt-0.5 text-[12.5px] text-[#f7f5ea]/45">
                              {d.app_version ? `WiHub v${d.app_version} · ` : ""}
                              Último acesso em{" "}
                              {new Date(d.last_seen_at).toLocaleDateString("pt-BR")}
                            </p>
                            <p className="mt-0.5 text-[12px] text-[#f7f5ea]/60">
                              Fundo: {wallInfo.label}
                              {wallInfo.badge && (
                                <span
                                  className={`ml-2 inline-block rounded-full px-2 py-0.5 text-[10.5px] font-semibold ${
                                    d.wallpaper.hasPendingImage
                                      ? "bg-amber-300/15 text-amber-200"
                                      : "bg-[#ddf477]/12 text-[#ddf477]"
                                  }`}
                                >
                                  {wallInfo.badge}
                                </span>
                              )}
                            </p>
                          </div>
                        </div>

                        <div className="flex items-center gap-4 shrink-0">
                          <button
                            type="button"
                            onClick={() =>
                              setEditingDeviceId(isEditingWall ? null : d.id)
                            }
                            className={`text-[13px] font-medium transition-colors cursor-pointer ${
                              isEditingWall
                                ? "text-[#ddf477]"
                                : "text-[#f7f5ea]/68 hover:text-[#f7f5ea]"
                            }`}
                          >
                            {isEditingWall ? "Fechar fundo" : "Papel de parede"}
                          </button>

                          {armed ? (
                            <div className="flex items-center gap-3">
                              <button
                                type="button"
                                onClick={() => setConfirmUnlinkId(null)}
                                className="text-[12.5px] text-[#f7f5ea]/50 hover:text-[#f7f5ea] cursor-pointer"
                              >
                                Manter
                              </button>
                              <button
                                type="button"
                                disabled={busyId === d.id}
                                onClick={() => void unlinkDevice(d.id)}
                                className="text-[13px] font-semibold text-[#ff8a8a] hover:opacity-80 cursor-pointer"
                              >
                                {busyId === d.id ? "Removendo..." : "Confirmar"}
                              </button>
                            </div>
                          ) : (
                            <button
                              type="button"
                              onClick={() => setConfirmUnlinkId(d.id)}
                              className="text-[13px] font-medium text-[#f7f5ea]/45 hover:text-[#ff8a8a] transition-colors cursor-pointer"
                            >
                              Desvincular
                            </button>
                          )}
                        </div>
                      </div>

                      {/* Painel expansível de papel de parede por dispositivo */}
                      {isEditingWall && (
                        <div className="mt-4 space-y-4 rounded-[12px] border border-[#f7f5ea]/12 bg-[#0b1315]/75 p-4">
                          <div className="flex flex-wrap items-center justify-between gap-3">
                            <p className="text-[13px] font-semibold text-[#f7f5ea]">
                              Papel de parede exclusivo para {d.device_name}
                            </p>
                            <div className="flex flex-wrap items-center gap-2">
                              <button
                                type="button"
                                disabled={deviceWallBusy}
                                onClick={() =>
                                  void updateDeviceBuiltInWallpaper(d.id, "inherit", "auto")
                                }
                                className={`rounded-full border px-3 py-1 text-[11.5px] font-medium cursor-pointer ${
                                  d.wallpaper.mode === "inherit"
                                    ? "border-[#ddf477] text-[#ddf477]"
                                    : "border-[#f7f5ea]/18 text-[#f7f5ea]/65 hover:text-[#f7f5ea]"
                                }`}
                              >
                                Padrão da conta
                              </button>
                              <button
                                type="button"
                                disabled={deviceWallBusy}
                                onClick={() =>
                                  void updateDeviceBuiltInWallpaper(d.id, "auto", "auto")
                                }
                                className={`rounded-full border px-3 py-1 text-[11.5px] font-medium cursor-pointer ${
                                  d.wallpaper.mode === "auto"
                                    ? "border-[#ddf477] text-[#ddf477]"
                                    : "border-[#f7f5ea]/18 text-[#f7f5ea]/65 hover:text-[#f7f5ea]"
                                }`}
                              >
                                Automático (Dia & Noite)
                              </button>
                            </div>
                          </div>

                          {/* Upload de foto personalizada -> fila efêmera -> armazenamento local na TV */}
                          <div className="flex flex-wrap items-center justify-between gap-3 rounded-[10px] border border-dashed border-[#ddf477]/35 bg-[#ddf477]/[0.04] px-4 py-3">
                            <div className="space-y-0.5">
                              <p className="text-[13px] font-semibold text-[#f7f5ea]">
                                Enviar foto personalizada para esta TV
                              </p>
                              <p className="text-[11.5px] text-[#f7f5ea]/55">
                                Otimizada automaticamente para Full HD e armazenada localmente no
                                aparelho assim que ele sincronizar.
                              </p>
                            </div>
                            <div>
                              <input
                                ref={fileInputRef}
                                type="file"
                                accept="image/*"
                                className="hidden"
                                onChange={(e) =>
                                  void handleCustomPhotoSelected(
                                    d.id,
                                    e.target.files?.[0] ?? null
                                  )
                                }
                              />
                              <button
                                type="button"
                                disabled={deviceWallBusy}
                                onClick={() => fileInputRef.current?.click()}
                                className="rounded-full bg-[#ddf477] px-4 py-2 text-[12.5px] font-bold text-[#061114] hover:opacity-90 disabled:opacity-50 cursor-pointer"
                              >
                                {deviceWallBusy ? "Enviando..." : "Escolher foto"}
                              </button>
                            </div>
                          </div>

                          {notice && (
                            <p
                              className={`text-[12.5px] ${
                                notice.type === "ok" ? "text-[#ddf477]" : "text-[#ff8a8a]"
                              }`}
                            >
                              {notice.text}
                            </p>
                          )}

                          {/* Galeria nativa para este dispositivo */}
                          <div className="space-y-2.5">
                            <div className="flex items-center gap-4 text-[11.5px] text-[#f7f5ea]/50">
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
                                  onClick={() => setDeviceWallFilter(f.id)}
                                  className={`cursor-pointer ${
                                    deviceWallFilter === f.id
                                      ? "text-[#ddf477] font-semibold"
                                      : "hover:text-[#f7f5ea]/85"
                                  }`}
                                >
                                  {f.label}
                                </button>
                              ))}
                            </div>

                            <div className="grid grid-cols-3 sm:grid-cols-5 gap-2 max-h-[200px] overflow-y-auto pr-1">
                              {filteredDeviceWalls.map((w) => {
                                const selected =
                                  d.wallpaper.mode === "fixed" &&
                                  d.wallpaper.wallpaperId === w.id;
                                return (
                                  <button
                                    key={w.id}
                                    type="button"
                                    disabled={deviceWallBusy}
                                    onClick={() =>
                                      void updateDeviceBuiltInWallpaper(d.id, "fixed", w.id)
                                    }
                                    className="text-left cursor-pointer"
                                  >
                                    <div
                                      className={`aspect-[16/10] overflow-hidden rounded-[6px] ${
                                        selected
                                          ? "ring-2 ring-[#ddf477]"
                                          : "opacity-72 hover:opacity-100"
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
                                      className={`mt-1 block truncate text-[10.5px] ${
                                        selected
                                          ? "text-[#ddf477] font-semibold"
                                          : "text-[#f7f5ea]/52"
                                      }`}
                                    >
                                      {w.short}
                                    </span>
                                  </button>
                                );
                              })}
                            </div>
                          </div>
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </section>

        {/* ================= HISTÓRICO DE APOIOS ================= */}
        <section className="grid gap-6 border-t border-[#f7f5ea]/10 py-10 lg:grid-cols-[260px_1fr] wihub-enter-3">
          <div className="space-y-1.5">
            <h2 className="text-[13px] font-semibold uppercase tracking-[0.09em] text-[#f7f5ea]/55">
              Histórico de apoios
            </h2>
            <p className="text-[13px] text-[#f7f5ea]/42">Contribuições registradas</p>
          </div>

          <div>
            {props.payments.length === 0 ? (
              <p className="text-[15px] text-[#f7f5ea]/55">
                Nenhuma contribuição registrada ainda.
              </p>
            ) : (
              <div className="divide-y divide-[#f7f5ea]/10 border-b border-[#f7f5ea]/10">
                {props.payments.map((p) => {
                  const statusText =
                    p.status === "approved"
                      ? "Confirmado"
                      : p.status === "pending"
                      ? "Aguardando"
                      : "Não concluído";
                  const dotColor =
                    p.status === "approved"
                      ? "bg-[#ddf477]"
                      : p.status === "pending"
                      ? "bg-amber-300"
                      : "bg-[#ff8a8a]";

                  return (
                    <div
                      key={p.id}
                      className="flex items-center justify-between gap-4 py-4 first:pt-0"
                    >
                      <div>
                        <p className="wihub-tabular text-[15.5px] font-semibold text-[#f7f5ea]">
                          {(p.amount_cents / 100).toLocaleString("pt-BR", {
                            style: "currency",
                            currency: "BRL",
                          })}
                          <span className="ml-2 font-normal text-[#f7f5ea]/52">
                            via{" "}
                            {p.method === "pix"
                              ? "PIX"
                              : p.method === "card_recurring"
                              ? "Cartão recorrente"
                              : "Cartão"}
                          </span>
                        </p>
                        <p className="wihub-tabular mt-0.5 text-[12.5px] text-[#f7f5ea]/44">
                          {new Date(p.created_at).toLocaleDateString("pt-BR")} · +{p.days_granted}{" "}
                          dias
                        </p>
                      </div>

                      <span className="inline-flex items-center gap-2 text-[12.5px] font-medium text-[#f7f5ea]/75 shrink-0">
                        <span className={`h-1.5 w-1.5 rounded-full ${dotColor}`} />
                        {statusText}
                      </span>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </section>
      </div>
    </div>
  );
}
