package com.wihub.tv

import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.MediaItemSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryHubShelvesTests {

    private fun dramaItem(
        idx: Int,
        year: Int,
        rating: String = "7.8",
        poster: String = "https://img/$idx.jpg",
        releasedAt: String = ""
    ) = MediaItemSummary(
        id = "tt${1000000 + idx}",
        type = "movie",
        name = "Drama Title $idx",
        posterUrl = poster,
        backgroundUrl = "",
        releaseInfo = year.toString(),
        imdbRating = rating,
        description = "",
        genres = listOf("Drama"),
        releasedAt = releasedAt
    )

    @Test
    fun buildsMultipleRowsWithPopularReleasesTopRatedAndExploreShelves() {
        val nowMs = 1797440210000L // Dec 2026
        val page1 = (1..36).map { i ->
            val year = if (i <= 10) 2026 else 2022
            dramaItem(i, year = year, rating = String.format("%.1f", 6.5 + (i % 30) * 0.1).replace(',', '.'))
        }
        val page2 = (37..75).map { i ->
            dramaItem(i, year = 2020, rating = "7.2")
        }
        val topRated = (101..120).map { i ->
            dramaItem(i, year = 1998, rating = "8.9")
        }
        // Upcoming movie in 2027 should be excluded from released category rows
        val upcoming = dramaItem(999, year = 2027, rating = "", releasedAt = "2027-06-15T00:00:00.000Z")
        // Imageless item should be excluded
        val noArt = dramaItem(998, year = 2026, rating = "8.0", poster = "")

        val shelves = CatalogCacheManager.buildCategoryHubShelves(
            labelPt = "Drama",
            popularPage1 = page1 + upcoming + noArt,
            popularPage2 = page2,
            topRatedPage = topRated,
            targetYear = 2026,
            nowMs = nowMs
        )

        assertTrue("Expected at least 5 rows for Drama, got ${shelves.size}", shelves.size >= 5)
        assertEquals("Populares em Drama", shelves[0].title)
        assertEquals("Lançamentos em Drama", shelves[1].title)
        assertTrue(shelves[1].showRankBadges)
        assertEquals("Mais bem avaliados em Drama", shelves[2].title)
        assertEquals("Explorar Drama", shelves[3].title)
        assertEquals("Mais títulos em Drama", shelves[4].title)

        // Verify upcoming & imageless items were excluded everywhere
        val allIds = shelves.flatMap { it.items }.map { it.id }
        assertFalse(allIds.contains("tt1000999"))
        assertFalse(allIds.contains("tt1000998"))

        // Verify Lançamentos contains 2026 releases
        assertTrue(shelves[1].items.all { it.releaseYearInt() == 2026 })

        // Verify Explore rows do not duplicate items already shown in Populares or Lançamentos
        val primaryIds = (shelves[0].items + shelves[1].items).map { it.id }.toSet()
        val exploreIds = shelves[3].items.map { it.id }.toSet()
        assertTrue(exploreIds.intersect(primaryIds).isEmpty())
    }
}
