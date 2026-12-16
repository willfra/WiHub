package com.wihub.tv

import com.wihub.tv.catalog.AddonCatalogClient
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.SearchResultRanker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchResultRankerTests {

    private fun item(
        id: String,
        type: String,
        name: String,
        posterUrl: String = "https://image.tmdb.org/t/p/w500/$id.jpg",
        imdbRating: String = "",
        releaseInfo: String = "2020",
        sourceManifestUrl: String = AddonCatalogClient.CINEMETA_MANIFEST
    ) = MediaItemSummary(
        id = id,
        type = type,
        name = name,
        posterUrl = posterUrl,
        backgroundUrl = "",
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        description = "",
        sourceManifestUrl = sourceManifestUrl
    )

    @Test
    fun rickAndMortyPrioritizesVerifiedSeriesAndDropsUnratedImagelessJunkMovies() {
        val verifiedFenix = listOf(
            item(
                id = "tt2861424",
                type = "series",
                name = "Rick e Morty",
                imdbRating = "",
                releaseInfo = "2013",
                sourceManifestUrl = AddonCatalogClient.FENIXFLIX_MANIFEST
            ),
            item(
                id = "tt28466465",
                type = "series",
                name = "Rick and Morty: The Anime",
                imdbRating = "",
                releaseInfo = "2024",
                sourceManifestUrl = AddonCatalogClient.FENIXFLIX_MANIFEST
            )
        )
        val cinemeta = listOf(
            // Obscure unrated IMDb movie entries (zero playable sources)
            item(id = "tt15196144", type = "movie", name = "Rick and Morty: Samurai & Shogun", imdbRating = ""),
            item(id = "tt26255082", type = "movie", name = "Wild Rick and Morty Accusations Just Dropped", imdbRating = ""),
            item(id = "tt43193712", type = "movie", name = "Untitled Rick and Morty Film", posterUrl = "", imdbRating = ""),
            // Same series on Cinemeta carrying the IMDb rating (should enrich the FenixFlix item!)
            item(id = "tt2861424", type = "series", name = "Rick and Morty", imdbRating = "9.1", releaseInfo = "2013-")
        )

        val ranked = SearchResultRanker.rankAndFilter(
            query = "rick and morty",
            verifiedSourceHits = verifiedFenix,
            catalogHits = cinemeta
        )

        assertEquals(2, ranked.size)
        assertEquals("tt2861424", ranked[0].id)
        assertEquals("Rick e Morty", ranked[0].name) // PT-BR title preserved
        assertEquals("9.1", ranked[0].imdbRating) // Enriched with IMDb rating from Cinemeta
        assertEquals("tt28466465", ranked[1].id)
        assertFalse(ranked.any { it.id == "tt43193712" })
        assertFalse(ranked.any { it.id == "tt26255082" })
    }

    @Test
    fun keepsRatedCinemetaTitlesWithPostersAndDropsImagelessEntries() {
        val cinemeta = listOf(
            item(id = "tt0816692", type = "movie", name = "Interstellar", imdbRating = "8.7", releaseInfo = "2014"),
            item(id = "tt9990001", type = "movie", name = "Interstellar Fan Short", posterUrl = "", imdbRating = "7.5"),
            item(id = "tt9990002", type = "movie", name = "Interstellar Making Of Clip", imdbRating = "")
        )

        val ranked = SearchResultRanker.rankAndFilter(
            query = "interstellar",
            verifiedSourceHits = emptyList(),
            catalogHits = cinemeta
        )

        assertEquals(1, ranked.size)
        assertEquals("tt0816692", ranked.first().id)
    }

    @Test
    fun fallsBackToPosterItemsWhenStrictFilterWouldReturnEmpty() {
        val cinemeta = listOf(
            item(id = "tt1111111", type = "movie", name = "Indie Rare Film", imdbRating = ""),
            item(id = "tt2222222", type = "movie", name = "Indie Rare No Art", posterUrl = "", imdbRating = "")
        )

        val ranked = SearchResultRanker.rankAndFilter(
            query = "indie rare",
            verifiedSourceHits = emptyList(),
            catalogHits = cinemeta
        )

        assertEquals(1, ranked.size)
        assertEquals("tt1111111", ranked.first().id)
    }

    @Test
    fun autocompleteRanksPrefixMatchesFirstAndDeduplicatesAccents() {
        val suggestions = SearchResultRanker.buildAutocompleteSuggestions(
            query = "homem",
            localTitles = listOf("O Homem do Norte", "Homem-Aranha", "homem-aranha", "Homem de Ferro"),
            remoteTitles = listOf("Homem-Aranha: Sem Volta Para Casa", "Batman"),
            limit = 5
        )

        assertTrue(suggestions.isNotEmpty())
        assertEquals("Homem-Aranha", suggestions.first())
        assertFalse(suggestions.any { it.equals("Batman", ignoreCase = true) })
        assertEquals(4, suggestions.size)
    }
}
