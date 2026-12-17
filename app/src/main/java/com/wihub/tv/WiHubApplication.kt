package com.wihub.tv

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.data.RemoteRulesHolder
import com.wihub.tv.network.NetworkModule
import com.wihub.tv.telemetry.CrashAndExitMonitor
import com.wihub.tv.telemetry.PosterFailureAggregator
import com.wihub.tv.telemetry.TelemetryReporter
import com.wihub.tv.ui.AcrylicBackdrop
import java.io.File

/**
 * Custom Application managing shared networking, bounded Coil image caches (12-15% heap capped at 20 MiB / 48 MiB disk),
 * low-RAM decode parallelism limits, and non-disruptive memory trimming under TV RAM pressure.
 */
class WiHubApplication : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        NetworkModule.init(this)
        RemoteRulesHolder.loadFromStore(this)
        BillingManager.init(this)
        TelemetryReporter.init(this)
        CrashAndExitMonitor.init(this)
    }

    override fun newImageLoader(): ImageLoader {
        NetworkModule.init(this)
        val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager
        val maxHeapBytes = Runtime.getRuntime().maxMemory()
        val isLowRam = (am?.isLowRamDevice == true) || maxHeapBytes <= LOW_RAM_HEAP_THRESHOLD_BYTES
        val memFraction = if (isLowRam) 0.12 else 0.15
        val memCacheBytes = (maxHeapBytes * memFraction).toLong()
            .coerceIn(MIN_MEM_CACHE_BYTES, MAX_MEM_CACHE_BYTES)
            .toInt()

        return ImageLoader.Builder(this)
            .okHttpClient { NetworkModule.coilClient }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizeBytes(memCacheBytes)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "coil_image_cache"))
                    .maxSizeBytes(48L * 1024L * 1024L)
                    .build()
            }
            .apply {
                if (isLowRam) {
                    bitmapFactoryMaxParallelism(2)
                }
            }
            .allowRgb565(true)
            .crossfade(false)
            .respectCacheHeaders(false)
            .build()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        CrashAndExitMonitor.recordTrimMemory(level)
        // Do NOT clear Coil memory cache or translation cache during foreground RUNNING_LOW / RUNNING_CRITICAL,
        // which fire routinely on 1 GB TVs and cause visible poster flashing & EN->PT reloads.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            PosterFailureAggregator.shared.flushIfPending()
            trimAllCaches()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            PosterFailureAggregator.shared.flushIfPending()
            runCatching { Coil.imageLoader(this).memoryCache?.clear() }
            AcrylicBackdrop.trimWindowBlur()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        CrashAndExitMonitor.recordLowMemory()
        trimAllCaches()
    }

    private fun trimAllCaches() {
        runCatching { Coil.imageLoader(this).memoryCache?.clear() }
        AcrylicBackdrop.trimWindowBlur()
        CatalogCacheManager.trimMemory()
    }

    companion object {
        private const val LOW_RAM_HEAP_THRESHOLD_BYTES = 192L * 1024L * 1024L
        private const val MIN_MEM_CACHE_BYTES = 4L * 1024L * 1024L
        private const val MAX_MEM_CACHE_BYTES = 20L * 1024L * 1024L
    }
}
