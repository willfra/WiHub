package com.wihub.tv

import com.wihub.tv.catalog.AddonCatalogClient
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.network.NetworkModule
import com.wihub.tv.ui.ImageUrlOptimizer
import com.wihub.tv.ui.PosterCatalogAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogLoadingTests {

    private fun sampleItem(
        id: String,
        type: String = "movie",
        name: String = "Filme $id",
        posterUrl: String = "https://image.tmdb.org/t/p/w342/$id.jpg",
        backgroundUrl: String = "https://image.tmdb.org/t/p/w1280/bg_$id.jpg",
        releaseInfo: String = "2025",
        imdbRating: String = "7.8",
        description: String = "Sinopse $id",
        logoUrl: String = "https://images.metahub.space/logo/medium/$id/img",
        sourceManifestUrl: String = AddonCatalogClient.FENIXFLIX_MANIFEST,
        releasedAt: String = "2025-05-01"
    ) = MediaItemSummary(
        id = id,
        type = type,
        name = name,
        posterUrl = posterUrl,
        backgroundUrl = backgroundUrl,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        description = description,
        logoUrl = logoUrl,
        sourceManifestUrl = sourceManifestUrl,
        releasedAt = releasedAt
    )

    @Test
    fun imageUrlOptimizerDownscalesAmazonAndTmdbFormats() {
        // Amazon/IMDb raw full-size URLs -> UX342 for poster, UX1280 for backdrop
        assertEquals(
            "https://m.media-amazon.com/images/M/MV5BMTk3ODA4Mjc0NF5BMl5BanBnXkFtZTgwNDc1MzQ2OTE@._V1_QL75_UX342_.jpg",
            ImageUrlOptimizer.optimizePosterUrl(
                "https://m.media-amazon.com/images/M/MV5BMTk3ODA4Mjc0NF5BMl5BanBnXkFtZTgwNDc1MzQ2OTE@._V1_.jpg"
            )
        )
        assertEquals(
            "https://m.media-amazon.com/images/M/MV5Babc@._V1_QL75_UX342_.jpg",
            ImageUrlOptimizer.optimizePosterUrl(
                "https://m.media-amazon.com/images/M/MV5Babc@._V1_FMjpg_UX2000_.jpg"
            )
        )
        assertEquals(
            "https://m.media-amazon.com/images/M/MV5Babc@._V1_QL80_UX1280_.jpg",
            ImageUrlOptimizer.optimizeBackdropUrl(
                "https://m.media-amazon.com/images/M/MV5Babc@._V1_.jpg"
            )
        )
        assertEquals(
            "https://m.media-amazon.com/images/M/MV5Babc@._V1_QL80_UX1280_.jpg",
            ImageUrlOptimizer.optimizeBackdropUrl(
                "https://m.media-amazon.com/images/M/MV5Babc@._V1_SX2400_CR0,0,2400,1350_AL_.jpg"
            )
        )

        // TMDB w600_and_h900_bestv2, w500 and original
        assertEquals(
            "https://image.tmdb.org/t/p/w342/poster.jpg",
            ImageUrlOptimizer.optimizePosterUrl("https://image.tmdb.org/t/p/w600_and_h900_bestv2/poster.jpg")
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w342/poster.jpg",
            ImageUrlOptimizer.optimizePosterUrl("https://image.tmdb.org/t/p/w500/poster.jpg")
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w342/poster.jpg",
            ImageUrlOptimizer.optimizePosterUrl("https://image.tmdb.org/t/p/original/poster.jpg")
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/backdrop.jpg",
            ImageUrlOptimizer.optimizeBackdropUrl("https://image.tmdb.org/t/p/original/backdrop.jpg")
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/backdrop.jpg",
            ImageUrlOptimizer.optimizeBackdropUrl("https://image.tmdb.org/t/p/w600_and_h900_bestv2/backdrop.jpg")
        )
    }

    @Test
    fun fallbackPosterUrlReturnsMetahubOnlyForImdbIds() {
        val movie = sampleItem(id = "tt0816692")
        assertEquals(
            "https://images.metahub.space/poster/medium/tt0816692/img",
            movie.fallbackPosterUrl()
        )

        val episodeScoped = sampleItem(id = "tt0944947:1:2", type = "series")
        assertEquals(
            "https://images.metahub.space/poster/medium/tt0944947/img",
            episodeScoped.fallbackPosterUrl()
        )

        val proprietary = sampleItem(id = "xtream-movie-source-42")
        assertNull(proprietary.fallbackPosterUrl())

        val blank = sampleItem(id = "")
        assertNull(blank.fallbackPosterUrl())
    }

    @Test
    fun mergeShelfStableRejectsEmptyOrDegradedIncomingLists() {
        val previous = (1..10).map { sampleItem(id = "tt00000$it") }

        // Empty incoming -> keep previous
        assertEquals(previous, CatalogCacheManager.mergeShelfStable(previous, emptyList()))

        // Degraded (< 60% of 10 -> 5 items) -> keep previous
        val degraded5 = (1..5).map { sampleItem(id = "tt99990$it") }
        assertEquals(previous, CatalogCacheManager.mergeShelfStable(previous, degraded5))

        // Threshold boundary (60% of 10 -> 6 items) -> accept incoming
        val healthy6 = (1..6).map { sampleItem(id = "tt88880$it") }
        assertEquals(healthy6, CatalogCacheManager.mergeShelfStable(previous, healthy6))

        // Small previous (< 5 items) -> accept non-empty incoming
        val smallPrev = (1..3).map { sampleItem(id = "tt10000$it") }
        val oneNew = listOf(sampleItem(id = "tt200001"))
        assertEquals(oneNew, CatalogCacheManager.mergeShelfStable(smallPrev, oneNew))

        // No previous -> accept incoming
        assertEquals(oneNew, CatalogCacheManager.mergeShelfStable(emptyList(), oneNew))
    }

    @Test
    fun stabilizeItemsPreservesDisplayedTitleSynopsisPosterAndLogoWhileUpdatingRatings() {
        val displayedPt = sampleItem(
            id = "tt0816692",
            name = "Interestelar",
            posterUrl = "https://images.metahub.space/poster/medium/tt0816692/img",
            description = "Uma equipe de exploradores viaja por um buraco de minhoca.",
            logoUrl = "https://images.metahub.space/logo/medium/tt0816692/img",
            imdbRating = "8.6",
            releaseInfo = "2014",
            releasedAt = "2014-11-06"
        )
        val incomingFromTmdbOrCinemeta = sampleItem(
            id = "TT0816692",
            name = "Interstellar",
            posterUrl = "https://image.tmdb.org/t/p/w342/different_poster.jpg",
            description = "A team of explorers travel through a wormhole.",
            logoUrl = "https://other/logo.png",
            imdbRating = "8.7",
            releaseInfo = "2014",
            releasedAt = "2014-11-07",
            sourceManifestUrl = AddonCatalogClient.CINEMETA_MANIFEST
        )
        val brandNew = sampleItem(
            id = "tt15239678",
            name = "Duna: Parte Dois",
            posterUrl = "https://image.tmdb.org/t/p/w342/dune2.jpg"
        )

        val result = CatalogCacheManager.stabilizeItems(
            previous = listOf(displayedPt),
            incoming = listOf(incomingFromTmdbOrCinemeta, brandNew)
        )
        assertEquals(2, result.size)

        // Already displayed item MUST keep PT title, synopsis, posterUrl, and logoUrl
        val kept = result[0]
        assertEquals("Interestelar", kept.name)
        assertEquals("Uma equipe de exploradores viaja por um buraco de minhoca.", kept.description)
        assertEquals("https://images.metahub.space/poster/medium/tt0816692/img", kept.posterUrl)
        assertEquals("https://images.metahub.space/logo/medium/tt0816692/img", kept.logoUrl)
        // Fresh rating updates cleanly
        assertEquals("8.7", kept.imdbRating)

        // Brand-new item passes through untouched
        assertEquals(brandNew, result[1])
    }

    @Test
    fun diffUtilChangePayloadsIsolateTextBadgesAndImageReloads() {
        val base = sampleItem(
            id = "tt0816692",
            name = "Interstellar",
            posterUrl = "https://image.tmdb.org/t/p/w500/abc.jpg",
            imdbRating = "8.6",
            releaseInfo = "2014"
        )

        // Equivalent URL after optimization (w500 -> w342) + identical fields -> null payload (no rebind)
        val sameOptimized = base.copy(posterUrl = "https://image.tmdb.org/t/p/w342/abc.jpg")
        assertNull(
            PosterCatalogAdapter.computeChangePayload(base, sameOptimized, oldPos = 0, newPos = 0, rankMode = false)
        )

        // Title-only change -> ONLY PAYLOAD_TEXT (never reloads poster!)
        val titleChanged = base.copy(name = "Interestelar")
        val textPayload = PosterCatalogAdapter.computeChangePayload(base, titleChanged, oldPos = 0, newPos = 0, rankMode = false)
        assertEquals(setOf(PosterCatalogAdapter.PAYLOAD_TEXT), textPayload)

        // Rating or rank position change -> ONLY PAYLOAD_BADGES (never reloads poster!)
        val ratingChanged = base.copy(imdbRating = "8.8")
        val badgePayload = PosterCatalogAdapter.computeChangePayload(base, ratingChanged, oldPos = 0, newPos = 0, rankMode = false)
        assertEquals(setOf(PosterCatalogAdapter.PAYLOAD_BADGES), badgePayload)

        val rankMovedPayload = PosterCatalogAdapter.computeChangePayload(base, base, oldPos = 0, newPos = 1, rankMode = true)
        assertEquals(setOf(PosterCatalogAdapter.PAYLOAD_BADGES), rankMovedPayload)

        // Poster URL change -> includes PAYLOAD_IMAGE
        val posterChanged = base.copy(posterUrl = "https://image.tmdb.org/t/p/w342/new_poster.jpg")
        val imagePayload = PosterCatalogAdapter.computeChangePayload(base, posterChanged, oldPos = 0, newPos = 0, rankMode = false)
        assertEquals(setOf(PosterCatalogAdapter.PAYLOAD_IMAGE), imagePayload)
    }

    @Test
    fun posterFallbackChainOrdersCandidatesSkipsFailedUrlsAndCapsCacheAt256() {
        PosterCatalogAdapter.clearFailedUrlsForTest()
        val item = sampleItem(
            id = "tt0816692",
            posterUrl = "https://m.media-amazon.com/images/M/MV5Babc@._V1_.jpg",
            backgroundUrl = "https://image.tmdb.org/t/p/original/bg.jpg"
        )
        val fullChain = PosterCatalogAdapter.buildPosterFallbackChain(item)
        assertEquals(
            listOf(
                "https://m.media-amazon.com/images/M/MV5Babc@._V1_QL75_UX342_.jpg",
                "https://images.metahub.space/poster/medium/tt0816692/img",
                "https://image.tmdb.org/t/p/w1280/bg.jpg"
            ),
            fullChain
        )

        // Skipping primary failed URL jumps straight to Metahub fallback
        val afterPrimaryFailed = PosterCatalogAdapter.buildPosterFallbackChain(
            item,
            failedUrls = setOf(fullChain[0])
        )
        assertEquals(listOf(fullChain[1], fullChain[2]), afterPrimaryFailed)

        // Failed URL cache is bounded at 256 entries
        repeat(300) { idx ->
            PosterCatalogAdapter.markUrlFailed("https://broken.example.com/$idx.jpg")
        }
        assertEquals(256, PosterCatalogAdapter.failedUrlCount())
        assertFalse(PosterCatalogAdapter.isUrlFailed("https://broken.example.com/0.jpg"))
        assertTrue(PosterCatalogAdapter.isUrlFailed("https://broken.example.com/299.jpg"))
        PosterCatalogAdapter.clearFailedUrlsForTest()
    }

    @Test
    fun diskLoadedBarrierWaitsForParseAndRespectsHomeAndGenreTtls() = runBlocking {
        CatalogCacheManager.resetDiskLoadBarrierForTest()
        val freshTs = 10_000_000L
        val json = """
            {
              "lastFullRefreshMs": $freshTs,
              "lastHomeRefreshMs": $freshTs,
              "lastGenresRefreshMs": $freshTs
            }
        """.trimIndent()

        var staleAfterBarrier: Boolean? = null
        val waiter = async(Dispatchers.Default) {
            CatalogCacheManager.awaitDiskLoadedBarrierForTest()
            staleAfterBarrier = CatalogCacheManager.isStale(nowMs = freshTs + 30 * 60 * 1000L)
        }
        val loader = launch(Dispatchers.Default) {
            delay(40L)
            CatalogCacheManager.loadDiskFromRawForTest(json)
        }
        waiter.await()
        loader.join()

        // Home TTL is 60 min: fresh at 30 min, stale at 61 min
        assertEquals(false, staleAfterBarrier)
        assertFalse(CatalogCacheManager.isStale(nowMs = freshTs + 59 * 60 * 1000L))
        assertTrue(CatalogCacheManager.isStale(nowMs = freshTs + 61 * 60 * 1000L))

        // Genre TTL is 6 h: fresh at 5h59m, stale at 6h01m
        assertFalse(CatalogCacheManager.areGenresStale(nowMs = freshTs + (6 * 60 - 1) * 60 * 1000L))
        assertTrue(CatalogCacheManager.areGenresStale(nowMs = freshTs + (6 * 60 + 1) * 60 * 1000L))
    }

    @Test
    fun networkModuleIsolatesDispatchersAndIptvCache() {
        val coil = NetworkModule.coilClient
        val catalog = NetworkModule.catalogClient
        val iptv = NetworkModule.iptvClient

        assertNotSame(coil.dispatcher, catalog.dispatcher)
        assertNotSame(coil.dispatcher, iptv.dispatcher)
        assertNotSame(catalog.dispatcher, iptv.dispatcher)

        assertEquals(12, coil.dispatcher.maxRequests)
        assertEquals(6, coil.dispatcher.maxRequestsPerHost)
        assertEquals(12_000, coil.readTimeoutMillis)

        assertEquals(10, catalog.dispatcher.maxRequests)
        assertEquals(5, catalog.dispatcher.maxRequestsPerHost)
        assertEquals(20_000, catalog.callTimeoutMillis)

        assertEquals(3, iptv.dispatcher.maxRequests)
        assertEquals(2, iptv.dispatcher.maxRequestsPerHost)
        assertNull(iptv.cache)
    }
}
