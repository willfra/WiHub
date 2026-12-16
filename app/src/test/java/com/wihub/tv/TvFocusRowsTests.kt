package com.wihub.tv

import com.wihub.tv.ui.SearchRow
import com.wihub.tv.ui.TvFocusRows
import com.wihub.tv.ui.VisibleCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvFocusRowsTests {

    // -----------------------------------------------------------------------
    // selectBestVisibleIndex
    // -----------------------------------------------------------------------

    @Test
    fun selectBestVisibleIndex_ignoresOffscreenCardsUnderLeftFade() {
        val candidates = listOf(
            // Card escondido/cortado sob o fade esquerdo está exatamente em targetCenterX = 120,
            // mas não está completamente visível e DEVE ser ignorado.
            VisibleCandidate(index = 0, centerX = 120, completelyVisible = false),
            VisibleCandidate(index = 1, centerX = 280, completelyVisible = true),
            VisibleCandidate(index = 2, centerX = 440, completelyVisible = true),
            VisibleCandidate(index = 3, centerX = 600, completelyVisible = false)
        )

        val chosen = TvFocusRows.selectBestVisibleIndex(candidates, targetCenterX = 120)
        assertEquals(1, chosen)
    }

    @Test
    fun selectBestVisibleIndex_picksClosestCompletelyVisibleColumn() {
        val candidates = listOf(
            VisibleCandidate(index = 0, centerX = 150, completelyVisible = true),
            VisibleCandidate(index = 1, centerX = 310, completelyVisible = true),
            VisibleCandidate(index = 2, centerX = 470, completelyVisible = true),
            VisibleCandidate(index = 3, centerX = 630, completelyVisible = true)
        )

        assertEquals(2, TvFocusRows.selectBestVisibleIndex(candidates, targetCenterX = 455))
        assertEquals(0, TvFocusRows.selectBestVisibleIndex(candidates, targetCenterX = 0))
        assertEquals(3, TvFocusRows.selectBestVisibleIndex(candidates, targetCenterX = 999))
    }

    @Test
    fun selectBestVisibleIndex_breaksTiesStablyChoosingFirstCandidate() {
        val candidates = listOf(
            VisibleCandidate(index = 10, centerX = 200, completelyVisible = true),
            VisibleCandidate(index = 11, centerX = 300, completelyVisible = true)
        )

        // Distância 50 para ambos -> deve manter o primeiro (index 10) de forma determinística
        val chosen = TvFocusRows.selectBestVisibleIndex(candidates, targetCenterX = 250)
        assertEquals(10, chosen)
    }

    @Test
    fun selectBestVisibleIndex_returnsNullForEmptyOrNoCompletelyVisibleCandidates() {
        assertNull(TvFocusRows.selectBestVisibleIndex(emptyList(), targetCenterX = 200))

        val allPartial = listOf(
            VisibleCandidate(index = 0, centerX = 40, completelyVisible = false),
            VisibleCandidate(index = 1, centerX = 200, completelyVisible = false)
        )
        assertNull(TvFocusRows.selectBestVisibleIndex(allPartial, targetCenterX = 200))
    }

    @Test
    fun selectBestVisibleIndex_handlesExtremeCoordinatesWithoutOverflow() {
        val candidates = listOf(
            VisibleCandidate(index = 0, centerX = -100, completelyVisible = true),
            VisibleCandidate(index = 1, centerX = 500, completelyVisible = true)
        )

        assertEquals(1, TvFocusRows.selectBestVisibleIndex(candidates, targetCenterX = Int.MAX_VALUE))
        assertEquals(0, TvFocusRows.selectBestVisibleIndex(candidates, targetCenterX = Int.MIN_VALUE))
    }

    // -----------------------------------------------------------------------
    // resolveNextSearchRow
    // -----------------------------------------------------------------------

    @Test
    fun resolveNextSearchRow_traversesAllVisibleRowsInCanonicalOrder() {
        val allVisible = listOf(
            SearchRow.TOP_BAR,
            SearchRow.HISTORY,
            SearchRow.SUGGESTIONS,
            SearchRow.MEDIA,
            SearchRow.LIVE,
            SearchRow.APPS
        )

        assertEquals(SearchRow.HISTORY, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.TOP_BAR, +1))
        assertEquals(SearchRow.SUGGESTIONS, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.HISTORY, +1))
        assertEquals(SearchRow.MEDIA, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.SUGGESTIONS, +1))
        assertEquals(SearchRow.LIVE, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.MEDIA, +1))
        assertEquals(SearchRow.APPS, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.LIVE, +1))

        assertEquals(SearchRow.LIVE, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.APPS, -1))
        assertEquals(SearchRow.MEDIA, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.LIVE, -1))
        assertEquals(SearchRow.SUGGESTIONS, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.MEDIA, -1))
        assertEquals(SearchRow.HISTORY, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.SUGGESTIONS, -1))
        assertEquals(SearchRow.TOP_BAR, TvFocusRows.resolveNextSearchRow(allVisible, SearchRow.HISTORY, -1))
    }

    @Test
    fun resolveNextSearchRow_skipsHiddenOrEmptySectionsGoingDownAndUp() {
        // Sem histórico e sem TV ao vivo (e lista passada fora de ordem para validar ordenação canônica)
        val visible = listOf(
            SearchRow.APPS,
            SearchRow.TOP_BAR,
            SearchRow.MEDIA,
            SearchRow.SUGGESTIONS
        )

        assertEquals(SearchRow.SUGGESTIONS, TvFocusRows.resolveNextSearchRow(visible, SearchRow.TOP_BAR, +1))
        assertEquals(SearchRow.MEDIA, TvFocusRows.resolveNextSearchRow(visible, SearchRow.SUGGESTIONS, +1))
        assertEquals(SearchRow.APPS, TvFocusRows.resolveNextSearchRow(visible, SearchRow.MEDIA, +1))

        assertEquals(SearchRow.MEDIA, TvFocusRows.resolveNextSearchRow(visible, SearchRow.APPS, -1))
        assertEquals(SearchRow.SUGGESTIONS, TvFocusRows.resolveNextSearchRow(visible, SearchRow.MEDIA, -1))
        assertEquals(SearchRow.TOP_BAR, TvFocusRows.resolveNextSearchRow(visible, SearchRow.SUGGESTIONS, -1))
    }

    @Test
    fun resolveNextSearchRow_clampsAtTopAndBottomVisibleRowsNeverLeaking() {
        val onlyMediaResults = listOf(
            SearchRow.TOP_BAR,
            SearchRow.SUGGESTIONS,
            SearchRow.MEDIA
        )

        // Topo trava na primeira fileira
        assertEquals(SearchRow.TOP_BAR, TvFocusRows.resolveNextSearchRow(onlyMediaResults, SearchRow.TOP_BAR, -1))
        // Última fileira (MEDIA, sem LIVE nem APPS) trava em MEDIA — nunca vaza para a sidebar
        assertEquals(SearchRow.MEDIA, TvFocusRows.resolveNextSearchRow(onlyMediaResults, SearchRow.MEDIA, +1))

        // Mesmo quando só a barra superior está visível
        val topOnly = listOf(SearchRow.TOP_BAR)
        assertEquals(SearchRow.TOP_BAR, TvFocusRows.resolveNextSearchRow(topOnly, SearchRow.TOP_BAR, -1))
        assertEquals(SearchRow.TOP_BAR, TvFocusRows.resolveNextSearchRow(topOnly, SearchRow.TOP_BAR, +1))
    }

    @Test
    fun resolveNextSearchRow_recoversGracefullyWhenCurrentRowDisappeared() {
        val visibleAfterRefresh = listOf(
            SearchRow.TOP_BAR,
            SearchRow.SUGGESTIONS,
            SearchRow.APPS
        )

        // Estava em MEDIA (que sumiu): descer vai para APPS, subir vai para SUGGESTIONS
        assertEquals(SearchRow.APPS, TvFocusRows.resolveNextSearchRow(visibleAfterRefresh, SearchRow.MEDIA, +1))
        assertEquals(SearchRow.SUGGESTIONS, TvFocusRows.resolveNextSearchRow(visibleAfterRefresh, SearchRow.MEDIA, -1))
        assertNull(TvFocusRows.resolveNextSearchRow(emptyList(), SearchRow.MEDIA, +1))
    }
}
