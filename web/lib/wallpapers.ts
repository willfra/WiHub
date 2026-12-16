export interface WallpaperOption {
  id: string;
  label: string;
  short: string;
  period: "auto" | "day" | "night";
  preview: string;
}

export const AUTO_WALLPAPER_OPTION: WallpaperOption = {
  id: "auto",
  label: "Automático (Dia & Noite)",
  short: "Automático",
  period: "auto",
  preview: "/images/wallpapers/night_lencois.webp",
};

/**
 * Mirrors `app/src/main/java/com/wihub/tv/data/WallpaperCatalog.kt` with exact IDs.
 */
export const NIGHT_WALLPAPERS: readonly WallpaperOption[] = [
  {
    id: "night_lencois",
    label: "Lençóis sob o Luar (Noite)",
    short: "Lençóis",
    period: "night",
    preview: "/images/wallpapers/night_lencois.webp",
  },
  {
    id: "night_spiral",
    label: "Espiral Petróleo (Noite)",
    short: "Espiral",
    period: "night",
    preview: "/images/wallpapers/night_spiral.webp",
  },
  {
    id: "night_silk_wave",
    label: "Fios Noturnos (Noite)",
    short: "Fios",
    period: "night",
    preview: "/images/wallpapers/night_silk_wave.webp",
  },
  {
    id: "night_pleated_silk",
    label: "Seda Vinho (Noite)",
    short: "Seda Vinho",
    period: "night",
    preview: "/images/wallpapers/night_pleated_silk.webp",
  },
  {
    id: "night_glass_discs",
    label: "Lentes Violeta (Noite)",
    short: "Lentes",
    period: "night",
    preview: "/images/wallpapers/night_glass_discs.webp",
  },
  {
    id: "night_ginkgo",
    label: "Ginkgo ao Luar (Noite)",
    short: "Ginkgo",
    period: "night",
    preview: "/images/wallpapers/night_ginkgo.webp",
  },
  {
    id: "night_ribbon_blue",
    label: "Onda Noturna (Noite)",
    short: "Onda Azul",
    period: "night",
    preview: "/images/wallpapers/night_ribbon_blue.webp",
  },
  {
    id: "night_coast",
    label: "Litoral sob a Lua (Noite)",
    short: "Litoral",
    period: "night",
    preview: "/images/wallpapers/night_coast.webp",
  },
  {
    id: "night_leaf",
    label: "Folha ao Luar (Noite)",
    short: "Folha",
    period: "night",
    preview: "/images/wallpapers/night_leaf.webp",
  },
] as const;

export const DAY_WALLPAPERS: readonly WallpaperOption[] = [
  {
    id: "day_lencois",
    label: "Lençóis Maranhenses (Dia)",
    short: "Lençóis",
    period: "day",
    preview: "/images/wallpapers/day_lencois.webp",
  },
  {
    id: "day_spiral",
    label: "Espiral de Porcelana (Dia)",
    short: "Porcelana",
    period: "day",
    preview: "/images/wallpapers/day_spiral.webp",
  },
  {
    id: "day_silk_wave",
    label: "Fibras Translúcidas (Dia)",
    short: "Fibras",
    period: "day",
    preview: "/images/wallpapers/day_silk_wave.webp",
  },
  {
    id: "day_pleated_silk",
    label: "Seda Coral (Dia)",
    short: "Coral",
    period: "day",
    preview: "/images/wallpapers/day_pleated_silk.webp",
  },
  {
    id: "day_glass_discs",
    label: "Lentes Âmbar (Dia)",
    short: "Âmbar",
    period: "day",
    preview: "/images/wallpapers/day_glass_discs.webp",
  },
  {
    id: "day_ginkgo",
    label: "Ginkgo Dourado (Dia)",
    short: "Ginkgo",
    period: "day",
    preview: "/images/wallpapers/day_ginkgo.webp",
  },
  {
    id: "day_ribbon_aqua",
    label: "Onda Cristalina (Dia)",
    short: "Cristal",
    period: "day",
    preview: "/images/wallpapers/day_ribbon_aqua.webp",
  },
  {
    id: "day_coast",
    label: "Litoral ao Amanhecer (Dia)",
    short: "Litoral",
    period: "day",
    preview: "/images/wallpapers/day_coast.webp",
  },
  {
    id: "day_ribbon_lime",
    label: "Onda Lima (Dia)",
    short: "Onda Lima",
    period: "day",
    preview: "/images/wallpapers/day_ribbon_lime.webp",
  },
  {
    id: "day_leaf",
    label: "Folha Solar (Dia)",
    short: "Folha",
    period: "day",
    preview: "/images/wallpapers/day_leaf.webp",
  },
] as const;

export const ALL_FIXED_WALLPAPERS: readonly WallpaperOption[] = [
  ...NIGHT_WALLPAPERS,
  ...DAY_WALLPAPERS,
];

export const ALL_WALLPAPER_OPTIONS: readonly WallpaperOption[] = [
  AUTO_WALLPAPER_OPTION,
  ...ALL_FIXED_WALLPAPERS,
];

export const VALID_WALLPAPER_IDS: ReadonlySet<string> = new Set(
  ALL_WALLPAPER_OPTIONS.map((w) => w.id)
);

export function isValidWallpaperId(id: string): boolean {
  return VALID_WALLPAPER_IDS.has(id);
}

export function findWallpaperOption(id: string): WallpaperOption {
  return ALL_WALLPAPER_OPTIONS.find((w) => w.id === id) ?? AUTO_WALLPAPER_OPTION;
}
