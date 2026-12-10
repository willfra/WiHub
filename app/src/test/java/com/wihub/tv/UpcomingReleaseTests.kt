package com.wihub.tv

import com.wihub.tv.catalog.CatalogAggregator
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.ReleaseDateUtils
import com.wihub.tv.catalog.ResolvedStream
import com.wihub.tv.catalog.StremioAddonClient
import com.wihub.tv.catalog.TheatricalStatus
import com.wihub.tv.catalog.UpcomingCatalogClient
import com.wihub.tv.data.LibraryEntry
import com.wihub.tv.data.WatchNowKind
import com.wihub.tv.data.WatchProgressDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class UpcomingReleaseTests {

    private val utc = ZoneOffset.UTC

    private fun msOf(year: Int, month: Int, day: Int): Long =
        LocalDate.of(year, month, day).atTime(12, 0).toInstant(utc).toEpochMilli()

    @Test
    fun classifiesUpcomingDatesAndFormatsBadgesAndCountdowns() {
        val now = msOf(2026, 12, 9)

        assertTrue(ReleaseDateUtils.isUpcoming("2026-12-18T00:00:00.000Z", "2026", now, utc))
        assertTrue(ReleaseDateUtils.isUpcoming("2026-12-10", "2026", now, utc))
        assertTrue(ReleaseDateUtils.isUpcoming("", "2027", now, utc))
        assertFalse(ReleaseDateUtils.isUpcoming("2026-12-09T00:00:00.000Z", "2026", now, utc))
        assertFalse(ReleaseDateUtils.isUpcoming("2026-11-20T00:00:00.000Z", "2026", now, utc))
        // Ongoing series started in 2022 with end year 2027 is NOT upcoming
        assertFalse(ReleaseDateUtils.isUpcoming("", "2022–2027", now, utc))
        assertFalse(ReleaseDateUtils.isUpcoming("", "", now, utc))

        assertEquals(9, ReleaseDateUtils.daysUntilRelease("2026-12-18T00:00:00.000Z", now, utc))
        assertEquals("AMANHÃ", ReleaseDateUtils.formatPosterBadge("2026-12-10", "2026", now, utc))
        assertEquals("EM 9 DIAS", ReleaseDateUtils.formatPosterBadge("2026-12-18T00:00:00.000Z", "2026", now, utc))
        assertEquals("28/12", ReleaseDateUtils.formatPosterBadge("2026-12-28", "2026", now, utc))
        assertEquals("MAI 2027", ReleaseDateUtils.formatPosterBadge("2027-05-28", "2027", now, utc))
        assertEquals("EM 2027", ReleaseDateUtils.formatPosterBadge("", "2027", now, utc))

        assertEquals(
            "Estreia em 18/12/2026 · Faltam 9 dias",
            ReleaseDateUtils.formatDetailCountdown("2026-12-18T00:00:00.000Z", "2026", now, utc)
        )
        assertEquals(
            "Estreia amanhã · 10/12/2026",
            ReleaseDateUtils.formatDetailCountdown("2026-12-10", "2026", now, utc)
        )
        assertEquals(
            "Estreia prevista para 2027",
            ReleaseDateUtils.formatDetailCountdown("", "2027", now, utc)
        )
    }

    @Test
    fun detectsTheatricalCamOnlyAndNoDigitalWindowAccurately() {
        val now = msOf(2026, 12, 9)
        val recentMovie = MediaItemSummary(
            id = "tt1000001",
            type = "movie",
            name = "Filme Recente",
            posterUrl = "",
            backgroundUrl = "",
            releaseInfo = "2026",
            imdbRating = "7.5",
            description = "",
            releasedAt = "2026-11-25T00:00:00.000Z"
        )
        val camStream = ResolvedStream("FenixFlix", "FenixFlix HDCAM · Dublado", "https://a/cam.mp4", null)
        val hdStream = ResolvedStream("FenixFlix", "FenixFlix 1080p · Dublado", "https://a/hd.mp4", null)

        assertEquals(
            TheatricalStatus.CAM_ONLY,
            ReleaseDateUtils.detectTheatricalStatus(recentMovie, listOf(camStream), now, utc)
        )
        assertEquals(
            TheatricalStatus.NONE,
            ReleaseDateUtils.detectTheatricalStatus(recentMovie, listOf(hdStream, camStream), now, utc)
        )
        assertEquals(
            TheatricalStatus.NO_DIGITAL_YET,
            ReleaseDateUtils.detectTheatricalStatus(recentMovie, emptyList(), now, utc)
        )

        val oldMovie = recentMovie.copy(releaseInfo = "2014", releasedAt = "2014-11-07T00:00:00.000Z")
        assertEquals(
            TheatricalStatus.NONE,
            ReleaseDateUtils.detectTheatricalStatus(oldMovie, emptyList(), now, utc)
        )
        assertEquals(
            TheatricalStatus.NONE,
            ReleaseDateUtils.detectTheatricalStatus(oldMovie, listOf(camStream), now, utc)
        )

        val futureMovie = recentMovie.copy(releasedAt = "2026-12-25T00:00:00.000Z")
        assertEquals(
            TheatricalStatus.NONE,
            ReleaseDateUtils.detectTheatricalStatus(futureMovie, emptyList(), now, utc)
        )
    }

    @Test
    fun parsesReleasedFieldInCatalogMetaAndEpisodes() {
        val catalogJson = """
            {
              "metas": [
                {
                  "id": "tt21357150",
                  "type": "movie",
                  "name": "Avengers: Doomsday",
                  "releaseInfo": "2026",
                  "released": "2026-12-18T00:00:00.000Z"
                }
              ]
            }
        """.trimIndent()
        val parsedCat = StremioAddonClient.parseCatalogJson(catalogJson, "movie")
        assertEquals(1, parsedCat.size)
        assertEquals("2026-12-18T00:00:00.000Z", parsedCat[0].releasedAt)

        val metaJson = """
            {
              "meta": {
                "id": "tt9999999",
                "type": "series",
                "name": "Future Show",
                "releaseInfo": "2026–",
                "released": "2026-10-01T00:00:00.000Z",
                "videos": [
                  {"id": "tt9999999:1:1", "season": 1, "episode": 1, "name": "Pilot", "released": "2026-10-01T00:00:00.000Z"},
                  {"id": "tt9999999:1:2", "season": 1, "episode": 2, "name": "Finale", "released": "2026-12-25T00:00:00.000Z"}
                ]
              }
            }
        """.trimIndent()
        val details = StremioAddonClient.parseMetaJson(metaJson, "series")!!
        val now = msOf(2026, 12, 9)
        assertEquals("2026-10-01T00:00:00.000Z", details.summary.releasedAt)
        assertFalse(details.episodes[0].isUpcoming(now))
        assertTrue(details.episodes[1].isUpcoming(now))
    }

    @Test
    fun parsesImdbComingSoonFiltersRereleasesAndRanksByPopularity() {
        val now = msOf(2026, 12, 9)
        val gqlJson = """
            {
              "data": {
                "comingSoon": {
                  "edges": [
                    {
                      "node": {
                        "id": "tt0997084",
                        "titleText": {"text": "Old Re-Release"},
                        "releaseDate": {"year": 2002, "month": 3, "day": 2},
                        "meterRanking": {"currentRank": 10},
                        "primaryImage": {"url": "https://img/old.jpg"}
                      }
                    },
                    {
                      "node": {
                        "id": "tt31378509",
                        "titleText": {"text": "Dune: Part Three"},
                        "releaseDate": {"year": 2026, "month": 12, "day": 18},
                        "meterRanking": {"currentRank": 18},
                        "primaryImage": {"url": "https://img/dune3.jpg"},
                        "titleGenres": {"genres": [{"genre": {"text": "Sci-Fi"}}]}
                      }
                    },
                    {
                      "node": {
                        "id": "tt21357150",
                        "titleText": {"text": "Avengers: Doomsday"},
                        "releaseDate": {"year": 2026, "month": 12, "day": 18},
                        "meterRanking": {"currentRank": 5},
                        "primaryImage": {"url": "https://img/doomsday.jpg"},
                        "titleGenres": {"genres": [{"genre": {"text": "Action"}}]}
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val list = UpcomingCatalogClient.parseComingSoonJson(gqlJson, "movie", limit = 10, nowMs = now, zone = utc)
        assertEquals(2, list.size)
        assertEquals("tt21357150", list[0].id)
        assertEquals("2026-12-18", list[0].releasedAt)
        assertEquals(listOf("Ação"), list[0].genres)
        assertEquals("tt31378509", list[1].id)
        assertEquals(listOf("Ficção Científica"), list[1].genres)
    }

    @Test
    fun partitionsAndExcludesUpcomingFromYearReleases() {
        val now = msOf(2026, 12, 9)
        val released = MediaItemSummary("tt1", "movie", "Released Hit", "p", "", "2026", "8.4", "", releasedAt = "2026-07-17")
        val upcoming = MediaItemSummary("tt2", "movie", "Future Blockbuster", "p", "", "2026", "", "", releasedAt = "2026-12-18")

        val (rel, up) = CatalogAggregator.partitionByRelease(listOf(released, upcoming), now)
        assertEquals(listOf("tt1"), rel.map { it.id })
        assertEquals(listOf("tt2"), up.map { it.id })

        val yearList = CatalogAggregator.buildYearReleases(
            imdbYearItems = listOf(released, upcoming),
            targetYear = 2026,
            limit = 10,
            nowMs = now
        )
        assertEquals(listOf("tt1"), yearList.map { it.id })
    }

    @Test
    fun selectsWatchNowCandidatePrioritizingJustReleasedReminders() {
        val now = msOf(2026, 12, 20)
        val normalLater = LibraryEntry(
            item = MediaItemSummary("tt1", "movie", "Clássico", "", "", "2014", "8.7", "", releasedAt = "2014-11-07"),
            savedAsUpcoming = false,
            addedAt = 300L
        )
        val justReleased = LibraryEntry(
            item = MediaItemSummary("tt2", "movie", "Vingadores", "", "", "2026", "", "", releasedAt = "2026-12-18"),
            savedAsUpcoming = true,
            addedAt = 200L
        )
        val stillFuture = LibraryEntry(
            item = MediaItemSummary("tt3", "movie", "Star Wars", "", "", "2027", "", "", releasedAt = "2027-05-28"),
            savedAsUpcoming = true,
            addedAt = 400L
        )

        val picked1 = WatchProgressDatabase.selectWatchNowCandidate(listOf(stillFuture, normalLater, justReleased), now)
        assertEquals(WatchNowKind.JUST_RELEASED, picked1?.kind)
        assertEquals("tt2", picked1?.item?.id)

        val picked2 = WatchProgressDatabase.selectWatchNowCandidate(listOf(stillFuture, normalLater), now)
        assertEquals(WatchNowKind.WATCH_LATER, picked2?.kind)
        assertEquals("tt1", picked2?.item?.id)

        val picked3 = WatchProgressDatabase.selectWatchNowCandidate(listOf(stillFuture), now)
        assertEquals(WatchNowKind.UPCOMING_REMINDER, picked3?.kind)
        assertEquals("tt3", picked3?.item?.id)
    }

    @Test
    fun diskCacheRoundTripsUpcomingAndReleasedAtAndReadsLegacyJson() {
        val legacyJson = """
            {
              "lastFullRefreshMs": 12345,
              "home": {
                "popularMovies": [
                  {"id": "tt1", "type": "movie", "name": "Interstellar", "releaseInfo": "2014", "imdbRating": "8.7"}
                ],
                "popularSeries": [],
                "recentMixed": [],
                "yearReleases": [],
                "topRated": [],
                "yearLabel": 2026,
                "updatedAtMs": 12345
              }
            }
        """.trimIndent()
        CatalogCacheManager.parseDiskCacheJson(legacyJson)
        val parsedLegacy = CatalogCacheManager.homeFlow.value!!
        assertEquals(1, parsedLegacy.popularMovies.size)
        assertTrue(parsedLegacy.upcoming.isEmpty())
        assertEquals("", parsedLegacy.popularMovies[0].releasedAt)

        val newJson = """
            {
              "lastFullRefreshMs": 99999,
              "home": {
                "popularMovies": [
                  {"id": "tt1", "type": "movie", "name": "Interstellar", "releaseInfo": "2014", "imdbRating": "8.7", "releasedAt": "2014-11-07"}
                ],
                "upcoming": [
                  {"id": "tt21357150", "type": "movie", "name": "Vingadores: Doutor Destino", "releaseInfo": "2026", "releasedAt": "2026-12-18"}
                ],
                "popularSeries": [],
                "recentMixed": [],
                "yearReleases": [],
                "topRated": [],
                "yearLabel": 2026,
                "updatedAtMs": 99999
              }
            }
        """.trimIndent()
        CatalogCacheManager.parseDiskCacheJson(newJson)
        val serialized = CatalogCacheManager.serializeDiskCacheJson()
        CatalogCacheManager.parseDiskCacheJson(serialized)
        val roundTripped = CatalogCacheManager.homeFlow.value!!
        assertEquals(1, roundTripped.upcoming.size)
        assertEquals("tt21357150", roundTripped.upcoming[0].id)
        assertEquals("2026-12-18", roundTripped.upcoming[0].releasedAt)
    }
}
