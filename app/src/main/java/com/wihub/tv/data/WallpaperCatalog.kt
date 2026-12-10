package com.wihub.tv.data

import java.util.Calendar

data class WallpaperEntry(
    val id: String,
    val label: String,
    val assetPath: String,
    val isNight: Boolean
)

/**
 * Manages WiHub's 19 curated high-res WebP wallpapers with automatic Day/Night switching
 * (Day: 06:00-17:59, Night: 18:00-05:59) and gentle time-based rotation.
 */
object WallpaperCatalog {

    val dayWallpapers = listOf(
        WallpaperEntry("day_lencois", "Lençóis Maranhenses (Dia)", "wallpapers/day_lencois.webp", false),
        WallpaperEntry("day_spiral", "Espiral de Porcelana (Dia)", "wallpapers/day_spiral.webp", false),
        WallpaperEntry("day_silk_wave", "Fibras Translúcidas (Dia)", "wallpapers/day_silk_wave.webp", false),
        WallpaperEntry("day_pleated_silk", "Seda Coral (Dia)", "wallpapers/day_pleated_silk.webp", false),
        WallpaperEntry("day_glass_discs", "Lentes Âmbar (Dia)", "wallpapers/day_glass_discs.webp", false),
        WallpaperEntry("day_ginkgo", "Ginkgo Dourado (Dia)", "wallpapers/day_ginkgo.webp", false),
        WallpaperEntry("day_ribbon_aqua", "Onda Cristalina (Dia)", "wallpapers/day_ribbon_aqua.webp", false),
        WallpaperEntry("day_coast", "Litoral ao Amanhecer (Dia)", "wallpapers/day_coast.webp", false),
        WallpaperEntry("day_ribbon_lime", "Onda Lima (Dia)", "wallpapers/day_ribbon_lime.webp", false),
        WallpaperEntry("day_leaf", "Folha Solar (Dia)", "wallpapers/day_leaf.webp", false)
    )

    val nightWallpapers = listOf(
        WallpaperEntry("night_lencois", "Lençóis sob o Luar (Noite)", "wallpapers/night_lencois.webp", true),
        WallpaperEntry("night_spiral", "Espiral Petróleo (Noite)", "wallpapers/night_spiral.webp", true),
        WallpaperEntry("night_silk_wave", "Fios Noturnos (Noite)", "wallpapers/night_silk_wave.webp", true),
        WallpaperEntry("night_pleated_silk", "Seda Vinho (Noite)", "wallpapers/night_pleated_silk.webp", true),
        WallpaperEntry("night_glass_discs", "Lentes Violeta (Noite)", "wallpapers/night_glass_discs.webp", true),
        WallpaperEntry("night_ginkgo", "Ginkgo ao Luar (Noite)", "wallpapers/night_ginkgo.webp", true),
        WallpaperEntry("night_ribbon_blue", "Onda Noturna (Noite)", "wallpapers/night_ribbon_blue.webp", true),
        WallpaperEntry("night_coast", "Litoral sob a Lua (Noite)", "wallpapers/night_coast.webp", true),
        WallpaperEntry("night_leaf", "Folha ao Luar (Noite)", "wallpapers/night_leaf.webp", true)
    )

    val all: List<WallpaperEntry> = dayWallpapers + nightWallpapers

    fun isNightHour(hourOfDay: Int): Boolean = hourOfDay < 6 || hourOfDay >= 18

    /**
     * Resolves which built-in wallpaper should be displayed right now.
     * In "auto" mode, picks a light wallpaper during daytime and a dark wallpaper at night,
     * rotating smoothly based on the current hour + day slot.
     */
    fun resolve(wallpaperId: String, hourOfDay: Int = currentHour(), slotOffset: Int = 0): WallpaperEntry {
        if (wallpaperId != "auto") {
            all.firstOrNull { it.id == wallpaperId }?.let { return it }
        }
        val pool = if (isNightHour(hourOfDay)) nightWallpapers else dayWallpapers
        val idx = (hourOfDay + slotOffset).mod(pool.size)
        return pool[idx]
    }

    fun nextWallpaperId(currentId: String, hasCustom: Boolean): String {
        val cycle = buildList {
            add("auto")
            all.forEach { add(it.id) }
            if (hasCustom) add("custom")
        }
        val idx = cycle.indexOf(currentId)
        return cycle[(idx + 1).mod(cycle.size)]
    }

    fun labelFor(id: String): String = when (id) {
        "auto" -> "Automático (Dia / Noite)"
        "custom" -> "Personalizado"
        else -> all.firstOrNull { it.id == id }?.label ?: "Automático (Dia / Noite)"
    }

    private fun currentHour(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
}
