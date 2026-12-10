package com.wihub.tv

import android.app.Application
import android.content.ComponentCallbacks2
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.network.NetworkModule
import com.wihub.tv.ui.AcrylicBackdrop
import java.io.File

/**
 * Custom Application managing shared networking, bounded Coil image caches (12% heap / 48 MiB disk),
 * and active memory trimming under TV RAM pressure.
 */
class WiHubApplication : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        NetworkModule.init(this)
        BillingManager.init(this)
    }

    override fun newImageLoader(): ImageLoader {
        NetworkModule.init(this)
        return ImageLoader.Builder(this)
            .okHttpClient { NetworkModule.coilClient }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.12)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "coil_image_cache"))
                    .maxSizeBytes(48L * 1024L * 1024L)
                    .build()
            }
            .allowRgb565(true)
            .crossfade(false)
            .respectCacheHeaders(false)
            .build()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            AcrylicBackdrop.trimWindowBlur()
        } else if (
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            trimAllCaches()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        trimAllCaches()
    }

    private fun trimAllCaches() {
        runCatching { Coil.imageLoader(this).memoryCache?.clear() }
        AcrylicBackdrop.trimWindowBlur()
        CatalogCacheManager.trimMemory()
    }
}
